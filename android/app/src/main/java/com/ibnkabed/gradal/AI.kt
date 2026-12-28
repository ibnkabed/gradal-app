package com.ibnkabed.gradal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The AI providers that write the questions, the same list and order as ios/Gradal/AI/AIProviders.swift. */
data class AIProvider(val id: String, val name: String, val free: Boolean, val base: String, val keyUrl: String, val note: String,
                      val prefer: List<String>, val avoid: List<String>, val onlyFree: Boolean = false)

object AIProviders {
    val all = listOf(
        AIProvider("gemini", "Google Gemini", true, "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey",
            "مجاني بحصة يومية سخية، ويقرأ كتب PDF المصوّرة بنفسه. سجّل بحساب Google ثم «Create API key».",
            listOf("flash"), listOf("lite", "image", "tts", "audio", "live", "embedding", "vision", "thinking", "exp")),
        AIProvider("alibaba", "Alibaba Qwen", true, "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
            "https://modelstudio.console.alibabacloud.com/ap-southeast-1/settings/api-key",
            "حصة مجانية عند التسجيل، وقوي في العربية. أنشئ مفتاحًا من صفحة API Key (منطقة سنغافورة).",
            listOf("qwen-plus", "qwen-max", "qwen-turbo", "qwen"), listOf("vl", "audio", "omni", "math", "coder", "embedding", "mt")),
        AIProvider("groq", "Groq", true, "https://api.groq.com/openai/v1", "https://console.groq.com/keys", "مجاني وسريع جدًا. سجّل ثم «Create API Key».",
            listOf("gpt-oss-120b", "llama-3.3-70b", "70b", "qwen"), listOf("guard", "whisper", "tts", "-8b", "-20b", "compound")),
        AIProvider("cerebras", "Cerebras", true, "https://api.cerebras.ai/v1", "https://cloud.cerebras.ai/platform",
            "مجاني بحدود في الدقيقة. سجّل ثم انسخ المفتاح من «API Keys».", listOf("gpt-oss-120b", "qwen", "llama"), listOf("-8b")),
        AIProvider("mistral", "Mistral", true, "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys",
            "خطة «Experiment» مجانية. سجّل ثم «Create new key».", listOf("mistral-medium", "mistral-large", "mistral-small"),
            listOf("embed", "ocr", "moderation", "codestral", "pixtral", "voxtral")),
        AIProvider("openrouter", "OpenRouter", true, "https://openrouter.ai/api/v1", "https://openrouter.ai/keys",
            "نماذج مجانية متعددة بحد يومي صغير. يُستعمل احتياطًا.", listOf(":free"), emptyList(), onlyFree = true),
        AIProvider("deepseek", "DeepSeek", false, "https://api.deepseek.com", "https://platform.deepseek.com/api_keys",
            "مدفوع لكنه رخيص جدًا، ويحتاج شحن رصيد صغير. يُستعمل بعد المجانيين.", listOf("flash", "deepseek-chat", "deepseek"), listOf("reasoner", "coder")),
    )

    fun provider(id: String) = all.firstOrNull { it.id == id }
    fun order(id: String) = all.indexOfFirst { it.id == id }.let { if (it < 0) all.size else it }

    /** The best model for writing questions among a provider's live /models list (null: none suitable). */
    fun pickModel(p: AIProvider, ids: List<String>): String? {
        val names = ids.map { it.removePrefix("models/") }
        var usable = names.filter { n -> p.avoid.none { n.lowercase().contains(it) } }
        if (p.onlyFree) usable = usable.filter { it.endsWith(":free") }
        for (hint in p.prefer) {
            val hits = usable.filter { it.lowercase().contains(hint) }
            hits.firstOrNull { it.lowercase() == hint }?.let { return it }
            if (hits.isNotEmpty()) {
                val stable = hits.filter { !it.lowercase().contains("preview") }.ifEmpty { hits }
                return stable.reduce { best, id -> if (compareVersions(versionKey(best), versionKey(id)) < 0) id else best }
            }
        }
        return usable.firstOrNull()
    }

    fun versionKey(id: String) = Regex("(\\d+(?:\\.\\d+)?)").findAll(id).map { it.value.toDouble() }.toList().ifEmpty { listOf(0.0) }
    private fun compareVersions(a: List<Double>, b: List<Double>): Int {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return a.size.compareTo(b.size)
    }
}

class AIError(message: String) : Exception(message)
data class LinkedProvider(val id: String, val model: String, val linkedAt: String, val lastError: String? = null)

/** What the review writer needs from the AI (an interface, so the UI tests can stand in for a provider). */
interface Ai {
    val linked: List<LinkedProvider>
    suspend fun chat(messages: List<Pair<String, String>>, jsonMode: Boolean = true, exclude: Set<String> = emptySet(), temperature: Double = 0.7): Pair<String, String>
    suspend fun gemini(files: List<ByteArray>, mime: String, prompt: String, missing: String): String
}

/**
 * The linked AI providers and the calls to them, the same as ios/Gradal/AI/AIClient.swift. Keys stay on the phone,
 * encrypted with a key in the Android Keystore, and are sent only to their own provider; never logged.
 */
class AIClient(context: Context) : Ai {
    companion object {
        const val USER_AGENT = "Gradal/1.0 (+https://github.com/ibnkabed/gradal-app)"
    }

    /** The longest text a provider was found to take (after an HTTP 413), so the next call starts from it. */
    private val textLimits = HashMap<String, Int>()

    private val prefs = context.getSharedPreferences("gradal.ai", Context.MODE_PRIVATE)
    override val linked = mutableStateListOf<LinkedProvider>()

    init {
        runCatching {
            JSONArray(prefs.getString("linked", "[]")).objects().map {
                LinkedProvider(it.getString("id"), it.getString("model"), it.optString("linkedAt"), it.str("lastError"))
            }.filter { key(it.id) != null }.sortedBy { AIProviders.order(it.id) }
        }.getOrNull()?.let { linked.addAll(it) }
    }

    suspend fun link(providerId: String, rawKey: String): String {
        val p = AIProviders.provider(providerId) ?: throw AIError("مزوّد غير معروف")
        val key = rawKey.trim()
        if (key.length < 10 || key.any { it.isWhitespace() }) throw AIError("الصق المفتاح كما نسخته، بلا مسافات")
        val listed = try { request(p.base + "/models", key, null, 30) } catch (e: Exception) { throw AIError(errorText(e)) }
        val ids = listed.optJSONArray("data")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") } } ?: emptyList()
        val model = AIProviders.pickModel(p, ids) ?: throw AIError("المفتاح يعمل، لكن لم أجد نموذجًا مناسبًا لكتابة الأسئلة عند هذا المزوّد")
        setKey(providerId, key)
        linked.removeAll { it.id == providerId }
        linked.add(LinkedProvider(providerId, model, stamp()))
        linked.sortBy { AIProviders.order(it.id) }
        save()
        return model
    }

    fun unlink(providerId: String) { setKey(providerId, null); linked.removeAll { it.id == providerId }; save() }
    fun keyEnd(providerId: String) = key(providerId)?.takeLast(4) ?: ""

    override suspend fun chat(messages: List<Pair<String, String>>, jsonMode: Boolean, exclude: Set<String>, temperature: Double): Pair<String, String> {
        val providers = linked.filter { it.id !in exclude }
        if (providers.isEmpty()) throw AIError("لم يُربط أي مزوّد ذكاء اصطناعي. اربط واحدًا من «الإعدادات».")
        val problems = mutableListOf<String>()
        for (entry in providers) {
            val p = AIProviders.provider(entry.id) ?: continue
            val key = key(entry.id) ?: continue
            fun content() = (textLimits[p.id]?.let { ExamMaker.shorten(messages, it) } ?: messages)
                .let { m -> JSONArray(m.map { JSONObject().put("role", it.first).put("content", it.second) }) }
            val body = JSONObject().put("model", entry.model).put("temperature", temperature).put("messages", content())
            if (jsonMode && p.id != "cerebras") body.put("response_format", JSONObject().put("type", "json_object"))
            var attempt = 0
            while (true) {
                try {
                    val reply = request(p.base + "/chat/completions", key, body, 180)
                    val text = reply.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
                    if (text.isNotBlank()) { noteError(p.id, null); return text to p.id }
                    problems += "${p.name}: ردّ غير متوقع من المزوّد"; break
                } catch (e: HttpFailure) {
                    if (e.code == 400 && body.has("response_format")) { body.remove("response_format"); continue }
                    if (e.code == 413) {      // too long for this provider's plan: excerpts of the same text
                        val half = minOf(textLimits[p.id] ?: Int.MAX_VALUE, ExamMaker.textLength(messages)) / 2
                        if (half >= ExamMaker.SMALLEST_TEXT) { textLimits[p.id] = half; body.put("messages", content()); continue }
                    }
                    val wait = e.retryIn(attempt)
                    if (wait != null) { delay(wait); attempt++; continue }
                    val t = errorText(e); problems += "${p.name}: $t"; noteError(p.id, t); break
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    problems += "${p.name}: ${errorText(e)}"; break
                }
            }
        }
        throw AIError("لم ينجح أي مزوّد: " + problems.joinToString("؛ "))
    }

    /** Gemini's own API with images or a PDF (a book's pages, a class list) and a prompt. */
    override suspend fun gemini(files: List<ByteArray>, mime: String, prompt: String, missing: String): String {
        val g = linked.firstOrNull { it.id == "gemini" } ?: throw AIError(missing)
        val key = key("gemini") ?: throw AIError(missing)
        val sent = JSONArray()
        files.forEach { sent.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", Base64.encodeToString(it, Base64.NO_WRAP)))) }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", sent.put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.2))
        var attempt = 0
        var reply: JSONObject? = null
        while (reply == null) {
            try {
                reply = send("https://generativelanguage.googleapis.com/v1beta/models/${g.model}:generateContent", body, 300, mapOf("x-goog-api-key" to key))
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val wait = (e as? HttpFailure)?.retryIn(attempt) ?: throw AIError("Gemini: " + errorText(e))
                delay(wait); attempt++
            }
        }
        val parts = reply.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text").orEmpty() }
    }

    // private

    private class HttpFailure(val code: Int, val retryAfter: Long? = null) : IOException("HTTP $code") {
        /** How long to wait before asking again, or null: a busy server (5xx) or a passing limit (429), twice at most. */
        fun retryIn(attempt: Int): Long? = when {
            attempt >= 2 || (code != 429 && code !in 500..599) -> null
            retryAfter != null -> if (retryAfter <= 60) (retryAfter + 1) * 1000 else null
            else -> if (attempt == 0) 4_000L else 12_000L
        }
    }

    private suspend fun request(url: String, key: String, body: JSONObject?, timeout: Int) =
        send(url, body, timeout, mapOf("Authorization" to "Bearer $key", "HTTP-Referer" to "https://github.com/ibnkabed/gradal-app", "X-Title" to "Gradal"))

    private suspend fun send(url: String, body: JSONObject?, timeoutSeconds: Int, headers: Map<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30_000; c.readTimeout = timeoutSeconds * 1000
        c.requestMethod = if (body == null) "GET" else "POST"
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("User-Agent", USER_AGENT)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
        val code = c.responseCode
        if (code !in 200..299) { val after = c.getHeaderField("Retry-After")?.trim()?.toDoubleOrNull()?.toLong(); c.errorStream?.close(); throw HttpFailure(code, after) }
        val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        runCatching { JSONObject(text) }.getOrElse { throw IOException("unexpected") }
    }

    private fun errorText(e: Exception): String = when {
        e is HttpFailure && (e.code == 401 || e.code == 403) -> "المفتاح غير صحيح أو لا يملك صلاحية"
        e is HttpFailure && e.code == 429 -> "انتهت الحصة المتاحة الآن، جرّب لاحقًا"
        e is HttpFailure && e.code == 402 -> "الرصيد غير كافٍ"
        e is HttpFailure && e.code == 413 -> "النص أطول مما يقبله هذا المزوّد في خطتك: قلّل صفحات الاختبار، أو اربط Gemini"
        e is HttpFailure && e.code in 500..599 -> "خادم المزوّد مشغول الآن، جرّب بعد قليل"
        e is HttpFailure -> "رفض المزوّد الطلب (${e.code})"
        e is IOException && e.message != "unexpected" -> "تعذّر الاتصال بالمزوّد: تحقق من الإنترنت"
        else -> "ردّ غير متوقع من المزوّد"
    }

    private fun noteError(id: String, message: String?) {
        val i = linked.indexOfFirst { it.id == id }
        if (i < 0 || linked[i].lastError == message) return
        linked[i] = linked[i].copy(lastError = message); save()
    }

    private fun save() = prefs.edit().putString("linked", JSONArray(linked.map {
        JSONObject().put("id", it.id).put("model", it.model).put("linkedAt", it.linkedAt).apply { it.lastError?.let { e -> put("lastError", e) } }
    }).toString()).apply()

    // keys, encrypted with an AES key kept in the Android Keystore

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("gradal.ai", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("gradal.ai", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun setKey(id: String, key: String?) {
        if (key == null) { prefs.edit().remove("key.$id").apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = cipher.iv + cipher.doFinal(key.toByteArray())
        prefs.edit().putString("key.$id", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    private fun key(id: String): String? = runCatching {
        val sealed = Base64.decode(prefs.getString("key.$id", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, sealed, 0, 12)) }
        String(cipher.doFinal(sealed, 12, sealed.size - 12))
    }.getOrNull()
}

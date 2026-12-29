package com.ibnkabed.gradal

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import kotlin.random.Random

/** A message for the teacher, in Arabic. */
class ExamError(message: String) : Exception(message)

/** A book's pages: the same text rules as ios/Gradal/Exam/ExamRules.swift (BookRules). */
object BookRules {
    const val MAX_PAGES = 30
    const val MIN_CHARS_PER_PAGE = 120
    private val commonArabic = setOf("في", "من", "على", "إلى", "الى", "عن", "أن", "ان", "التي", "الذي", "هذا", "هذه", "مع", "كان", "لا", "ما", "هو", "هي")

    fun checkRange(a: Int, b: Int, pages: Int) {
        if (!(1 <= a && a <= b && b <= pages)) throw ExamError("الصفحات من 1 إلى $pages، والأولى قبل الأخيرة")
        if (b - a + 1 > MAX_PAGES) throw ExamError("اختر $MAX_PAGES صفحة على الأكثر للاختبار الواحد")
    }

    private fun reversed(s: String) = String(s.codePoints().toArray().reversedArray(), 0, s.codePointCount(0, s.length))

    fun fixArabic(raw: String): String {
        var text = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val words = Regex("[\\u0600-\\u06FF]+").findAll(text).map { it.value }.toList()
        val forward = words.count { it in commonArabic }
        val backward = words.count { reversed(it) in commonArabic }
        if (backward > forward * 2 && backward >= 3) text = text.split("\n").joinToString("\n") { reversed(it) }
        return text
    }

    fun tidy(raw: String): String {
        var text = raw
        if (text.codePoints().anyMatch { it in 0x0600..0x06FF }) text = fixArabic(text)
        return text.replace(Regex("\\n{3,}"), "\n\n").replace(Regex("[ \\t]+"), " ").trim()
    }

    /** Under this a page holds nothing to ask about: a page number, a running title. */
    const val EMPTY_PAGE = 40
    /** Page images sent to Gemini in one call. */
    const val IMAGES_PER_CALL = 10

    /** Which of the pages (by index) have almost no text of their own: scanned, or drawn as shapes. Judged page by
     *  page, because one full page would hide many empty ones in the whole range. */
    fun unreadPages(pages: List<String>) = pages.indices.filter { tidy(pages[it]).length < MIN_CHARS_PER_PAGE }

    /** Page numbers as the teacher reads them: «20–23، 27». */
    fun pageList(pages: List<Int>): String {
        val runs = mutableListOf<IntArray>()
        for (p in pages.sorted()) if (runs.isNotEmpty() && runs.last()[1] == p - 1) runs.last()[1] = p else runs += intArrayOf(p, p)
        return runs.joinToString("، ") { if (it[0] == it[1]) "${it[0]}" else "${it[0]}–${it[1]}" }
    }
}

/** A book's pages for the question writer (PDFKit on the iPhone). Pages are 1-based and inclusive. Nothing here
 *  holds the book in memory: Android's own reader works from the file, and PdfBox keeps its parts in a temporary file. */
object BookText {
    private const val IMAGE_WIDTH = 1240f
    private const val IMAGE_HEIGHT = 1754f

    private fun <T> open(file: File, f: (PdfRenderer) -> T): T = synchronized(this) {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use(f) }
    }

    fun pageCount(file: File): Int = open(file) { it.pageCount }

    /** The text of each of the pages a..b; empty for a page that has none, or a book PdfBox cannot read (then the
     *  pages are read as images). */
    fun pages(file: File, a: Int, b: Int): List<String> {
        val none = List(b - a + 1) { "" }
        return try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                (a..b).map { p -> if (p > doc.numberOfPages) "" else PDFTextStripper().apply { startPage = p; endPage = p; sortByPosition = false }.getText(doc) }
            }
        } catch (e: Exception) { none } catch (e: OutOfMemoryError) { none }
    }

    /** The pages as JPEG images, for Gemini: a known small size, however heavy the pages are in the book. */
    fun images(file: File, pages: List<Int>): List<ByteArray> = open(file) { pdf ->
        pages.map { p ->
            pdf.openPage(p - 1).use { page ->
                val scale = minOf(IMAGE_WIDTH / page.width, IMAGE_HEIGHT / page.height)
                val bmp = Bitmap.createBitmap(maxOf((page.width * scale).toInt(), 1), maxOf((page.height * scale).toInt(), 1), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it); bmp.recycle() }.toByteArray()
            }
        }
    }

    /** The text of a whole small file (a class list). */
    fun allText(data: ByteArray): String = PDDocument.load(data).use { PDFTextStripper().getText(it) }
}

/** The question writer: prompts, parsing, checks and balance (ExamRules.swift), and the steps that talk to the providers (ExamMaker.swift). */
object ExamMaker {
    const val MAX_TEXT = 60000
    /**
     * Questions asked for in one call. With a skill and the reasons a question takes about 300 tokens, so twelve stay
     * under the 4096 a free model may stop at; a 60-question test is written in five calls.
     */
    const val PER_CALL = 12
    const val EXTRA_CALLS = 2
    const val MIN_QUESTIONS = 5
    const val MAX_QUESTIONS = 60
    val sectionNames = mapOf("ar" to mapOf(Kind.MCQ to "اختيار من متعدد", Kind.TF to "صح أو خطأ"), "en" to mapOf(Kind.MCQ to "Multiple Choice", Kind.TF to "True or False"))
    const val PAGE_MARK = "[[page]]"
    const val TRANSCRIBE_PROMPT = "Each image is one page of a book. Transcribe all the text of every page faithfully, in its original language " +
        "and reading order, in the order of the images. Before each page write a line holding only $PAGE_MARK, even when the page has no text. " +
        "Plain text only, no commentary."

    /** The transcription of `count` page images, one text each; null when the marks do not match the pages. */
    fun splitPages(reply: String, count: Int): List<String>? =
        reply.split(PAGE_MARK).drop(1).map { it.trim() }.takeIf { it.size == count }
    private val banned = Regex("(all of the above|none of the above|جميع ما سبق|كل ما سبق|لا شيء مما سبق|جميع الإجابات)", RegexOption.IGNORE_CASE)
    private val outline = Regex("(وفق|حسب)[ًا]*\\s+ل?(ل|ال)?(فهرس|جدول\\s+المحتويات|محتويات\\s+(الكتاب|الوحدة|الفصل))|(ورد|جاء|ذكر|يظهر|المذكور|الوارد)\\S*\\s+في\\s+(ال)?فهرس" +
        "|(عنوان|موضوع)\\s+(هذا\\s+|هذه\\s+)?(الدرس|الوحدة|الفصل|الباب)(?!\\w|\\s+(الوطنية|العربية|الإسلامية))" +
        "|(الدرس|الوحدة|الفصل|الباب)\\s+(الأولى?|الاولى?|الثانية?|الثالثة?|الرابعة?|الخامسة?|السادسة?|السابعة?|الثامنة?|التاسعة?|العاشرة?|\\d+)(?!\\w)\\s+((في|من)\\s+(الدرس|الوحدة|الفصل|الباب|الكتاب|المقرر|المنهج|الجزء)|[يت]تناول|عنوان|بعنوان)" +
        "|(اسم|[يت]تناول(ه|ها)?|[يت]تحدث\\s+(عنه|عنها))\\s+(الدرس|الوحدة|الفصل|الباب)\\s+(الأولى?|الاولى?|الثانية?|الثالثة?|الرابعة?|الخامسة?|السادسة?|السابعة?|الثامنة?|التاسعة?|العاشرة?|\\d+)(?!\\w)" +
        "|عدد\\s+(دروس|وحدات|فصول|أبواب)\\s+(هذا\\s+|هذه\\s+)?(الكتاب|الوحدة|الفصل|الباب|المقرر|المنهج)(?!\\w)|كم\\s+درس[ًا]*\\s|في\\s+أي\\s+(درس|صفحة)(?!\\w)" +
        "|\\b(according\\s+to|per|listed\\s+in|shown\\s+in)\\s+the\\s+table\\s+of\\s+contents\\b|\\b(title|topic)\\s+of\\s+(the\\s+|this\\s+)?((first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\\s+)?(unit|lesson|chapter)\\b" +
        "|\\bname\\s+of\\s+(the\\s+)?((first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\\s+(unit|lesson|chapter)|(unit|lesson|chapter)\\s+\\d+)\\b|\\bwhich\\s+(lesson|chapter|page)\\b|\\bhow\\s+many\\s+(lessons|chapters)\\b", RegexOption.IGNORE_CASE)
    /** Whether a stem asks about the book's outline (its contents page, the names or order of its units), not its subject. */
    fun asksOutline(text: String) = outline.containsMatchIn(text)

    @Volatile private var running = false

    fun systemPrompt(language: String): String = if (language == "ar")
        "أنت معلم سعودي خبير يكتب أسئلة اختبار مدرسي من صفحات الكتاب المعطاة فقط، بالعربية الفصحى السليمة. " +
            "القواعد: كل سؤال يُجاب من النص وحده؛ اسأل عن المادة العلمية نفسها لا عن الكتاب: لا تسأل عن الفهرس ولا عن أسماء الوحدات والفصول والدروس أو موضوعاتها أو ترتيبها أو عددها، ولا عن الغلاف أو المؤلفين أو قائمة الأهداف، وتجاهل هذه الأجزاء إن وردت في النص؛ لا تكرار في المعنى؛ عبارة السؤال قصيرة وواضحة (لا تتجاوز 150 حرفًا)؛ " +
            "في الاختيار من متعدد أربعة بدائل مختلفة ومعقولة وقصيرة، واحد منها فقط صحيح، ولا «جميع ما سبق» ولا «لا شيء مما سبق»؛ " +
            "في الصح والخطأ عبارة واحدة صحيحة تمامًا أو خاطئة تمامًا بحسب النص، بلا نفي مزدوج؛ " +
            "لكل سؤال skill: اسم قصير للمهارة التي يقيسها (كلمتان إلى خمس)، ومهارات الاختبار كله من 3 إلى 6 تتكرر بالكلمات نفسها حرفيًا؛ " +
            "وفي الاختيار من متعدد why: لكل بديل خاطئ الفهم الخاطئ الذي يجعل الطالب يختاره في عشر كلمات على الأكثر، بلا ذكر حرف البديل أو رقمه، " +
            "وبالكلمات نفسها إن تكرر الخطأ نفسه في سؤال آخر، ونص فارغ للبديل الصحيح. " +
            "أعد JSON فقط بهذا الشكل: " + "{\"questions\":[{\"type\":\"mcq\",\"text\":\"...\",\"options\":[\"...\",\"...\",\"...\",\"...\"],\"answer\":0,\"skill\":\"...\",\"why\":[\"\",\"...\",\"...\",\"...\"]}," +
            "{\"type\":\"tf\",\"text\":\"...\",\"answer\":true,\"skill\":\"...\"}]} حيث answer في الاختيار رقم البديل الصحيح من 0 إلى 3، " +
            "وعناصر why بترتيب البدائل."
    else "You are an experienced school teacher writing a classroom test only from the given textbook pages, in " +
        "clear correct English. Rules: every question is answerable from the text alone; ask about the subject itself, never about the book: nothing on the table of contents, the names, topics, order or number of units, chapters and lessons, the cover, the authors or the list of objectives, and ignore those parts of the text; no two questions test the same " +
        "point; stems are short and clear (max 150 characters); multiple choice has four different, plausible, short " +
        "options with exactly one correct, never 'all/none of the above'; true/false statements are fully true or " +
        "fully false according to the text, no double negatives; every question has a skill: a short name (two to five " +
        "words) of the skill it measures, with 3 to 6 skills for the whole test, repeated word for word; multiple choice also " +
        "has why: for each wrong option the misunderstanding that leads a student to choose it, ten words at most, never naming " +
        "an option's letter or number, in the same words when another question has the same mistake, and an empty text for the " +
        "correct option. Return JSON only, shaped: " +
        "{\"questions\":[{\"type\":\"mcq\",\"text\":\"...\",\"options\":[\"...\",\"...\",\"...\",\"...\"],\"answer\":0,\"skill\":\"...\",\"why\":[\"\",\"...\",\"...\",\"...\"]}," +
        "{\"type\":\"tf\",\"text\":\"...\",\"answer\":true,\"skill\":\"...\"}]} where a multiple-choice answer is the index 0-3 of the correct " +
        "option and why follows the order of the options."

    /** What one call asks for out of what is still missing: at most PER_CALL, multiple choice first. */
    fun batch(missing: Map<Kind, Int>): Map<Kind, Int> {
        val mcq = (missing[Kind.MCQ] ?: 0).coerceIn(0, PER_CALL)
        return mapOf(Kind.MCQ to mcq, Kind.TF to (missing[Kind.TF] ?: 0).coerceIn(0, PER_CALL - mcq))
    }

    /** The most calls a test of this many questions may take. */
    fun calls(total: Int) = (total + PER_CALL - 1) / PER_CALL + EXTRA_CALLS

    /** `skills` and `mistakes`: the names already used in this test, to be used again as they are. */
    fun userPrompt(r: PaperRequest, text: String, need: Map<Kind, Int>, avoid: List<String>, skills: List<String> = emptyList(), mistakes: List<String> = emptyList()): String {
        val ar = r.language == "ar"
        val asks = mutableListOf<String>()
        val mcq = need[Kind.MCQ] ?: 0; val tf = need[Kind.TF] ?: 0
        if (mcq != 0) asks += "$mcq " + (if (ar) "سؤال اختيار من متعدد" else "multiple-choice questions")
        if (tf != 0) asks += "$tf " + (if (ar) "عبارة صح أو خطأ" else "true/false statements")
        val subject = r.subject.ifEmpty { "-" }; val grade = r.grade.ifEmpty { "-" }
        var head = if (ar) "المادة: $subject. الصف: $grade. اكتب " + asks.joinToString(" و") + "، موزعة على النص كله."
        else "Subject: $subject. Grade: $grade. Write " + asks.joinToString(" and ") + ", spread over the whole text."
        if (r.notes.isNotEmpty()) head += (if (ar) "\nملاحظة المعلم: " else "\nTeacher's note: ") + r.notes
        if (avoid.isNotEmpty()) head += (if (ar) "\nلا تكرر هذه الأسئلة الموجودة:\n" else "\nDo not repeat these existing questions:\n") + avoid.take(60).joinToString("\n") { "- $it" }
        if (skills.isNotEmpty()) head += (if (ar) "\nالمهارات المستعملة في هذا الاختبار، فاستعمل أسماءها حرفيًا ولا تتجاوز 6 مهارات للاختبار كله: "
            else "\nSkills already used in this test; use these names word for word, and at most 6 skills in the whole test: ") + skills.joinToString(if (ar) "؛ " else "; ")
        if (mistakes.isNotEmpty()) head += (if (ar) "\nأخطاء كُتبت من قبل، فإن تكرر أحدها فاكتبه بكلماته نفسها:\n"
            else "\nMistakes already described; when one comes again, use the same words:\n") + mistakes.take(60).joinToString("\n") { "- $it" }
        return head + (if (ar) "\n\nنص الصفحات:\n" else "\n\nThe pages:\n") + text
    }

    // a text longer than a provider takes

    /** What comes before the pages' text in the prompts, and what tells the model that it reads excerpts. */
    private const val CUT_AR = "(هذه مقتطفات من النص كله لطوله، فلا تعدّ غياب معلومة عنها خطأ)\n"
    private const val CUT_EN = "(These are excerpts of a longer text; do not count a missing detail as a mistake.)\n"
    private val textMarks = listOf("\n\nنص الصفحات:\n" to CUT_AR, "\n\nThe pages:\n" to CUT_EN, "\n\nالنص:\n" to CUT_AR, "\n\nThe text:\n" to CUT_EN)
    const val SMALLEST_TEXT = 2500
    private const val EXCERPT = 1500

    private fun textStart(messages: List<Pair<String, String>>): Pair<Int, String>? {
        val user = messages.lastOrNull()?.second ?: return null
        return textMarks.firstNotNullOfOrNull { (m, cut) -> user.indexOf(m).takeIf { it >= 0 }?.let { it + m.length to cut } }
    }

    /** The length of the pages' text in a prompt; 0 when it carries none. */
    fun textLength(messages: List<Pair<String, String>>) = textStart(messages)?.let { messages.last().second.length - it.first } ?: 0

    /** The prompt with excerpts from the whole text, at most `limit` characters, for a provider that takes no more. */
    fun shorten(messages: List<Pair<String, String>>, limit: Int, rng: Random = Random.Default): List<Pair<String, String>> {
        val (start, cut) = textStart(messages) ?: return messages
        val (role, user) = messages.last()
        val text = user.substring(start)
        if (text.length <= limit) return messages
        return messages.dropLast(1) + (role to user.substring(0, start) + cut + excerpts(text, limit, rng))
    }

    /** Pieces taken evenly from the whole text, each at a random place of its share, so another call sees others. */
    fun excerpts(text: String, limit: Int, rng: Random = Random.Default): String {
        if (text.length <= limit) return text
        val n = maxOf(limit / EXCERPT, 1)
        val size = limit / n
        val share = text.length / n
        return (0 until n).joinToString("\n…\n") { i -> (i * share + rng.nextInt(share - size + 1)).let { text.substring(it, it + size) } }
    }

    fun reviewMessages(r: PaperRequest, text: String, items: List<Question>): List<Pair<String, String>> {
        val ar = r.language == "ar"
        val system = if (ar) "أنت مراجع أسئلة دقيق. افحص كل سؤال على النص: هل الإجابة المعلّمة صحيحة يقينًا من النص؟ هل يوجد بديل آخر صحيح أيضًا؟ " +
            "هل اللغة سليمة والسؤال واضح؟ هل يسأل عن المادة العلمية نفسها لا عن فهرس الكتاب أو أسماء وحداته ودروسه؟ أعد JSON فقط: {\"bad\":[{\"n\":رقم,\"why\":\"السبب\"}]} ولا تذكر السليم."
        else "You are a strict question reviewer. Check each question against the text: is the marked answer certainly " +
            "correct from the text? Is another option also correct? Is the language correct and the stem clear? Does it ask about the subject itself, not about the table of contents or the names of units and lessons? Return JSON " +
            "only: {\"bad\":[{\"n\":number,\"why\":\"reason\"}]} listing only the faulty ones."
        val shown = JSONArray(items.mapIndexed { i, q ->
            JSONObject().put("n", i + 1).put("type", q.kind.id).put("text", q.text).apply {
                if (q.kind == Kind.MCQ) put("options", JSONArray(q.options)).put("answer", q.answer) else put("answer", q.answer == 0)
            }
        })
        return listOf("system" to system, "user" to (if (ar) "الأسئلة:\n" else "Questions:\n") + shown + (if (ar) "\n\nالنص:\n" else "\n\nThe text:\n") + text)
    }

    fun parseJSON(reply: String): JSONObject {
        val t = reply.trim().replace(Regex("^```(?:json)?\\s*|\\s*```$"), "")
        runCatching { return JSONObject(t) }
        Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL).find(t)?.let { m -> runCatching { return JSONObject(m.value) } }
        return JSONObject()
    }

    /** The questions of a writing reply. A reply cut short (a model's output limit) still gives its complete ones. */
    fun questionList(reply: String): List<JSONObject> {
        parseJSON(reply).optJSONArray("questions")?.let { return it.objects() }
        val start = reply.indexOf('[')
        if (start < 0) return emptyList()
        val out = mutableListOf<JSONObject>()
        var depth = 0; var inText = false; var escaped = false; var from = 0
        for (i in start + 1 until reply.length) {
            val c = reply[i]
            if (inText) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inText = false }
            else if (c == '"') inText = true
            else if (c == '{') { if (depth == 0) from = i; depth++ }
            else if (c == '}' && depth > 0) { depth--; if (depth == 0) runCatching { JSONObject(reply.substring(from, i + 1)) }.getOrNull()?.let { out += it } }
        }
        return out
    }

    /** The skill's name, or "" when it is missing or too long to be one. */
    fun cleanSkill(v: Any?): String {
        val name = squash(v as? String ?: return "")
        return if (name.length <= SkillRules.MAX_SKILL && SkillRules.key(name).isNotEmpty()) name else ""
    }

    /**
     * The reasons in the options' order with "" for the right one: from four texts, or three for the wrong options in
     * order. Anything else gives none; a question is never rejected for them.
     */
    fun cleanReasons(v: Any?, answer: Int): List<String> {
        val list = v as? JSONArray ?: return emptyList()
        if (list.length() != 3 && list.length() != 4) return emptyList()
        val out = (0 until list.length()).map { i ->
            val t = squash(list.opt(i) as? String ?: "")
            if (SkillRules.key(t).isEmpty()) "" else t.take(SkillRules.MAX_REASON)
        }.toMutableList()
        if (out.size == 3) out.add(answer, "")
        out[answer] = ""
        return if (out.any { it.isNotEmpty() }) out else emptyList()
    }

    fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}_]+"), " ").trim()
    fun squash(s: String) = s.replace(Regex("\\s+"), " ").trim()

    fun pyString(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v
        is Boolean -> if (v) "True" else ""
        is Number -> if (v.toDouble() == 0.0) "" else if (v is Double || v is Float) v.toDouble().toString() else v.toString()
        else -> v.toString()
    }

    fun decimalValue(s: String): Int? {
        if (s.isEmpty() || s.length > 18) return null
        var n = 0
        for (c in s) { val d = Character.digit(c, 10); if (d < 0) return null; n = n * 10 + d }
        return n
    }

    fun reviewNumber(v: Any?): Int? = when (v) { is String -> decimalValue(v); is Int -> v.takeIf { it >= 0 }; is Long -> v.toInt().takeIf { it >= 0 }; else -> null }

    /** One question from the provider's JSON, or null when it fails the local checks. */
    fun clean(raw: Any?): Question? {
        val d = raw as? JSONObject ?: return null
        val kindText = pyString(d.opt("type")).lowercase()
        val text = squash(pyString(d.opt("text")))
        val length = text.codePointCount(0, text.length)
        if ((kindText != "mcq" && kindText != "tf") || length < 5 || length > 220 || asksOutline(text)) return null
        val a = d.opt("answer")
        if (kindText == "tf") {
            val value: Boolean? = when (a) {
                is String -> a.trim().lowercase().let { w -> if (w in listOf("true", "صح", "صحيح", "t", "1")) true else if (w in listOf("false", "خطأ", "خاطئ", "f", "0")) false else null }
                is Boolean -> a
                else -> null
            }
            return Question(kind = Kind.TF, text = text, options = emptyList(), answer = if (value ?: return null) 0 else 1, skill = cleanSkill(d.opt("skill")))
        }
        val list = d.optJSONArray("options") ?: return null
        val options = (0 until list.length()).map { squash(pyString(list.opt(it))) }
        if (options.size != 4 || options.any { it.isEmpty() || it.codePointCount(0, it.length) > 90 } || options.map(::norm).toSet().size != 4 ||
            options.any { banned.containsMatchIn(it) }) return null
        val answer: Int? = when (a) {
            is String -> a.trim().let { t -> decimalValue(t) ?: if (t.length == 1) listOf("A", "B", "C", "D").indexOf(t.uppercase()).takeIf { it >= 0 } else null }
            is Int -> a
            is Long -> a.toInt()
            else -> null
        }
        if (answer == null || answer !in 0..3) return null
        return Question(kind = Kind.MCQ, text = text, options = options, answer = answer, skill = cleanSkill(d.opt("skill")), reasons = cleanReasons(d.opt("why"), answer))
    }

    fun hasTripleRun(l: List<Int>) = (2 until l.size).any { l[it] == l[it - 1] && l[it - 1] == l[it - 2] }

    /** Spreads the right letters of the MCQs evenly, never three equal in a row; the right option stays right, and each option keeps its reason. */
    fun balance(questions: List<Question>, rng: Random = Random.Default): List<Question> {
        val mcq = questions.indices.filter { questions[it].kind == Kind.MCQ }
        var pool = mcq.indices.map { it % 4 }
        for (i in 0 until 200) { pool = pool.shuffled(rng); if (!hasTripleRun(pool)) break }
        val out = questions.toMutableList()
        mcq.zip(pool).forEach { (index, target) ->
            val q = out[index]
            if (q.options.size != 4 || q.answer !in 0..3) return@forEach
            val order = (0..3).filter { it != q.answer }.shuffled(rng).toMutableList()
            order.add(target, q.answer)
            out[index] = q.copy(options = order.map { q.options[it] }, answer = target,
                reasons = if (q.reasons.isEmpty()) q.reasons else order.map { q.reasons.getOrElse(it) { "" } })
        }
        return out
    }

    fun normalized(r: PaperRequest) = r.copy(name = r.name.trim().take(80), subject = r.subject.trim().take(60), grade = r.grade.trim().take(60),
        language = if (r.language == "ar") "ar" else "en", notes = r.notes.trim().take(500), mcq = maxOf(0, r.mcq), tf = maxOf(0, r.tf))

    fun validate(request: PaperRequest, bookPages: Int) {
        val r = normalized(request)
        if (r.name.isEmpty()) throw ExamError("اكتب اسم الاختبار")
        val total = r.mcq + r.tf
        if (total < MIN_QUESTIONS || total > MAX_QUESTIONS) throw ExamError("مجموع الأسئلة من $MIN_QUESTIONS إلى $MAX_QUESTIONS")
        if (r.bookId.isEmpty()) throw ExamError("اختر الكتاب")
        BookRules.checkRange(r.pageFrom, r.pageTo, bookPages)
    }

    /** Writes the questions (MCQ first, then true/false). Returns the questions and the providers that wrote or reviewed them. */
    /** What was written, by whom, and what the teacher must know (pages that could not be read). */
    class Written(val questions: List<Question>, val providers: List<String>, val note: String?)

    suspend fun write(request: PaperRequest, store: Store, ai: Ai, progress: (String) -> Unit): Written {
        if (running) throw ExamError("اختبار آخر يُكتب الآن، انتظره")
        running = true
        try { return run(normalized(request), store, ai, progress) }
        catch (e: ExamError) { throw e } catch (e: AIError) { throw e }
        catch (e: Exception) { throw ExamError("خطأ غير متوقع أثناء كتابة الأسئلة") }
        finally { running = false }
    }

    private suspend fun run(req: PaperRequest, store: Store, ai: Ai, progress: (String) -> Unit): Written {
        progress("أقرأ صفحات الكتاب…")
        val (text, note) = sourceText(req, store, ai, progress)
        val want = mapOf(Kind.MCQ to req.mcq, Kind.TF to req.tf)
        fun missing(have: List<Question>) = Kind.entries.associateWith { k -> (want[k] ?: 0) - have.count { it.kind == k } }
        val used = mutableListOf<String>()
        var items = listOf<Question>()
        for (call in 0 until calls(req.mcq + req.tf)) {
            val need = batch(missing(items))
            if (need.values.none { it != 0 }) break
            progress(if (call == 0) "أكتب الأسئلة…" else "كُتب ${items.size} من ${req.mcq + req.tf}، أكمل الباقي…")
            try { items = items + writeRound(req, text, need, items, ai, used) }
            catch (e: AIError) {
                if (items.isEmpty()) throw e       // what is written already is kept for the teacher
                progress("توقف المزوّد قبل إكمال الأسئلة: ${e.message}")
                break
            }
        }
        val writer = used.firstOrNull()
        if (ai.linked.any { it.id != writer } && items.isNotEmpty()) {
            progress("مزوّد ثانٍ يراجع الأسئلة على النص…")
            try {
                val reply = ai.chat(reviewMessages(req, text, items), true, setOfNotNull(writer), 0.1)
                used += reply.second
                val bad = parseJSON(reply.first).optJSONArray("bad")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { d -> reviewNumber(d.opt("n")) } }.map { it - 1 }.filter { it in items.indices }.toSet()
                } ?: emptySet()
                if (bad.isNotEmpty()) {
                    progress("أعيد كتابة ${bad.size} سؤالًا لم تجتز المراجعة…")
                    val kept = items.filterIndexed { i, _ -> i !in bad }
                    val rejected = bad.sorted().map { items[it] }
                    var fresh = kept        // a failed call leaves the questions as they were
                    for (call in 0 until calls(bad.size) - EXTRA_CALLS) {
                        val need = batch(missing(fresh))
                        if (need.values.none { it != 0 }) break
                        fresh = fresh + writeRound(req, text, need, fresh + rejected, ai, used)
                    }
                    items = fresh
                }
            } catch (e: AIError) { progress("تعذّرت المراجعة الثانية، فبقيت الأسئلة كما كُتبت") }
        }
        items = Kind.entries.flatMap { k -> items.filter { it.kind == k } }
        if (items.isEmpty()) throw ExamError("لم يُكتب أي سؤال صالح. جرّب صفحات أخرى أو مزوّدًا آخر.")
        items = balance(items)
        if (missing(items).values.any { it != 0 }) progress("كُتب ${items.size} سؤالًا، أقل من المطلوب: أكمل الباقي يدويًا في المراجعة")
        progress("جاهز للمراجعة")
        return Written(items, used.toSet().sorted(), note)
    }

    /** The chosen pages' text; those without text of their own are read by Gemini, each once. The note names what is missing. */
    private suspend fun sourceText(req: PaperRequest, store: Store, ai: Ai, progress: (String) -> Unit): Pair<String, String?> {
        val file = store.bookFile(req.bookId)
        val texts = withContext(Dispatchers.IO) { BookText.pages(file, req.pageFrom, req.pageTo) }.toMutableList()
        val unread = BookRules.unreadPages(texts)
        for (i in unread) store.pageText(req.bookId, req.pageFrom + i)?.let { texts[i] = it }
        val todo = unread.filter { store.pageText(req.bookId, req.pageFrom + it) == null }
        val left = todo.toMutableList()
        var note: String? = null
        try {
            for (part in todo.chunked(BookRules.IMAGES_PER_CALL)) {
                progress("يقرأ Gemini الصفحات المصوّرة: ${BookRules.pageList(part.map { req.pageFrom + it })}…")
                val images = withContext(Dispatchers.IO) { BookText.images(file, part.map { req.pageFrom + it }) }
                val reply = ai.gemini(images, "image/jpeg", TRANSCRIBE_PROMPT, "هذه الصفحات صور لا نص فيها، ويقرؤها Gemini وحده: اربط Gemini من «الإعدادات».")
                val split = splitPages(reply, part.size)
                if (split == null) texts[part.first()] = reply.replace(PAGE_MARK, "")
                else part.forEachIndexed { k, i -> texts[i] = split[k]; store.savePageText(req.bookId, req.pageFrom + i, split[k]) }
                left -= part.toSet()
            }
        } catch (e: AIError) {
            // most of the pages are missing: no test from the little that is left
            if (left.count { BookRules.tidy(texts[it]).length < BookRules.EMPTY_PAGE } * 2 > texts.size) throw e
            note = "لم تدخل في هذه الأسئلة صفحات بلا نص مقروء: ${BookRules.pageList(left.map { req.pageFrom + it })}. " + e.message
        }
        val text = BookRules.tidy(texts.joinToString("\n")).take(MAX_TEXT)
        if (text.length < (if (unread.isEmpty()) 60 else 200)) throw ExamError("لم يُستخرج نص كافٍ من هذه الصفحات")
        return text to note
    }

    private suspend fun writeRound(req: PaperRequest, text: String, need: Map<Kind, Int>, have: List<Question>, ai: Ai, used: MutableList<String>): List<Question> {
        val skills = SkillRules.distinct(have.map { it.skill }).toMutableList()
        val prompt = userPrompt(req, text, need, have.map { it.text }, skills, SkillRules.distinct(have.flatMap { it.reasons }))
        val reply = ai.chat(listOf("system" to systemPrompt(req.language), "user" to prompt), true, emptySet(), 0.7)
        used += reply.second
        val seen = have.map { norm(it.text) }.toMutableSet()
        val out = mutableListOf<Question>()
        for (raw in questionList(reply.first)) {
            val q = (clean(raw) ?: continue).let { it.copy(skill = SkillRules.canonical(it.skill, skills)) }
            val key = norm(q.text)
            if (key !in seen && (need[q.kind] ?: 0) > out.count { it.kind == q.kind }) {
                seen += key; out += q
                if (q.skill.isNotEmpty() && q.skill !in skills) skills += q.skill
            }
        }
        return out
    }

    /** The questions given to the parts in order: each part takes its count of its kind. */
    fun assign(questions: List<Question>, parts: List<PaperSection>): List<Question> {
        val pools = mutableMapOf(Kind.MCQ to questions.filter { it.kind == Kind.MCQ }, Kind.TF to questions.filter { it.kind == Kind.TF })
        val out = mutableListOf<Question>()
        parts.forEachIndexed { i, part ->
            val pool = pools[part.kind] ?: emptyList()
            val take = pool.take(part.count)
            pools[part.kind] = pool.drop(take.size)
            out += take.map { it.copy(section = i) }
        }
        return out
    }
}

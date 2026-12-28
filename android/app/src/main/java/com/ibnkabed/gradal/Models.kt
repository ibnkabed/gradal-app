package com.ibnkabed.gradal

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Gradal's records, the same shape as the iPhone app's store.json (docs/DATA.md), so a backup moves between them.
 * Readers are lenient about missing keys, like the iPhone app's decoders.
 */

fun newId() = UUID.randomUUID().toString().lowercase()
fun stamp(): String = DateTimeFormatter.ISO_INSTANT.format(Instant.now().truncatedTo(ChronoUnit.SECONDS))
fun today(): String = LocalDate.now().toString()

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null
fun JSONObject.doubles(key: String): List<Double> = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optDouble(it) } } ?: emptyList()

data class SchoolClass(val id: String = newId(), val name: String, val prefix: Int, val archived: String? = null, val deleted: Boolean = false) {
    fun json() = JSONObject().put("id", id).put("name", name).put("prefix", prefix).put("deleted", deleted).apply { archived?.let { put("archived", it) } }
    companion object { fun from(o: JSONObject) = SchoolClass(o.getString("id"), o.optString("name"), o.optInt("prefix"), o.str("archived"), o.optBoolean("deleted")) }
}

data class Student(
    val id: String = newId(), val classIds: List<String>, val name: String, val gradalId: String, val nationalId: String? = null,
    val order: Int, val active: Boolean = true, val archived: String? = null, val archivedActive: Boolean? = null, val deleted: Boolean = false,
) {
    fun json() = JSONObject().put("id", id).put("classIds", JSONArray(classIds)).put("name", name).put("gradalId", gradalId)
        .put("order", order).put("active", active).put("deleted", deleted).apply {
            nationalId?.let { put("nationalId", it) }; archived?.let { put("archived", it) }; archivedActive?.let { put("archivedActive", it) }
        }
    companion object {
        fun from(o: JSONObject) = Student(o.getString("id"), o.strings("classIds"), o.optString("name"), o.optString("gradalId"), o.str("nationalId"),
            o.optInt("order", 9999), o.optBoolean("active", true), o.str("archived"), if (o.has("archivedActive")) o.optBoolean("archivedActive") else null, o.optBoolean("deleted"))
    }
}

data class QuizSection(val name: String, val from: Int, val to: Int) {
    fun json() = JSONObject().put("name", name).put("from", from).put("to", to)
    companion object { fun from(o: JSONObject) = QuizSection(o.optString("name"), o.optInt("from"), o.optInt("to")) }
}

/** The quiz's own header lines (the school's lines are in Settings). */
data class QuizHeader(val subject: String = "", val title: String = "", val grade: String = "", val extra: String = "") {
    val lines get() = listOf(subject, title, grade, extra).map { it.trim() }.filter { it.isNotEmpty() }
    fun json() = JSONObject().put("subject", subject).put("title", title).put("grade", grade).put("extra", extra)
    companion object { fun from(o: JSONObject?) = if (o == null) QuizHeader() else QuizHeader(o.optString("subject"), o.optString("title"), o.optString("grade"), o.optString("extra")) }
}

data class SheetBox(val title: String, val from: Int, val to: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double,
                    val titleY1: Double, val numberX: Double, val numberAnchorStart: Boolean) {
    fun json() = JSONObject().put("title", title).put("from", from).put("to", to).put("x0", x0).put("y0", y0).put("x1", x1).put("y1", y1)
        .put("titleY1", titleY1).put("numberX", numberX).put("numberAnchorStart", numberAnchorStart)
    companion object {
        fun from(o: JSONObject) = SheetBox(o.optString("title"), o.optInt("from"), o.optInt("to"), o.optDouble("x0"), o.optDouble("y0"),
            o.optDouble("x1"), o.optDouble("y1"), o.optDouble("titleY1"), o.optDouble("numberX"), o.optBoolean("numberAnchorStart"))
    }
}

data class SheetColumn(val x0: Double, val x1: Double, val boxes: List<SheetBox>) {
    fun json() = JSONObject().put("x0", x0).put("x1", x1).put("boxes", JSONArray(boxes.map { it.json() }))
    companion object { fun from(o: JSONObject) = SheetColumn(o.optDouble("x0"), o.optDouble("x1"), o.optJSONArray("boxes")?.objects()?.map { SheetBox.from(it) } ?: emptyList()) }
}

/** Where a quiz's questions sit on its answer sheet, in millimetres on A4: questionBubbles[question][choice]. */
data class QuizSheet(val version: Int, val pitch: Double, val rtl: Boolean, val questionBubbles: List<List<List<Double>>>, val columns: List<SheetColumn>) {
    fun json() = JSONObject().put("version", version).put("pitch", pitch).put("rtl", rtl)
        .put("questionBubbles", JSONArray(questionBubbles.map { q -> JSONArray(q.map { JSONArray(it) }) }))
        .put("columns", JSONArray(columns.map { it.json() }))
    companion object {
        fun from(o: JSONObject) = QuizSheet(o.optInt("version"), o.optDouble("pitch"), o.optBoolean("rtl"),
            points3(o.getJSONArray("questionBubbles")), o.optJSONArray("columns")?.objects()?.map { SheetColumn.from(it) } ?: emptyList())
    }
}

fun points3(a: JSONArray): List<List<List<Double>>> = (0 until a.length()).map { i ->
    val q = a.getJSONArray(i); (0 until q.length()).map { j -> val p = q.getJSONArray(j); (0 until p.length()).map { p.getDouble(it) } }
}

/**
 * One printed layout of the self-grading question paper (GradedPaper.kt): its own barcode code, and where each question's
 * bubbles sit on which page. A change that moves the bubbles gets a new code, so copies printed before it are still read
 * at their own places.
 */
data class PaperSheet(val code: Int, val version: Int, val pages: Int, val questions: List<Place>) {
    data class Place(val page: Int, val bubbles: List<List<Double>>)      // page from 1; A–D, or true / false -> [x, y] in mm

    /** The questions (from 0) of page n (from 0, as the barcode says it). */
    fun indices(n: Int) = questions.indices.filter { questions[it].page == n + 1 }

    /** Whether a copy printed with the other layout is read right with this one. */
    fun matches(o: PaperSheet) = version == o.version && pages == o.pages && questions.size == o.questions.size && questions.zip(o.questions).all { (a, b) ->
        a.page == b.page && a.bubbles.size == b.bubbles.size && a.bubbles.zip(b.bubbles).all { (p, q) -> Math.abs(p[0] - q[0]) < 0.2 && Math.abs(p[1] - q[1]) < 0.2 }
    }

    fun json() = JSONObject().put("code", code).put("version", version).put("pages", pages).put("questions", JSONArray(questions.map { q ->
        JSONObject().put("page", q.page).put("bubbles", JSONArray(q.bubbles.map { JSONArray(it) })) }))
    companion object {
        fun from(o: JSONObject) = PaperSheet(o.getInt("code"), o.optInt("version"), o.optInt("pages", 1), o.getJSONArray("questions").objects().map { q ->
            val b = q.getJSONArray("bubbles")
            Place(q.optInt("page", 1), (0 until b.length()).map { i -> b.getJSONArray(i).let { p -> (0 until p.length()).map { p.getDouble(it) } } })
        })
    }
}

data class Quiz(
    val id: String = newId(), val code: Int, val name: String, val date: String, val classIds: List<String>, val language: String,
    val questionCount: Int, val sheet: QuizSheet? = null, val key: List<String>, val points: List<Double>, val sections: List<QuizSection>,
    val header: QuizHeader, val paperId: String? = null, val deleted: Boolean = false,
    /** A ready-key quiz: the skill of each range of questions (never printed). */
    val skills: List<QuizSection> = emptyList(),
    /** The self-grading question paper, the current one last; empty = none. */
    val paperSheets: List<PaperSheet> = emptyList(),
) {
    val isArabic get() = language == "ar"
    val paperSheet get() = paperSheets.lastOrNull()
    /** True when the question paper can be printed with its bubbles and graded by the camera. */
    val paperReady get() = questionCount > 0 && paperSheet?.questions?.size == questionCount
    val sheetReady get() = sheet != null && sheet.questionBubbles.size >= questionCount && questionCount > 0
    fun point(i: Int) = if (i < points.size) points[i] else 1.0

    fun json() = JSONObject().put("id", id).put("code", code).put("name", name).put("date", date).put("classIds", JSONArray(classIds))
        .put("language", language).put("questionCount", questionCount).put("key", JSONArray(key)).put("points", JSONArray(points))
        .put("sections", JSONArray(sections.map { it.json() })).put("header", header.json()).put("deleted", deleted)
        .put("skills", JSONArray(skills.map { it.json() })).put("paperSheets", JSONArray(paperSheets.map { it.json() })).apply {
            sheet?.let { put("sheet", it.json()) }; paperId?.let { put("paperId", it) }
        }

    companion object {
        fun make(code: Int, name: String, date: String, classIds: List<String>, language: String, key: List<String>, sections: List<QuizSection>,
                 header: QuizHeader, paperId: String? = null) =
            Quiz(code = code, name = name, date = date, classIds = classIds, language = language, questionCount = key.size, key = key,
                points = List(key.size) { 1.0 }, sections = sections, header = header, paperId = paperId)

        fun from(o: JSONObject): Quiz {
            val key = o.strings("key")
            return Quiz(o.getString("id"), o.optInt("code"), o.optString("name"), o.optString("date"), o.strings("classIds"), o.optString("language", "ar"),
                o.optInt("questionCount", key.size), o.optJSONObject("sheet")?.let { runCatching { QuizSheet.from(it) }.getOrNull() }, key, o.doubles("points"),
                o.optJSONArray("sections")?.objects()?.map { QuizSection.from(it) } ?: emptyList(), QuizHeader.from(o.optJSONObject("header")),
                o.str("paperId"), o.optBoolean("deleted"), o.optJSONArray("skills")?.objects()?.map { QuizSection.from(it) } ?: emptyList(),
                runCatching { o.optJSONArray("paperSheets")?.objects()?.map { PaperSheet.from(it) } }.getOrNull() ?: emptyList())
        }
    }
}

data class Scan(
    val id: String = newId(), val quizId: String, val studentId: String?, val gradalId: String, val answers: List<String>,
    val earned: Double, val possible: Double, val scannedAt: String, val edited: Boolean = false, val hasImage: Boolean, val deleted: Boolean = false,
    /** Graded on the question paper with this code; null = an answer sheet. */
    val paperCode: Int? = null,
) {
    fun json() = JSONObject().put("id", id).put("quizId", quizId).put("gradalId", gradalId).put("answers", JSONArray(answers)).put("earned", earned)
        .put("possible", possible).put("scannedAt", scannedAt).put("edited", edited).put("hasImage", hasImage).put("deleted", deleted)
        .apply { studentId?.let { put("studentId", it) }; paperCode?.let { put("paperCode", it) } }
    companion object {
        fun from(o: JSONObject) = Scan(o.getString("id"), o.optString("quizId"), o.str("studentId"), o.optString("gradalId"), o.strings("answers"),
            o.optDouble("earned", 0.0), o.optDouble("possible", 0.0), o.optString("scannedAt"), o.optBoolean("edited"), o.optBoolean("hasImage"), o.optBoolean("deleted"),
            if (o.has("paperCode") && !o.isNull("paperCode")) o.optInt("paperCode") else null)
    }
}

enum class Kind(val id: String) { MCQ("mcq"), TF("tf"); companion object { fun of(s: String?) = if (s == "tf") TF else MCQ } }

/**
 * A question written by the AI or by the teacher. answer: the right option's index; for true/false 0 = true, 1 = false.
 * skill ("" = none) and reasons (the misunderstanding behind each option, "" for the right one; may be empty) are for
 * the teacher only and never printed.
 */
data class Question(
    val id: String = newId(), val kind: Kind, val text: String, val options: List<String>, val answer: Int, val section: Int? = null,
    val skill: String = "", val reasons: List<String> = emptyList(),
) {
    val letter get() = Grading.letters[answer.coerceIn(0, 3)]
    fun json() = JSONObject().put("id", id).put("kind", kind.id).put("text", text).put("options", JSONArray(options)).put("answer", answer)
        .put("skill", skill).put("reasons", JSONArray(reasons)).apply { section?.let { put("section", it) } }
    companion object {
        fun from(o: JSONObject) = Question(o.optString("id").ifEmpty { newId() }, Kind.of(o.optString("kind")), o.optString("text"), o.strings("options"),
            o.optInt("answer"), if (o.has("section") && !o.isNull("section")) o.optInt("section") else null,
            o.str("skill") ?: "", o.strings("reasons"))
    }
}

/** One part of the paper as the teacher names it, its kind and how many. */
data class PaperSection(val id: String = newId(), val name: String, val kind: Kind, val count: Int) {
    fun json() = JSONObject().put("id", id).put("name", name).put("kind", kind.id).put("count", count)
    companion object {
        fun from(o: JSONObject) = PaperSection(o.optString("id").ifEmpty { newId() }, o.optString("name"), Kind.of(o.optString("kind")), o.optInt("count"))
        fun defaults(language: String) = if (language == "ar")
            listOf(PaperSection(name = "السؤال الأول: اختر الإجابة الصحيحة", kind = Kind.MCQ, count = 15), PaperSection(name = "السؤال الثاني: ضع علامة صح أو خطأ", kind = Kind.TF, count = 5))
        else listOf(PaperSection(name = "Multiple Choice", kind = Kind.MCQ, count = 15), PaperSection(name = "True or False", kind = Kind.TF, count = 5))
    }
}

/** Where the students answer: it only decides which papers come first. Both ways can always be printed and graded. */
enum class AnswerWay(val id: String) { QUESTIONS("questions"), SHEET("sheet"), BOTH("both") }

data class PaperRequest(
    val name: String, val subject: String, val grade: String, val language: String, val classIds: List<String>, val bookId: String,
    val pageFrom: Int, val pageTo: Int, val mcq: Int, val tf: Int, val notes: String, val sections: List<PaperSection>? = null,
    val answerWay: AnswerWay? = null,       // null (older tests) = both
) {
    val parts: List<PaperSection> get() {
        if (!sections.isNullOrEmpty()) return sections
        val names = PaperSection.defaults(language)
        return listOf(PaperSection(name = names[0].name, kind = Kind.MCQ, count = mcq), PaperSection(name = names[1].name, kind = Kind.TF, count = tf)).filter { it.count > 0 }
    }
    fun json() = JSONObject().put("name", name).put("subject", subject).put("grade", grade).put("language", language).put("classIds", JSONArray(classIds))
        .put("bookId", bookId).put("pageFrom", pageFrom).put("pageTo", pageTo).put("mcq", mcq).put("tf", tf).put("notes", notes)
        .apply { sections?.let { put("sections", JSONArray(it.map { s -> s.json() })) }; answerWay?.let { put("answerWay", it.id) } }
    companion object {
        fun from(o: JSONObject) = PaperRequest(o.optString("name"), o.optString("subject"), o.optString("grade"), o.optString("language", "ar"),
            o.strings("classIds"), o.optString("bookId"), o.optInt("pageFrom", 1), o.optInt("pageTo", 1), o.optInt("mcq"), o.optInt("tf"),
            o.optString("notes"), o.optJSONArray("sections")?.objects()?.map { PaperSection.from(it) }, AnswerWay.entries.firstOrNull { it.id == o.str("answerWay") })
    }
}

data class Paper(val id: String = newId(), val createdAt: String, val request: PaperRequest, val questions: List<Question>, val providers: List<String>, val quizId: String? = null,
    val note: String? = null) {      // what the teacher must know of the writing: pages that could not be read
    fun json() = JSONObject().put("id", id).put("createdAt", createdAt).put("request", request.json()).put("questions", JSONArray(questions.map { it.json() }))
        .put("providers", JSONArray(providers)).apply { quizId?.let { put("quizId", it) }; note?.let { put("note", it) } }
    companion object {
        fun from(o: JSONObject) = Paper(o.getString("id"), o.optString("createdAt"), PaperRequest.from(o.getJSONObject("request")),
            o.optJSONArray("questions")?.objects()?.map { Question.from(it) } ?: emptyList(), o.strings("providers"), o.str("quizId"), o.str("note"))
    }
}

/** One exercise of a lesson, with its answer (for the teacher's copy only). */
data class LessonExercise(val text: String, val answer: String) {
    fun json() = JSONObject().put("text", text).put("answer", answer)
    companion object { fun from(o: JSONObject) = LessonExercise(o.optString("text"), o.optString("answer")) }
}

/** «الحصة القادمة» for one group: a 10-minute activity, two exercises and a five-question follow-up quiz. It names no student. */
data class Lesson(
    val quizId: String, val classId: String, val groupKey: String, val createdAt: String, val skill: String, val mistake: String, val size: Int,
    val activity: String, val exercises: List<LessonExercise>, val quiz: List<Question>,
) {
    val id get() = id(quizId, classId, groupKey)
    fun json() = JSONObject().put("quizId", quizId).put("classId", classId).put("groupKey", groupKey).put("createdAt", createdAt).put("skill", skill)
        .put("mistake", mistake).put("size", size).put("activity", activity).put("exercises", JSONArray(exercises.map { it.json() })).put("quiz", JSONArray(quiz.map { it.json() }))
    companion object {
        fun id(quizId: String, classId: String, groupKey: String) = "$quizId|$classId|$groupKey"
        fun from(o: JSONObject) = Lesson(o.getString("quizId"), o.optString("classId"), o.getString("groupKey"), o.optString("createdAt"), o.optString("skill"),
            o.optString("mistake"), o.optInt("size"), o.optString("activity"), o.optJSONArray("exercises")?.objects()?.map { LessonExercise.from(it) } ?: emptyList(),
            o.optJSONArray("quiz")?.objects()?.map { Question.from(it) } ?: emptyList())
    }
}

data class Book(val id: String, val name: String, val pages: Int, val size: Int, val addedAt: String) {
    fun json() = JSONObject().put("id", id).put("name", name).put("pages", pages).put("size", size).put("addedAt", addedAt)
    companion object { fun from(o: JSONObject) = Book(o.getString("id"), o.optString("name"), o.optInt("pages"), o.optInt("size"), o.optString("addedAt")) }
}

data class Settings(
    val schoolLines: List<String> = listOf("المملكة العربية السعودية", "وزارة التعليم", "", ""), val schoolName: String = "",
    val teacher: String = "", val logoPNG: ByteArray? = null, val ministryLogo: Boolean = true,
    val classShare: Int = InterventionConfig.CLASS_SHARE,    // percent of weak students that makes a skill the class's weakness
) {
    val lines get() = schoolLines.map { it.trim() }.filter { it.isNotEmpty() }
    fun json() = JSONObject().put("schoolLines", JSONArray(schoolLines)).put("schoolName", schoolName).put("teacher", teacher).put("ministryLogo", ministryLogo).put("classShare", classShare)
        .apply { logoPNG?.let { put("logoPNG", Base64.encodeToString(it, Base64.NO_WRAP)) } }
    override fun equals(other: Any?) = other is Settings && json().toString() == other.json().toString()
    override fun hashCode() = json().toString().hashCode()
    companion object {
        fun from(o: JSONObject?): Settings {
            if (o == null) return Settings()
            return Settings(if (o.has("schoolLines")) o.strings("schoolLines") else Settings().schoolLines, o.optString("schoolName"), o.optString("teacher"),
                o.str("logoPNG")?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }, o.optBoolean("ministryLogo", true), o.optInt("classShare", InterventionConfig.CLASS_SHARE))
        }
    }
}

/** Grading rule: question i counts when key[i] is not empty; it earns points[i] when the answer is one letter in key[i]. */
object Grading {
    val letters = listOf("A", "B", "C", "D")
    val arabicLetters = listOf("أ", "ب", "ج", "د")

    fun display(letter: String, language: String?): String =
        if (language != "ar") letter else letter.map { ch -> letters.indexOf(ch.toString()).let { if (it >= 0) arabicLetters[it] else ch.toString() } }.joinToString("")

    fun isCorrect(answer: String, key: String) = answer.length == 1 && key.contains(answer)

    fun perQuestion(quiz: Quiz, answers: List<String>): List<Double> = (0 until maxOf(quiz.questionCount, 0)).map { i ->
        val accepted = quiz.key.getOrElse(i) { "" }
        if (accepted.isNotEmpty() && isCorrect(answers.getOrElse(i) { "" }, accepted)) quiz.point(i) else 0.0
    }

    fun grade(quiz: Quiz, answers: List<String>): Pair<Double, Double> {
        var earned = 0.0; var possible = 0.0
        for (i in 0 until quiz.questionCount) {
            val accepted = quiz.key.getOrElse(i) { "" }
            if (accepted.isEmpty()) continue
            possible += quiz.point(i)
            if (isCorrect(answers.getOrElse(i) { "" }, accepted)) earned += quiz.point(i)
        }
        return earned to possible
    }
}

fun fmt(v: Double) = if (v == Math.rint(v) && Math.abs(v) < 1e9) v.toLong().toString() else String.format(java.util.Locale.US, "%.1f", v)
fun percentOf(earned: Double, possible: Double) = if (possible > 0) earned / possible * 100 else 0.0

fun countWord(n: Int, one: String, two: String, few: String, many: String) = when { n == 1 -> one; n == 2 -> two; n in 3..10 -> "$n $few"; else -> "$n $many" }
fun questionsWord(n: Int) = countWord(n, "سؤال واحد", "سؤالان", "أسئلة", "سؤالًا")
fun pagesWord(n: Int) = countWord(n, "صفحة واحدة", "صفحتان", "صفحات", "صفحة")
fun sheetsWord(n: Int) = countWord(n, "ورقة واحدة", "ورقتان", "أوراق", "ورقة")
fun studentsWord(n: Int) = countWord(n, "طالب واحد", "طالبان", "طلاب", "طالبًا")
fun classesWord(n: Int) = countWord(n, "فصل واحد", "فصلان", "فصول", "فصلًا")

/** A mark read left to right inside Arabic text: 18 / 20. */
fun markText(earned: Double, possible: Double) = "\u2066${fmt(earned)} / ${fmt(possible)}\u2069"

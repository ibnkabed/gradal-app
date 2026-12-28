package com.ibnkabed.gradal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class StoreError(message: String) : Exception(message)

/** What the scanner shows after a paper is accepted. */
data class ResultCard(val quizName: String, val name: String, val known: Boolean, val score: String, val percent: Int?)

/** One printable paper of a quiz. */
data class PrintItem(val kind: String, val classId: String?, val title: String, val note: String = "") { val id get() = if (classId != null) "class-$classId" else kind }

/**
 * Everything Gradal keeps, in the app's own files: store.json, books/<id>.pdf, texts/<bookId>-p<page>.txt (a page
 * Gemini transcribed, kept because reading it costs a call), scans/<id>.jpg and prints/<quizId>/ —
 * the same layout and store.json shape as the iPhone app (ios/Gradal/Model/Store.swift), so a backup restores on either.
 */
class Store(private val context: Context, val folder: File = File(context.filesDir, "Gradal")) {
    private val images get() = File(folder, "scans")
    private val booksDir get() = File(folder, "books")
    private val prints get() = File(folder, "prints")
    private val textsDir get() = File(folder, "texts")

    var classes = mutableListOf<SchoolClass>(); private set
    var students = mutableListOf<Student>(); private set
    var quizzes = mutableListOf<Quiz>(); private set
    var scans = mutableListOf<Scan>(); private set
    var papers = mutableListOf<Paper>(); private set
    var books = mutableListOf<Book>(); private set
    var lessons = mutableListOf<Lesson>(); private set
    var settings = Settings(); private set

    var version by mutableIntStateOf(0); private set

    /** What the teacher must know about their data (a damaged file, a save that failed), until they close it. */
    var notice by mutableStateOf<String?>(null)

    val layout: SheetLayouts? = runCatching { SheetLayouts(JSONObject(context.assets.open("sheet-layouts.json").use { it.readBytes().toString(Charsets.UTF_8) })) }.getOrNull()

    /** The frame of the self-grading question paper. */
    val paperLayout: SheetLayouts? = runCatching { SheetLayouts(JSONObject(context.assets.open("paper-layout.json").use { it.readBytes().toString(Charsets.UTF_8) })) }.getOrNull()

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
        load()
    }

    private fun load() {
        finishRestore()
        listOf(folder, images, booksDir, prints, textsDir).forEach { it.mkdirs() }
        booksDir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }      // a copy that was cut short
        val f = File(folder, "store.json")
        val read = if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrNull() else JSONObject()
        val o = read ?: JSONObject()
        fun <T> list(key: String, f: (JSONObject) -> T) = (o.optJSONArray(key)?.objects() ?: emptyList()).mapNotNull { runCatching { f(it) }.getOrNull() }.toMutableList()
        classes = list("classes", SchoolClass::from); students = list("students", Student::from); quizzes = list("quizzes", Quiz::from)
        scans = list("scans", Scan::from); papers = list("papers", Paper::from); books = list("books", Book::from); lessons = list("lessons", Lesson::from)
        settings = Settings.from(o.optJSONObject("settings"))
        // a file that cannot be read whole is kept beside the new one, never written over
        val lists = mapOf("classes" to classes, "students" to students, "quizzes" to quizzes, "scans" to scans, "papers" to papers, "books" to books, "lessons" to lessons)
        if (read == null || lists.any { (key, list) -> list.size < (o.optJSONArray(key)?.length() ?: 0) }) {
            val kept = File(folder, "store-damaged-${System.currentTimeMillis()}.json")
            val saved = if (read == null) f.renameTo(kept) else runCatching { f.copyTo(kept) }.isSuccess
            notice = "ملف بياناتك تالف" + (if (read == null) "، فبدأ التطبيق ببيانات فارغة." else " في جزء منه، فلم يُقرأ ذلك الجزء.") +
                (if (saved) " وبقيت نسخة من الملف التالف في الجوال." else "") + " إن كانت عندك نسخة احتياطية فاستعدها من «الإعدادات»."
            if (read != null && saved) save()      // told once
        }
        upgradeSheets()
        version++
    }

    /** Quizzes saved with an older sheet layout get their positions again. */
    private fun upgradeSheets() {
        val l = layout ?: return
        var changed = false
        for (i in quizzes.indices) {
            val q = quizzes[i]
            if (q.deleted || q.sheet?.version == SheetGeometry.VERSION) continue
            runCatching { SheetGeometry.compute(q.questionCount, q.sections, q.isArabic, l) }.getOrNull()?.let { quizzes[i] = q.copy(sheet = it); changed = true }
        }
        for (i in quizzes.indices) {
            val q = quizzes[i]
            if (q.deleted || q.paperSheet?.version == paperLayout?.version) continue
            val made = layOutPaper(q, paper(q.paperId) ?: continue, false)
            if (made.paperReady) { quizzes[i] = made; changed = true }
        }
        if (changed) { clearAllPrints(); save() }
    }

    private fun save() {
        val o = JSONObject()
            .put("classes", JSONArray(classes.map { it.json() })).put("students", JSONArray(students.map { it.json() }))
            .put("quizzes", JSONArray(quizzes.map { it.json() })).put("scans", JSONArray(scans.map { it.json() }))
            .put("papers", JSONArray(papers.map { it.json() })).put("books", JSONArray(books.map { it.json() }))
            .put("lessons", JSONArray(lessons.map { it.json() })).put("settings", settings.json())
        val tmp = File(folder, "store.json.tmp")
        try {
            FileOutputStream(tmp).use { it.write(o.toString().toByteArray()); it.fd.sync() }
            Files.move(tmp.toPath(), File(folder, "store.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            notice = "تعذّر حفظ بياناتك في الجوال. تحقق من المساحة الفارغة، ثم أعد ما فعلته."
        }
        version++
    }

    fun imageFile(scanId: String) = File(images, "$scanId.jpg")
    fun bookFile(id: String) = File(booksDir, "$id.pdf")

    // reading

    val activeQuizzes get() = quizzes.filter { !it.deleted }.sortedWith(compareByDescending<Quiz> { it.date }.thenBy { it.name })
    val drafts get() = papers.filter { it.quizId == null }.sortedByDescending { it.createdAt }
    fun paper(id: String?) = papers.firstOrNull { it.id == id }
    val activeClasses get() = classes.filter { !it.deleted && it.archived == null }.sortedWith(compareBy({ it.prefix }, { it.name }))
    val activeStudents get() = students.filter { !it.deleted && it.archived == null }

    fun studentsInClass(classId: String): List<Student> {
        val archived = classes.firstOrNull { it.id == classId }?.archived != null
        return students.filter { s -> !s.deleted && classId in s.classIds && (if (archived) s.archivedActive ?: false else s.archived == null && s.active) }
            .sortedWith(compareBy({ it.order }, { it.name }))
    }

    fun className(id: String) = classes.firstOrNull { it.id == id }?.name ?: ""

    fun studentsFor(quiz: Quiz): List<Student> {
        val all = activeStudents.filter { it.active }.sortedBy { it.name }
        return all.filter { s -> s.classIds.any { it in quiz.classIds } } + all.filter { s -> s.classIds.none { it in quiz.classIds } }
    }

    fun quiz(id: String?) = quizzes.firstOrNull { it.id == id && !it.deleted }
    fun quiz(code: Int) = quizzes.firstOrNull { it.code == code && !it.deleted }
    fun scan(id: String) = scans.firstOrNull { it.id == id && !it.deleted }
    fun student(id: String?) = students.firstOrNull { it.id == id && !it.deleted }

    fun studentFor(gradalId: String, classIds: List<String>): Student? {
        if (gradalId.isEmpty() || '?' in gradalId) return null
        val inQuiz = students.filter { !it.deleted && it.gradalId == gradalId && it.classIds.any { c -> c in classIds } }
        (inQuiz.firstOrNull { it.archived == null && it.active } ?: inQuiz.firstOrNull { it.archived == null }
            ?: inQuiz.firstOrNull { it.archivedActive ?: it.active } ?: inQuiz.firstOrNull())?.let { return it }
        val current = activeStudents.filter { it.gradalId == gradalId }
        return current.firstOrNull { it.active } ?: current.firstOrNull()
    }

    fun resolvedStudent(scan: Scan, quiz: Quiz) = student(scan.studentId) ?: studentFor(scan.gradalId, quiz.classIds)

    fun displayName(scan: Scan, quiz: Quiz): String {
        resolvedStudent(scan, quiz)?.let { return it.name }
        return if (scan.gradalId.replace("?", "").isEmpty()) "بلا رقم" else "رقم غير معروف ${scan.gradalId}"
    }

    fun scansFor(quizId: String) = scans.filter { it.quizId == quizId && !it.deleted }.sortedByDescending { it.scannedAt }

    /** The newest scan per student counts; unknown IDs count per read ID. */
    fun countedScans(quiz: Quiz): List<Scan> {
        val seen = HashSet<String>()
        return scansFor(quiz.id).filter { scan ->
            val key = resolvedStudent(scan, quiz)?.let { "s:" + it.id } ?: if (scan.gradalId.isNotEmpty() && '?' !in scan.gradalId) "g:" + scan.gradalId else "x:" + scan.id
            seen.add(key)
        }
    }

    fun grade(scan: Scan, quiz: Quiz) = Grading.grade(quiz, scan.answers)

    fun card(scan: Scan, quiz: Quiz): ResultCard {
        val (e, p) = grade(scan, quiz)
        return ResultCard(quiz.name, displayName(scan, quiz), resolvedStudent(scan, quiz) != null, "${fmt(e)} من ${fmt(p)}", Math.round(percentOf(e, p)).toInt())
    }

    /** Quiz code -> (question count, positions) for the scanner. */
    val scanGrids get() = quizzes.filter { !it.deleted }.associate { q -> q.code to (q.questionCount to (if (q.sheetReady) q.sheet?.questionBubbles else null)) }

    // quizzes

    private fun freeCode(): Int { val used = quizzes.flatMap { q -> listOf(q.code) + q.paperSheets.map { it.code } }.toSet(); return (1000..9999).filter { it !in used }.randomOrNull() ?: 1000 }

    /**
     * The self-grading question paper's places. When the bubbles moved, the new layout gets a code of its own; the copies
     * printed before stay readable while they ask the same questions in the same order.
     */
    private fun layOutPaper(quiz: Quiz, paper: Paper, keepOld: Boolean): Quiz {
        val old = if (keepOld) quiz.paperSheets.filter { it.questions.size == quiz.questionCount } else emptyList()
        val made = paperLayout?.let { GradedPaperPDF.make(quiz, paper, settings, it, old.lastOrNull()?.code ?: 1000, null) }?.sheet ?: return quiz.copy(paperSheets = emptyList())
        if (old.lastOrNull()?.matches(made) == true) return quiz.copy(paperSheets = old)
        var code: Int
        do code = freeCode() while (code == quiz.code || quiz.paperSheets.any { it.code == code })
        return quiz.copy(paperSheets = (old + made.copy(code = code)).takeLast(4))
    }

    fun saveQuiz(input: Quiz, newPaper: Paper? = null): Quiz {
        val l = layout ?: throw StoreError("ملف شكل الورقة مفقود من التطبيق")
        val name = input.name.trim()
        if (name.isEmpty()) throw StoreError("اكتب اسم الاختبار")
        val n = input.key.size
        var quiz = input.copy(name = name, questionCount = n, points = (input.points + List(maxOf(0, n - input.points.size)) { 1.0 }).take(n))
        if (quiz.code == 0) quiz = quiz.copy(code = freeCode())
        quiz = quiz.copy(sheet = SheetGeometry.compute(n, quiz.sections, quiz.isArabic, l))
        val oldPaper = paper(quiz.paperId)
        (newPaper ?: oldPaper)?.let { p -> quiz = layOutPaper(quiz, p, oldPaper?.questions?.map { it.id } == p.questions.map { it.id }) }
        val i = quizzes.indexOfFirst { it.id == quiz.id }
        if (i >= 0) quizzes[i] = quiz else quizzes += quiz
        for (j in scans.indices) if (scans[j].quizId == quiz.id) { val (e, p) = Grading.grade(quiz, scans[j].answers); scans[j] = scans[j].copy(earned = e, possible = p) }
        clearPrints(quiz.id); save()
        return quiz
    }

    fun saveManualQuiz(id: String?, name: String, subject: String, language: String, classIds: List<String>, key: List<String>, skills: List<QuizSection> = emptyList()): Quiz {
        SkillRules.problem(skills, key.size)?.let { throw StoreError(it) }
        val base = quiz(id) ?: Quiz.make(0, name, today(), classIds, language, key, emptyList(), QuizHeader())
        return saveQuiz(base.copy(name = name, language = language, classIds = classIds, key = key, skills = SkillRules.cleaned(skills, key.size), header = base.header.copy(subject = subject, title = name, extra = teacherLine(language))))
    }

    fun deleteQuiz(id: String) {
        val i = quizzes.indexOfFirst { it.id == id }; if (i < 0) return
        quizzes[i] = quizzes[i].copy(deleted = true); papers.removeAll { it.quizId == id }; lessons.removeAll { it.quizId == id }; clearPrints(id); save()
    }

    // skills and the next lesson

    data class SkillData(val papers: List<SkillPaper>, val roster: Int, val missing: List<String>)

    /**
     * The counted papers of a class ("" = every paper of the test, unknown IDs too), and the active students of the class
     * (or of the test's classes) who have none.
     */
    fun skillPapers(quiz: Quiz, classId: String): SkillData {
        val roster = (if (classId.isEmpty()) quiz.classIds else listOf(classId)).flatMap { studentsInClass(it) }.distinctBy { it.id }
        val order = roster.withIndex().associate { it.value.id to it.index }
        val handed = HashSet<String>()
        val papers = countedScans(quiz).mapNotNull { scan ->
            val student = resolvedStudent(scan, quiz)
            if (classId.isNotEmpty() && student?.classIds?.contains(classId) != true) return@mapNotNull null
            student?.let { handed += it.id }
            SkillPaper(student?.id ?: scan.id, displayName(scan, quiz), scan.answers)
        }.sortedBy { order[it.id] ?: Int.MAX_VALUE }
        return SkillData(papers, roster.size, roster.filter { it.id !in handed }.map { it.name })
    }

    fun skillItems(quiz: Quiz) = SkillRules.items(quiz, paper(quiz.paperId))
    /** «أولوية المتابعة»: the class's active students over its scanned tests, oldest first. */
    fun priorities(classId: String): PriorityReport {
        val roster = studentsInClass(classId); val ids = roster.map { it.id }.toSet()
        val tests = quizzes.filter { !it.deleted && classId in it.classIds }.sortedBy { it.date }.mapNotNull { quiz ->
            val papers = skillPapers(quiz, classId).papers.filter { it.id in ids }
            val percents = papers.mapNotNull { p -> val (e, n) = Grading.grade(quiz, p.answers); if (n > 0) p.id to Math.round(percentOf(e, n)).toInt() else null }.toMap()
            if (percents.isEmpty()) null else ClassTest(skillItems(quiz), papers, percents)
        }
        return InterventionRules.report(roster.map { GroupStudent(it.id, it.name) }, tests)
    }

    /** Nothing printed depends on it, so the printouts are kept. */
    fun setClassShare(percent: Int) { settings = settings.copy(classShare = percent); save() }

    fun lesson(id: String) = lessons.firstOrNull { it.id == id }
    fun saveLesson(lesson: Lesson) { val i = lessons.indexOfFirst { it.id == lesson.id }; if (i >= 0) lessons[i] = lesson else lessons += lesson; save() }
    fun lessonHtml(lesson: Lesson, quiz: Quiz, teacher: Boolean) = PaperHtml.lesson(lesson, quiz, settings, headerLogo, teacher)

    private fun teacherLine(language: String) = settings.teacher.trim().let { if (it.isEmpty()) "" else (if (language == "ar") "المعلم: " else "Teacher: ") + it }

    // papers

    fun saveDraft(paper: Paper) { val i = papers.indexOfFirst { it.id == paper.id }; if (i >= 0) papers[i] = paper else papers += paper; save() }
    fun deleteDraft(id: String) { papers.removeAll { it.id == id && it.quizId == null }; save() }

    /** The paper becomes (or updates) its quiz: its parts in order, a section for each. */
    fun approve(input: Paper): Quiz {
        input.questions.forEachIndexed { n, q ->
            if (q.text.isBlank() || (q.kind == Kind.MCQ && (q.options.size != 4 || q.options.any { it.isBlank() }))) throw StoreError("السؤال ${n + 1} ناقص: نص السؤال وأربعة بدائل")
        }
        val parts = input.request.parts
        val names = ExamMaker.sectionNames[input.request.language] ?: emptyMap()
        val groups = parts.mapIndexed { i, part -> part.name to input.questions.filter { it.section == i } }.toMutableList()
        for (kind in Kind.entries) {
            val loose = input.questions.filter { (it.section == null || it.section >= parts.size) && it.kind == kind }
            if (loose.isNotEmpty()) groups += (names[kind] ?: "") to loose
        }
        val kept = groups.filter { it.second.isNotEmpty() }
        val questions = kept.flatMap { it.second }.map { it.copy(skill = ExamMaker.squash(it.skill)) }
        if (questions.size !in SheetGeometry.MIN_QUESTIONS..SheetGeometry.MAX_QUESTIONS) throw StoreError("عدد الأسئلة من ${SheetGeometry.MIN_QUESTIONS} إلى ${SheetGeometry.MAX_QUESTIONS}")
        val req = input.request
        var start = 1
        val sections = kept.map { (name, qs) -> QuizSection(name, start, start + qs.size - 1).also { start += qs.size } }
        val key = questions.map { it.letter }
        val header = QuizHeader(req.subject, req.name, req.grade, teacherLine(req.language))
        val base = quiz(input.quizId) ?: Quiz.make(0, req.name, today(), req.classIds, req.language, key, sections, header, input.id)
        val saved = saveQuiz(base.copy(name = req.name, classIds = req.classIds, language = req.language, key = key, points = List(key.size) { 1.0 },
            sections = sections, header = header, paperId = input.id), input.copy(questions = questions))
        saveDraft(input.copy(questions = questions, quizId = saved.id))
        return saved
    }

    // books

    /**
     * Copies the whole PDF in, whatever its size (a school book reaches 300 MB): piece by piece to the disk, never in
     * memory. `progress` gets the percent.
     */
    suspend fun addBook(uri: Uri, displayName: String, progress: (Int) -> Unit = {}): Book {
        val tmp = File(booksDir, "${newId()}.tmp")
        try {
            val (id, pages) = withContext(Dispatchers.IO) {
                val id = copyBook(uri, tmp, progress)
                id to if (books.any { it.id == id }) 0 else runCatching { BookText.pageCount(tmp) }.getOrDefault(0)
            }
            books.firstOrNull { it.id == id }?.let { return it }
            if (pages <= 0) throw StoreError("تعذّر فتح ملف PDF: قد يكون تالفًا أو محميًا بكلمة مرور")
            val size = tmp.length()
            if (!tmp.renameTo(bookFile(id))) throw StoreError("تعذّر حفظ الكتاب في الجوال")
            val book = Book(id, displayName.removeSuffix(".pdf").removeSuffix(".PDF"), pages, size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), stamp())
            books += book; save()
            return book
        } finally { tmp.delete() }
    }

    /** The PDF in `out`; returns the book's id, from its SHA-256. */
    private fun copyBook(uri: Uri, out: File, progress: (Int) -> Unit): String {
        val total = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
        }.getOrNull() ?: 0L
        if (total > 0 && total > folder.usableSpace) throw StoreError(NO_SPACE)
        val sha = MessageDigest.getInstance("SHA-256")
        val input = try { context.contentResolver.openInputStream(uri) } catch (e: Exception) { null } ?: throw StoreError("تعذّر فتح الملف")
        try {
            input.use {
                out.outputStream().use { to ->
                    val piece = ByteArray(256 * 1024)
                    var done = 0L; var shown = -1
                    while (true) {
                        val n = input.read(piece)
                        if (n < 0) break
                        if (done == 0L && (n < 5 || String(piece, 0, 5, Charsets.ISO_8859_1) != "%PDF-")) throw StoreError("الملف ليس PDF")
                        sha.update(piece, 0, n); to.write(piece, 0, n); done += n
                        val percent = if (total > 0) (done * 100 / total).toInt().coerceAtMost(100) else 0
                        if (percent != shown) { shown = percent; progress(percent) }
                    }
                    if (done == 0L) throw StoreError("الملف فارغ")
                }
            }
        } catch (e: IOException) { throw StoreError(if (folder.usableSpace < 20_000_000) NO_SPACE else "انقطعت قراءة الملف. نزّله في الجوال أولًا ثم أضفه.") }
        return sha.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    fun deleteBook(id: String) {
        textsDir.listFiles { f -> f.name.startsWith("$id-p") }?.forEach { it.delete() }
        books.removeAll { it.id == id }
        bookFile(id).delete()
        save()
    }

    private fun pageFile(bookId: String, page: Int) = File(textsDir, "$bookId-p$page.txt")
    /** A page Gemini transcribed, kept for every test that has it. */
    fun pageText(bookId: String, page: Int): String? = pageFile(bookId, page).takeIf { it.exists() }?.readText()
    fun savePageText(bookId: String, page: Int, text: String) { if (books.any { it.id == bookId }) pageFile(bookId, page).writeText(text) }

    // students

    private fun applyRoster(imported: List<ImportedClass>): List<RosterSummary> {
        val s = Roster.merge(imported, classes, students); relinkUnknown(); clearAllPrints(); save(); return s
    }

    fun importStudents(data: ByteArray, filename: String, className: String) = applyRoster(StudentsImport.read(data, filename, className))
    fun pasteStudents(text: String, className: String) = applyRoster(StudentsImport.pasted(text, className))
    suspend fun importStudentsPdf(data: ByteArray, className: String, ai: Ai) = applyRoster(StudentsText.fromPdf(data, className, ai))

    fun addStudent(name: String, className: String): Student {
        val s = Roster.addStudent(name, className, classes, students); relinkUnknown(); clearAllPrints(); save(); return s
    }

    fun archiveClass(id: String) { Roster.archiveClass(id, classes, students); save() }
    fun startNewYear() { Roster.archiveAll(classes, students); save() }

    private fun relinkUnknown() {
        for (i in scans.indices) if (scans[i].studentId == null) {
            val q = quiz(scans[i].quizId) ?: continue
            scans[i] = scans[i].copy(studentId = studentFor(scans[i].gradalId, q.classIds)?.id)
        }
    }

    // settings

    fun updateSettings(s: Settings) { settings = s.copy(classShare = settings.classShare); clearAllPrints(); save() }

    /** The logo printed in the header: the school's own, else the ministry's (bundled), else none. */
    val headerLogo: ByteArray? get() = settings.logoPNG?.takeIf { it.isNotEmpty() }
        ?: if (settings.ministryLogo) runCatching { context.assets.open("moe-logo.png").use { it.readBytes() } }.getOrNull() else null

    private fun logoBitmap(): Bitmap? = headerLogo?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    // scans

    /** Saves an accepted paper; null (nothing saved) when its quiz is not on this phone. */
    fun addScan(read: SheetRead, jpeg: ByteArray?): ResultCard? {
        val quiz = quiz(read.quizCode) ?: return null
        val id = newId()
        val hasImage = jpeg != null && runCatching { imageFile(id).writeBytes(jpeg) }.isSuccess
        val answers = (read.answers.take(quiz.questionCount) + List(maxOf(0, quiz.questionCount - read.answers.size)) { "" })
        val (e, p) = Grading.grade(quiz, answers)
        val scan = Scan(id, quiz.id, studentFor(read.studentId, quiz.classIds)?.id, read.studentId, answers, e, p, stamp(), false, hasImage)
        scans += scan; save()
        return card(scan, quiz)
    }

    /** The students of the quiz's classes, by number. */
    fun roster(quiz: Quiz) = quiz.classIds.flatMap { studentsInClass(it) }.distinctBy { it.id }.sortedWith(compareBy({ it.gradalId }, { it.name }))

    /** The students to pick from for a question paper: the quiz's own, or every current one when it has no class. */
    fun paperStudents(quiz: Quiz) = roster(quiz).ifEmpty { activeStudents.filter { it.active }.sortedBy { it.gradalId } }

    /** The student's class in this quiz. */
    fun className(student: Student, quiz: Quiz) = className(student.classIds.firstOrNull { it in quiz.classIds } ?: student.classIds.firstOrNull() ?: "")

    /** The counted paper of each known student. */
    fun scansByStudent(quiz: Quiz): Map<String, Scan> {
        val out = HashMap<String, Scan>()
        for (scan in countedScans(quiz)) resolvedStudent(scan, quiz)?.let { if (it.id !in out) out[it.id] = scan }
        return out
    }

    /** Saves a question paper once all its pages are read; the student was picked by the teacher. */
    fun addPaperScan(quiz: Quiz, student: Student, answers: List<String>, code: Int, jpeg: ByteArray?): Scan {
        val id = newId()
        val hasImage = jpeg != null && runCatching { imageFile(id).writeBytes(jpeg) }.isSuccess
        val (e, p) = Grading.grade(quiz, answers)
        val scan = Scan(id, quiz.id, student.id, student.gradalId, answers, e, p, stamp(), false, hasImage, paperCode = code)
        scans += scan; save()
        return scan
    }

    fun updateScan(scan: Scan) {
        val i = scans.indexOfFirst { it.id == scan.id }; if (i < 0) return
        val q = quiz(scan.quizId)
        val (e, p) = if (q != null) Grading.grade(q, scan.answers) else scan.earned to scan.possible
        scans[i] = scan.copy(earned = e, possible = p, edited = true); save()
    }

    fun deleteScan(id: String) { val i = scans.indexOfFirst { it.id == id }; if (i < 0) return; scans[i] = scans[i].copy(deleted = true); imageFile(id).delete(); save() }

    // printing

    fun printItems(quiz: Quiz): List<PrintItem> {
        val paper = paper(quiz.paperId)
        val graded = if (quiz.paperReady) listOf(PrintItem("graded", null, "ورقة الأسئلة للتصحيح", "الأسئلة والدوائر في ورقة واحدة، " + pagesWord(quiz.paperSheet!!.pages))) else emptyList()
        val rest = ArrayList<PrintItem>()
        if (paper != null) rest += PrintItem("paper", null, "ورقة الأسئلة", "للاستعمال مع ورقة الإجابة")
        for (cid in quiz.classIds) { val n = studentsInClass(cid).size; if (n > 0) rest += PrintItem("students", cid, "أوراق الإجابة ${className(cid)}", "باسم كل طالب، " + sheetsWord(n)) }
        rest += PrintItem("blank", null, "ورقة إجابة فارغة", "يظلّل الطالب رقمه بنفسه")
        val items = if (paper?.request?.answerWay == AnswerWay.SHEET) rest + graded else graded + rest      // the way chosen for this test comes first
        return items + (if (paper != null) listOf(PrintItem("model", null, "نموذج الإجابة", "للمعلم")) else emptyList()) + PrintItem("key", null, "مفتاح ورقة الإجابة", "للمعلم")
    }

    private fun safe(name: String, fallback: String) = name.filter { it !in "/\\:?*\"<>|" }.trim().ifEmpty { fallback }

    /** An answer-sheet PDF, made on first use and kept until the quiz, its class list or the settings change. */
    fun sheetFile(item: PrintItem, quiz: Quiz): File {
        val dir = File(prints, quiz.id).apply { mkdirs() }
        val file = File(dir, "${safe(quiz.name, "Gradal")} - ${item.title.replace("/", "-")}.pdf")
        if (file.exists()) return file
        if (item.kind == "graded") {
            val sheet = quiz.paperSheet
            val made = paper(quiz.paperId)?.let { p -> paperLayout?.let { l -> sheet?.let { GradedPaperPDF.make(quiz, p, settings, l, it.code, logoBitmap()) } } }
            if (sheet == null || made == null) throw StoreError("تعذّر تجهيز ورقة الأسئلة للتصحيح")
            if (!made.sheet.matches(sheet)) {        // a system update changed the font: this printing has new places
                val saved = saveQuiz(quiz)
                if (saved.paperSheet == sheet) throw StoreError("تعذّر تجهيز ورقة الأسئلة للتصحيح")
                return sheetFile(item, saved)
            }
            file.writeBytes(made.pdf)
            return file
        }
        val l = layout ?: throw StoreError("ملف شكل الورقة مفقود من التطبيق")
        val people = if (item.kind == "students" && item.classId != null) studentsInClass(item.classId).map { SheetPerson(it.name, it.gradalId, className(item.classId)) } else emptyList()
        file.writeBytes(AnswerSheetPDF.make(quiz, people, settings, l, item.kind == "key", logoBitmap()))
        return file
    }

    fun paperHtml(quiz: Quiz, mark: Boolean): String {
        val paper = paper(quiz.paperId) ?: throw StoreError("لا أسئلة محفوظة لهذا الاختبار")
        return PaperHtml.html(quiz, paper, settings, headerLogo, mark)
    }

    private fun clearPrints(quizId: String) = File(prints, quizId).deleteRecursively()
    private fun clearAllPrints() { prints.deleteRecursively(); prints.mkdirs() }

    private fun outDir() = File(context.cacheDir, "out").apply { mkdirs() }

    // record sheet and correction copies

    /** The quiz's classes with each student's points per question. */
    private fun recordClasses(quiz: Quiz): List<RecordClass> {
        val counted = countedScans(quiz)
        val byStudent = scansByStudent(quiz)
        var recordClasses = quiz.classIds.mapNotNull { id -> classes.firstOrNull { it.id == id && !it.deleted } }.map { cls ->
            RecordClass(cls.name, studentsInClass(cls.id).map { st -> RecordStudent(st.gradalId, st.name, byStudent[st.id]?.let { Grading.perQuestion(quiz, it.answers) }) })
        }
        if (recordClasses.isEmpty()) recordClasses = listOf(RecordClass(quiz.name.ifEmpty { "السجل" }, counted.mapNotNull { scan ->
            resolvedStudent(scan, quiz)?.let { RecordStudent(it.gradalId, it.name, Grading.perQuestion(quiz, scan.answers)) }
        }))
        return recordClasses
    }

    fun gradeReport(quiz: Quiz) = GradeReport(quiz.name, (0 until quiz.questionCount).map { if (quiz.key.getOrElse(it) { "" }.isEmpty()) 0.0 else quiz.point(it) },
        quiz.sections.map { RecordSection(it.name, it.from, it.to) }, recordClasses(quiz))

    /** A grade report as a PDF or an Excel file, for printing and sharing. */
    fun reportFile(quiz: Quiz, kind: ReportKind, pdf: Boolean): File {
        val report = gradeReport(quiz)
        return File(outDir(), "${safe(quiz.name, "Gradal")} - ${kind.title}.${if (pdf) "pdf" else "xlsx"}").apply { writeBytes(if (pdf) report.pdf(kind) else report.workbook(kind)) }
    }

    fun recordFile(quiz: Quiz): File {
        val data = RecordSheet.workbook(recordClasses(quiz), quiz.questionCount, quiz.sections.map { RecordSection(it.name, it.from, it.to) })
        return File(outDir(), "${safe(quiz.name, "Record")} (${quiz.code}).xlsx").apply { writeBytes(data) }
    }

    val bubbleRadiusMm get() = (layout?.bubbleDiameterMm ?: 3.6) / 2

    fun gradedPage(scan: Scan, quiz: Quiz): GradedPage.Page {
        val bubbles = quiz.sheet?.questionBubbles ?: emptyList()
        val earned = Grading.perQuestion(quiz, scan.answers)
        val qs = (0 until maxOf(quiz.questionCount, 0)).map { i ->
            GradedPage.Question(bubbles.getOrElse(i) { emptyList() }, scan.answers.getOrElse(i) { "" }, quiz.key.getOrElse(i) { "" }, earned.getOrElse(i) { 0.0 })
        }
        val (e, p) = grade(scan, quiz)
        return GradedPage.Page(GrayJpeg.bitmap(imageFile(scan.id)), qs, e, p, if (quiz.isArabic) "الدرجة" else "Score",
            if (quiz.isArabic) "صورة هذه الورقة غير متاحة" else "No photo of this paper")
    }

    /** The pages of the paper's correction copy: one, or a question paper's own pages. */
    fun gradedPages(scan: Scan, quiz: Quiz): Sequence<GradedPage.Page> {
        val sheet = quiz.paperSheets.firstOrNull { it.code == scan.paperCode } ?: return sequenceOf(scan).map { gradedPage(it, quiz) }
        val earned = Grading.perQuestion(quiz, scan.answers)
        val (e, p) = grade(scan, quiz)
        return (0 until sheet.pages).asSequence().map { n ->
            GradedPage.Page(GrayJpeg.part(imageFile(scan.id), n, sheet.pages), sheet.indices(n).filter { it < quiz.questionCount }.map { i ->
                GradedPage.Question(sheet.questions[i].bubbles, scan.answers.getOrElse(i) { "" }, quiz.key.getOrElse(i) { "" }, earned.getOrElse(i) { 0.0 })
            }, e, p, if (quiz.isArabic) "الدرجة" else "Score", if (quiz.isArabic) "صورة هذه الورقة غير متاحة" else "No photo of this paper",
                if (n == 0) GradedPage.Place.PAPER_FIRST else GradedPage.Place.PAPER_NEXT)
        }
    }

    /** The correction copy for the screen, a question paper's pages under each other. */
    fun gradedImage(scan: Scan, quiz: Quiz): Bitmap = GradedPage.column(gradedPages(scan, quiz).map { GradedPage.image(it, bubbleRadiusMm) }.toList())

    fun gradedPapersFile(quiz: Quiz): File {
        fun rank(scan: Scan): Triple<Int, Int, String> {
            val st = resolvedStudent(scan, quiz) ?: return Triple(Int.MAX_VALUE, Int.MAX_VALUE, scan.gradalId)
            return Triple(quiz.classIds.indexOfFirst { it in st.classIds }.let { if (it < 0) quiz.classIds.size else it }, st.order, st.name)
        }
        val list = countedScans(quiz).sortedWith(compareBy({ rank(it).first }, { rank(it).second }, { rank(it).third }))
        val data = GradedPage.pdf(list.asSequence().flatMap { gradedPages(it, quiz) }, bubbleRadiusMm)
        return File(outDir(), "${safe(quiz.name, "Papers")} (${quiz.code}) — ${if (quiz.isArabic) "الأوراق المصححة" else "Graded papers"}.pdf").apply { writeBytes(data) }
    }

    // backup: one zip of the folder, written and read piece by piece: the books in it are large
    // (prints are a cache and stay out)

    suspend fun exportBackup(dir: File = File(context.cacheDir, "out/backup")): File {
        save()
        return withContext(Dispatchers.IO) {
            dir.deleteRecursively(); dir.mkdirs()
            val out = File(dir, "Gradal-backup-${java.time.LocalDate.now()}.zip")
            try {
                ZipOutputStream(out.outputStream().buffered()).use { zip ->
                    zip.setLevel(1)       // a PDF is compressed already
                    folder.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") && !it.relativeTo(folder).path.startsWith("prints") }.forEach { f ->
                        zip.putNextEntry(ZipEntry(f.relativeTo(folder).invariantSeparatorsPath)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                    }
                }
            } catch (e: IOException) { out.delete(); throw StoreError(NO_SPACE) }
            out
        }
    }

    private val staging get() = File(folder.parentFile, folder.name + "-restore")
    private val previous get() = File(folder.parentFile, folder.name + "-old")

    /** Replaces everything with a backup's content: all of it is written and checked first, and only then swapped in. */
    suspend fun restoreBackup(uri: Uri) {
        withContext(Dispatchers.IO) {
            staging.deleteRecursively()
            try {
                unpack(uri)
                val o = runCatching { JSONObject(File(staging, "store.json").readText()) }.getOrNull()
                if (o?.optJSONArray("quizzes") == null) throw StoreError("هذا الملف ليس نسخة احتياطية من Gradal")
            } catch (e: StoreError) { staging.deleteRecursively(); throw e }
            catch (e: Exception) { staging.deleteRecursively(); throw StoreError("تعذّرت استعادة النسخة الاحتياطية، وبقيت بياناتك كما كانت") }
        }
        previous.deleteRecursively()
        if (!folder.renameTo(previous) || !staging.renameTo(folder)) {
            if (!folder.exists()) previous.renameTo(folder)
            staging.deleteRecursively()
            throw StoreError("تعذّرت استعادة النسخة الاحتياطية، وبقيت بياناتك كما كانت")
        }
        load()
    }

    private fun unpack(uri: Uri) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("no input")
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.removePrefix("Gradal/")
                if (e.isDirectory || name.startsWith("prints/")) continue
                if (name.startsWith("/") || "\\" in name || name.split("/").any { it.isEmpty() || it == "." || it == ".." }) throw StoreError("هذا الملف ليس نسخة احتياطية من Gradal")
                val out = File(staging, name)
                out.parentFile?.mkdirs()
                out.outputStream().use { zip.copyTo(it) }
            }
        }
    }

    /** After a restore, or one the phone cut short: the data folder is always a whole one. */
    private fun finishRestore() {
        if (!folder.exists() && previous.exists()) previous.renameTo(folder)
        previous.deleteRecursively()
        staging.deleteRecursively()
    }

    private companion object { const val NO_SPACE = "لا تكفي المساحة الفارغة في الجوال" }
}

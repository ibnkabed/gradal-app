package com.ibnkabed.gradal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * Gradal in the emulator. First the camera's reader is checked on real answer sheets: drawn by the app, rendered to a
 * picture, shaded like a student would (some blanks, one double mark), tilted, then read back. Then the screens: class
 * lists, a test with a ready key, its papers, scanned papers with their results, analysis and correction copy, the
 * record sheet and the grade reports, the question paper graded page by page, a test written from a book by a stand-in for the teacher's AI provider, and the settings. Each step
 * keeps a screenshot (`.github/workflows/android.yml` pulls them).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AppUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var fake: FakeAi
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = (ctx.applicationContext as GradalApp).state
    private val store get() = app.store

    class FakeAi : Ai {
        private var written = 0          // a running number: the questions come in several calls and must differ
        var calls = 0; var lastLesson = ""
        override val linked = listOf(LinkedProvider("gemini", "test-model", stamp()))
        override suspend fun chat(messages: List<Pair<String, String>>, jsonMode: Boolean, exclude: Set<String>, temperature: Double): Pair<String, String> {
            val system = messages.first().second; val user = messages.last().second
            if ("مراجع أسئلة" in system || "strict question reviewer" in system) return "{\"bad\":[]}" to "gemini"
            if ("نشاطًا واحدًا" in system) {
                lastLesson = user
                return JSONObject().put("activity", "1. وزّع البطاقات على المجموعة.\n2. رتّب خطوات صنع الغذاء.\n3. ناقش الخطأ.")
                    .put("exercises", JSONArray((1..2).map { JSONObject().put("text", "التمرين $it: اذكر ما تحتاجه النبتة.").put("answer", "الضوء والماء") }))
                    .put("quiz", JSONArray((1..5).map { JSONObject().put("text", "سؤال المتابعة رقم $it").put("options", JSONArray(listOf("الضوء", "الرمل", "الملح", "الحديد"))).put("answer", 0) })).toString() to "gemini"
            }
            calls++
            val mcq = Regex("(\\d+) (سؤال اختيار|multiple-choice)").find(user)?.groupValues?.get(1)?.toInt() ?: 0
            val tf = Regex("(\\d+) (عبارة صح|true/false)").find(user)?.groupValues?.get(1)?.toInt() ?: 0
            val qs = JSONArray()
            val skills = listOf("صنع الغذاء", "أجزاء النبتة", "حاجات النبتة")
            repeat(mcq) { val i = written++; qs.put(JSONObject().put("type", "mcq").put("text", "ما الذي تحتاجه النبتة لصنع غذائها؟ ($i)")
                .put("options", JSONArray(listOf("الضوء $i", "الرمل $i", "الملح $i", "الحديد $i"))).put("answer", 0)
                .put("skill", skills[i % 3]).put("why", JSONArray(listOf("", "يظن أن التربة هي الغذاء", "يخلط بين الأملاح والغذاء", "يظن أن المعادن هي الغذاء")))) }
            repeat(tf) { val i = written++; qs.put(JSONObject().put("type", "tf").put("text", "تصنع النبتة غذاءها في الأوراق ($i)").put("answer", i % 2 == 0).put("skill", skills[i % 3])) }
            return JSONObject().put("questions", qs).toString() to "gemini"
        }
        var pagesRead = 0; var biggestCall = 0; var gate: CompletableDeferred<Unit>? = null; var noGemini = false
        override suspend fun gemini(files: List<ByteArray>, mime: String, prompt: String, missing: String): String {
            if (noGemini) throw AIError(missing)
            gate?.await()
            pagesRead += files.size; biggestCall = maxOf(biggestCall, files.sumOf { it.size })
            return files.joinToString("\n") { "[[page]]\nA page read from its image: plants make their food by photosynthesis, using light, water and air." }
        }
    }

    @Before fun open() {
        fake = FakeAi()
        (ctx.applicationContext as GradalApp).state = AppState(Store(ctx), fake)
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun close() = scenario.close()

    private fun shotDir() = File(ctx.getExternalFilesDir(null), "uitest").apply { mkdirs() }

    /** On a busy machine the emulator's home screen may stop answering, and Android puts its window over the app. */
    private fun putAwaySystemErrors() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            val button = automation.rootInActiveWindow?.let { root -> listOf("android:id/aerr_wait", "android:id/aerr_close").firstNotNullOfOrNull { root.findAccessibilityNodeInfosByViewId(it).firstOrNull() } } ?: return
            button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Thread.sleep(500)
        }
        throw AssertionError("An Android error window stays over the app")
    }

    private fun shot(name: String) {
        putAwaySystemErrors()
        rule.waitForIdle(); Thread.sleep(600)
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(shotDir(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun save(name: String, bmp: Bitmap) = File(shotDir(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun waitFor(text: String, timeout: Long = 15_000) = rule.waitUntil(timeout) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String, substring: Boolean = false) {
        putAwaySystemErrors()
        val m = hasText(text, substring = substring) and hasClickAction()
        val seen = runCatching { rule.waitUntil(3_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
        if (!seen) runCatching { rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(m) }
        rule.waitUntil(15_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onAllNodes(m).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    private fun tapIcon(description: String) {
        val m = hasContentDescription(description) and hasClickAction()
        rule.waitUntil(15_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(m).onFirst().performClick()
        rule.waitForIdle()
    }

    private fun field(label: String, value: String) {
        val m = hasSetTextAction() and hasText(label, substring = true)
        if (rule.onAllNodes(m).fetchSemanticsNodes().isEmpty()) rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(m)
        rule.onAllNodes(m).onFirst().performTextInput(value)
        rule.waitForIdle()
    }
    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun <T> onMain(f: suspend () -> T): T = runBlocking(Dispatchers.Main) { f() }

    /** A PDF page as a picture at 8 px/mm. */
    private fun render(pdf: ByteArray, page: Int = 0): Bitmap {
        val f = File(ctx.cacheDir, "page.pdf").apply { writeBytes(pdf) }
        PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            r.openPage(page).use { p ->
                val bmp = Bitmap.createBitmap(1680, 2376, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                return bmp
            }
        }
    }

    /** Shades bubbles like a pencil would, then tilts and shrinks the page onto a grey desk, like a phone photo. */
    private fun shade(sheet: Bitmap, quiz: Quiz, answers: List<String>): Bitmap {
        return shade(sheet, quiz.sheet!!.questionBubbles, answers)
    }

    private fun shade(sheet: Bitmap, rows: List<List<List<Double>>>, answers: List<String>): Bitmap {
        val c = Canvas(sheet); val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 40) }
        val k = 8f
        rows.forEachIndexed { i, row ->
            answers.getOrElse(i) { "" }.forEach { l -> val j = Grading.letters.indexOf(l.toString()); if (j >= 0) c.drawCircle(row[j][0].toFloat() * k, row[j][1].toFloat() * k, 1.6f * k, ink) }
        }
        val photo = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888)
        val pc = Canvas(photo); pc.drawColor(Color.rgb(120, 120, 120))
        pc.drawBitmap(sheet, Matrix().apply { postScale(0.78f, 0.78f); postRotate(4f); postTranslate(160f, 60f) }, Paint(Paint.FILTER_BITMAP_FLAG))
        return photo
    }

    private fun quizFor(language: String, n: Int): Quiz {
        val key = List(n) { Grading.letters[(it * 7 + 3) % 4] }
        var q: Quiz? = null
        main { q = store.saveManualQuiz(null, if (language == "ar") "اختبار العلوم" else "Science Quiz", "العلوم", language, store.activeClasses.map { it.id }, key) }
        return q!!
    }

    @Test fun test1_ReaderReadsTheAppsOwnSheets() {
        main { store.pasteStudents("أحمد خالد العتيبي\nسعد محمد القحطاني\nفهد ناصر الدوسري", "أول متوسط 1") }
        for ((lang, n) in listOf("ar" to 20, "en" to 35)) {
            val quiz = quizFor(lang, n)
            val student = store.studentsInClass(store.activeClasses.first().id)[1]
            val pdf = AnswerSheetPDF.make(quiz, listOf(SheetPerson(student.name, student.gradalId, "أول متوسط 1")), store.settings, store.layout!!, false, null)
            val page = render(pdf)
            save("sheet-$lang-blank", page.copy(Bitmap.Config.ARGB_8888, false))
            val answers = quiz.key.mapIndexed { i, k -> when { i == 2 -> ""; i == 4 -> "AC"; i % 5 == 1 -> Grading.letters[(Grading.letters.indexOf(k) + 1) % 4]; else -> k } }
            val photo = shade(page, quiz, answers)
            save("sheet-$lang-photo", photo)
            val read = SheetReader.read(GrayJpeg.gray(photo), store.layout!!, quiz.questionCount, quiz.sheet!!.questionBubbles)
            assertNotNull("the $lang sheet is found", read)
            assertEquals(quiz.code, read!!.quizCode)
            assertEquals(student.gradalId, read.studentId)
            assertEquals(answers, read.answers)
        }
        // the key sheet reads back as the key itself
        val quiz = store.activeQuizzes.first { it.language == "ar" }
        val key = render(AnswerSheetPDF.make(quiz, emptyList(), store.settings, store.layout!!, true, null))
        save("sheet-ar-key", key)
        assertEquals(quiz.key, SheetReader.read(GrayJpeg.gray(key), store.layout!!, quiz.questionCount, quiz.sheet!!.questionBubbles)!!.answers)
    }

    /** A test with its questions, long and short ones mixed. */
    private fun written(language: String, mcq: Int, tf: Int): Pair<Quiz, Paper> {
        val bank = if (language == "ar") listOf(
            "ما وحدة بناء جسم الكائن الحي؟" to listOf("الخلية", "النسيج", "العضو", "الجهاز"),
            "أي مما يلي يصف عملية البناء الضوئي في النبات وصفًا صحيحًا كما وردت في الدرس الثاني من هذه الوحدة، مع ذكر المواد الداخلة والناتجة؟" to
                listOf("تصنع النبتة غذاءها من الماء وثاني أكسيد الكربون", "تتنفس النبتة ليلًا فقط", "تمتص الجذور الضوء من التربة", "تتحول البذرة إلى زهرة مباشرة"),
            "ما ناتج ١/٢ + ١/٣؟" to listOf("٥/٦", "٢/٥", "١/٦", "٢/٦"),
            "ما الغاز الناتج عن البناء الضوئي (O2 أم CO2)؟" to listOf("الأكسجين", "ثاني أكسيد الكربون", "النيتروجين", "الهيدروجين"),
            "ما شحنة أيون الأمونيوم NH₄⁺ إذا كانت النقطة (−1, 5) على y = 2x + 7؟" to listOf("(−1, 5)", "SO₄²⁻", "−2", "5 × 2"),
            "يتفاعل النيتروجين مع الهيدروجين لإنتاج الأمونيا وفق المعادلة الموزونة N₂(g) + 3H₂(g) ⇌ 2NH₃(g) + 92 kJ عند الاتزان، فما أثر الضغط؟" to
                listOf("يزيد NH₃", "A → B", "12 − 5 × 2", "3/4 + 1/2"))
        else listOf("What is the basic unit of life?" to listOf("The cell", "The tissue", "The organ", "The system"),
            "Which of the following sentences best describes photosynthesis as it was explained in the second lesson of this unit?" to
                listOf("Plants make food from water, carbon dioxide and light", "Plants breathe only at night", "Roots take light from the soil", "A seed turns into a flower at once"),
            "She ____ to school every day." to listOf("goes", "go", "going", "gone"))
        val questions = (0 until mcq).map { i -> bank[i % bank.size].let { Question(kind = Kind.MCQ, text = it.first, options = it.second, answer = (i * 7 + 3) % 4) } } +
            (0 until tf).map { i -> Question(kind = Kind.TF, text = if (language == "ar") "النواة تتحكم في أنشطة الخلية." else "The nucleus controls the cell.", options = emptyList(), answer = i % 2) }
        val name = if (language == "ar") "اختبار الوحدة الثالثة" else "Unit 3 test"
        val names = if (language == "ar") listOf("السؤال الأول: ظلّل دائرة الإجابة الصحيحة", "السؤال الثاني: صح أو خطأ") else listOf("Choose the correct answer", "True or false")
        val paper = Paper(createdAt = stamp(), request = PaperRequest(name, "العلوم", "الأول المتوسط", language, emptyList(), "", 1, 1, mcq, tf, ""), questions = questions, providers = emptyList())
        return Quiz(code = 0, name = name, date = "2026-12-28", classIds = emptyList(), language = language, questionCount = mcq + tf, key = questions.map { it.letter }, points = List(mcq + tf) { 1.0 },
            sections = listOf(QuizSection(names[0], 1, mcq), QuizSection(names[1], mcq + 1, mcq + tf)), header = QuizHeader("العلوم", name, "الأول المتوسط")) to paper
    }

    /** The self-grading question paper: every page, blank and answered, photographed and read back at its own places. */
    @Test fun test1b_ReaderReadsTheQuestionPaper() {
        val layout = store.paperLayout!!
        for (lang in listOf("ar", "en")) for ((mcq, tf) in listOf(4 to 1, 14 to 6, 30 to 10, 45 to 15)) {
            val label = "$lang $mcq+$tf"
            val (quiz, paper) = written(lang, mcq, tf)
            val code = 1000 + mcq * 97 + lang.length
            val made = GradedPaperPDF.make(quiz, paper, store.settings, layout, code, null)
            assertNotNull("$label is laid out", made)
            assertEquals("$label: a second drawing is the same", made!!.sheet, GradedPaperPDF.make(quiz, paper, store.settings, layout, code, null)!!.sheet)
            assertEquals(label, PaperSheet.from(made.sheet.json()), made.sheet)
            if (mcq == 14) assertTrue("$label: twenty questions on two pages", made.sheet.pages <= 2)
            for (n in 0 until made.sheet.pages) {
                val rows = made.sheet.indices(n).map { made.sheet.questions[it].bubbles }
                made.sheet.indices(n).forEachIndexed { i, q -> assertEquals("$label question ${q + 1}", if (paper.questions[q].kind == Kind.MCQ) 4 else 2, rows[i].size) }
                val answers = rows.mapIndexed { i, row -> when { i % 7 == 3 -> ""; i % 11 == 5 -> "AB"; else -> Grading.letters[(i * 5 + n) % row.size] } }
                for (marks in listOf(rows.map { "" }, answers)) {
                    val page = render(made.pdf, n)
                    val photo = shade(page, rows, marks)
                    if (marks === answers && (mcq == 14 || n == 0)) { save("paper-$lang-${mcq + tf}-${n + 1}", page); if (mcq == 14 && n == 0) save("paper-$lang-photo", photo) }
                    val gray = GrayJpeg.gray(photo)
                    val at = SheetReader.locate(gray, layout)
                    assertNotNull("$label page ${n + 1} is found", at)
                    assertEquals("$label page ${n + 1}", code to n, at!!.code to at.version)
                    assertEquals("$label page ${n + 1}", marks, SheetReader.readBubbles(gray, layout, at, rows.size, rows).answers)
                }
            }
        }
    }

    @Test fun test2_Screens() {
        waitFor("الاختبارات"); shot("01-quizzes-empty")
        tap("الطلاب"); shot("02-students-empty")
        tapIcon("إضافة")
        field("اسم الفصل، إن لم يكن في الملف", "أول متوسط 2")
        tap("الصق الأسماء")
        field("الأسماء", "سلمان سعد الشمري\nمحمد فهد العنزي\nيوسف خالد الحربي\nعمر سلطان المطيري")
        shot("03-paste-names")
        tap("أضف")
        waitFor("4 طلاب"); tapIcon("رجوع")
        tap("أول متوسط 2"); waitFor("سلمان سعد الشمري"); shot("04-students-class"); main { app.back() }

        tap("الاختبارات"); tapIcon("اختبار جديد"); waitFor("من كتاب"); shot("04b-new-ways"); tap("بمفتاح جاهز")
        field("اسم الاختبار", "اختبار الرياضيات")
        tap("أول متوسط 2")
        for (i in 0 until 5) {
            val m = hasTestTag("key-$i-${Grading.letters[i % 4]}")
            runCatching { rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(m) }
            rule.waitUntil(5_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(m).performClick()
        }
        shot("05-manual-key")
        tap("احفظ")
        waitFor("صحّح الأوراق"); shot("06-quiz-detail")

        // three papers scanned (through the reader, as the camera would)
        val quiz = store.activeQuizzes.first { it.name == "اختبار الرياضيات" }
        main { store.saveQuiz(quiz.copy(key = quiz.key.mapIndexed { i, k -> k.ifEmpty { Grading.letters[(i + 1) % 4] } })) }
        val q = store.quiz(quiz.id)!!
        val people = store.studentsInClass(q.classIds.first())
        val pdf = AnswerSheetPDF.make(q, people.map { SheetPerson(it.name, it.gradalId, "أول متوسط 2") }, store.settings, store.layout!!, false, null)
        people.take(3).forEachIndexed { s, p ->
            val answers = q.key.mapIndexed { i, k -> if ((i + s) % (s + 3) == 0) Grading.letters[(Grading.letters.indexOf(k) + 1) % 4] else k }
            val photo = shade(render(pdf, s), q, answers)
            val read = SheetReader.read(GrayJpeg.gray(photo), store.layout!!, q.questionCount, q.sheet!!.questionBubbles)!!
            assertEquals(p.gradalId, read.studentId)
            val review = ReviewImage.warp(GrayJpeg.gray(photo), read.homography, 210.0, 297.0)
            main { assertNotNull(store.addScan(read, GrayJpeg.encode(review))) }
        }
        rule.waitForIdle(); rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("سلمان", substring = true)); shot("07-results")
        tap("المهارات"); tap("تحليل الأسئلة"); shot("08-analysis"); main { app.back() }
        tap("التقارير"); waitFor("السجل الكامل"); shot("08b-reports"); tap("الأسئلة"); shot("08c-reports-questions")
        for (kind in ReportKind.entries) {
            save("report-${kind.name.lowercase()}", render(store.reportFile(q, kind, true).readBytes()))
            assertTrue(store.reportFile(q, kind, false).length() > 1000)
        }
        val report = store.gradeReport(q); val first = report.classes.first().students.first { it.points != null }
        val mark = store.scansByStudent(q).getValue(people.first { it.gradalId == first.gradalId }.id).let { store.grade(it, q).first }
        assertEquals("the total is the paper's mark", mark, report.values(ReportKind.TOTAL, first)!!.last(), 0.001)
        assertEquals("the questions add up", mark, report.values(ReportKind.QUESTIONS, first)!!.dropLast(1).sum(), 0.001)
        tap("الطلاب")
        tap("سلمان", substring = true); waitFor("الإجابات"); shot("09-graded-paper"); main { app.back() }

        assertTrue(store.recordFile(q).length() > 1000)
        assertTrue(store.gradedPapersFile(q).length() > 10_000)
        assertTrue(store.sheetFile(store.printItems(q).first { it.kind == "students" }, q).length() > 5_000)
        main { app.stack.clear() }
    }

    @Test fun test3_FromABook() {
        val pdf = File(ctx.cacheDir, "Science.pdf")
        PdfDocument().apply {
            val paint = Paint().apply { textSize = 12f }
            for (p in 1..3) {
                val page = startPage(PdfDocument.PageInfo.Builder(595, 842, p).create())
                repeat(40) { line -> page.canvas.drawText("Page $p line $line: plants make their food by photosynthesis using light, water and air.", 30f, 40f + line * 18, paint) }
                finishPage(page)
            }
            pdf.outputStream().use { writeTo(it) }; close()
        }
        onMain { store.addBook(Uri.fromFile(pdf), "Science.pdf") }
        tapIcon("اختبار جديد"); tap("من كتاب")
        tap("Science"); shot("10-new-from-book")
        field("اسم الاختبار", "اختبار الفصل الأول"); field("المادة", "العلوم")
        tap("التالي"); waitFor("أقسام الورقة"); shot("10b-new-parts")
        tap("التالي"); waitFor("كيف يجيب الطلاب؟"); tap("الطريقتان"); shot("10c-new-way")
        tap("اكتب الأسئلة")
        waitFor("راجع الأسئلة", 30_000); shot("11-review-draft")
        tap("اعتمد الاختبار")
        waitFor("صحّح الأوراق"); tap("الأوراق"); waitFor("ورقة الأسئلة للتصحيح"); shot("12-quiz-with-paper")
        val quiz = store.activeQuizzes.first { it.name == "اختبار الفصل الأول" }
        assertEquals(20, quiz.questionCount)
        assertEquals("both ways: the question paper first", listOf("graded", "paper"), store.printItems(quiz).take(2).map { it.kind })
        assertTrue(quiz.paperReady && quiz.paperSheet!!.code != quiz.code)
        tap("ورقة الأسئلة للتصحيح"); rule.waitUntil(30_000) { rule.onAllNodes(hasContentDescription("ورقة الأسئلة للتصحيح")).fetchSemanticsNodes().isNotEmpty() }
        shot("12b-print-graded"); main { app.back() }
        tap("ورقة الأسئلة"); Thread.sleep(2500); shot("12c-print-paper"); main { app.back() }
        assertEquals("twelve questions a call", 2, fake.calls)
        val paper = store.paper(quiz.paperId)!!
        assertTrue(paper.questions.all { it.skill.isNotEmpty() })
        paper.questions.filter { it.kind == Kind.MCQ }.forEach { q ->
            assertEquals("", q.reasons[q.answer])
            q.options.forEachIndexed { k, o -> if (o.startsWith("الرمل")) assertEquals("يظن أن التربة هي الغذاء", q.reasons[k]) }
        }
        // nothing of the skills or the mistakes is printed
        for (mark in listOf(false, true)) store.paperHtml(quiz, mark).let { html -> assertTrue("أجزاء النبتة" !in html && "يظن أن" !in html) }

        // three papers: one student picks the same mistake every time, one leaves blanks, one is all right
        main { if (store.activeClasses.isEmpty()) store.pasteStudents("سلمان سعد الشمري\nمحمد فهد العنزي\nيوسف خالد الحربي\nعمر سلطان المطيري", "أول متوسط 3") }
        main { store.saveQuiz(quiz.copy(classIds = listOf(store.activeClasses.last().id))) }
        val people = store.studentsInClass(store.activeClasses.last().id)
        main { people.take(3).forEachIndexed { s, p ->
            val answers = paper.questions.mapIndexed { i, q -> when {
                s == 0 && q.kind == Kind.MCQ && i % 3 != 2 -> Grading.letters[q.options.indexOfFirst { it.startsWith("الرمل") }]
                s == 1 && i % 4 == 0 -> ""
                else -> q.letter
            } }
            store.addScan(SheetRead(emptyList(), Homography(DoubleArray(9)), quiz.code, 0, p.gradalId, answers, emptyList()), null)
        } }
        rule.waitForIdle()
        tap("المهارات"); shot("15b-quiz-skills")
        tap("صنع الغذاء"); waitFor("سُلّم"); waitFor("3 من ${people.size}"); shot("16-skills")
        tap("حسب الطالب"); shot("17-skills-by-student")
        main { app.back() }
        tap("الحصة القادمة"); waitFor("حسب المهارة"); shot("18-next-lesson")
        tap("يظن أن التربة هي الغذاء", substring = true)
        tap("اكتب نشاط المجموعة"); waitFor("نشاط 10 دقائق"); shot("19-lesson")
        assertTrue(people.none { it.name in fake.lastLesson || it.gradalId in fake.lastLesson } && "يظن أن التربة هي الغذاء" in fake.lastLesson)
        val lesson = store.lessons.single()
        store.lessonHtml(lesson, store.quiz(quiz.id)!!, false).let { html -> assertTrue("الضوء والماء" !in html && "يظن أن" !in html && "class=\"opt right\"" !in html) }
        assertTrue("الضوء والماء" in store.lessonHtml(lesson, store.quiz(quiz.id)!!, true))
        assertEquals("a lesson survives saving", lesson, Store(ctx).lessons.single())
        main { app.stack.clear() }

        // a class of its own over five tests: one repeats a mistake, one falls, one misses tests, one has a single paper
        main { store.pasteStudents("ريان طلال العمري\nسعود منصور الرشيدي\nحمد إبراهيم المالكي\nخالد وليد الجهني\nبدر صالح السبيعي", "أول متوسط 5") }
        val group = store.activeClasses.first { it.name == "أول متوسط 5" }
        val wrong = listOf(
            listOf(emptySet(), emptySet(), setOf(0, 1, 2, 3), setOf(0, 1, 2, 3), setOf(0, 1, 2, 3)), listOf(emptySet(), setOf(4), setOf(4, 5), setOf(0, 4, 5), setOf(0, 4, 5, 6)),
            listOf(emptySet(), emptySet(), null, null, emptySet()), List(5) { emptySet<Int>() }, listOf(null, null, null, null, emptySet<Int>()))
        var last = ""
        main { for (t in 0 until 5) {
            val made = store.saveManualQuiz(null, "اختبار قصير ${t + 1}", "الرياضيات", "ar", listOf(group.id), List(10) { "A" }, listOf(QuizSection("جمع الكسور", 1, 4), QuizSection("مقارنة الكسور", 5, 10)))
            last = made.id
            store.studentsInClass(group.id).forEachIndexed { s, p -> wrong[s][t]?.let { w ->
                store.addScan(SheetRead(emptyList(), Homography(DoubleArray(9)), made.code, 0, p.gradalId, (0 until 10).map { if (it in w) "B" else "A" }, emptyList()), null)
            } }
        } }
        main { app.open("skills/$last") }
        waitFor("متابعة فردية"); shot("20-skills-individual")
        assertTrue("one student's mistakes are not the class's", rule.onAllNodes(hasText("ضعف عام: أعد شرحها للفصل كله")).fetchSemanticsNodes().isEmpty())
        tap("أولوية المتابعة"); waitFor("ابدأ بهم"); waitFor("ضعيف في «جمع الكسور» في 3 اختبارات متتالية"); shot("21-priority")
        assertEquals(listOf("ريان طلال العمري", "سعود منصور الرشيدي", "حمد إبراهيم المالكي"), store.priorities(group.id).ranked.map { it.name })
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("بيانات غير كافية")); shot("22-priority-end")
        main { app.stack.clear() }
        main { app.open("quiz/${quiz.id}") }
        save("13-answer-key", render(AnswerSheetPDF.make(quiz, emptyList(), store.settings, store.layout!!, true, null)))
        main { app.stack.clear() }
    }

    /** A student's question paper through the camera's own steps: his pages in any order, a stranger's page, then the mark. */
    @Test fun test3b_GradingAQuestionPaper() {
        main { store.pasteStudents("ماجد سالم الزهراني\nنواف عادل الغامدي", "أول متوسط 6") }
        val group = store.activeClasses.first { it.name == "أول متوسط 6" }
        val (base, paper) = written("ar", 14, 6)
        var made: Quiz? = null
        main { store.saveDraft(paper); made = store.saveQuiz(base.copy(code = 7001, classIds = listOf(group.id), paperId = paper.id)) }
        val quiz = made!!
        val sheet = quiz.paperSheet!!
        assertTrue(quiz.paperReady)
        val pdf = store.sheetFile(store.printItems(quiz).first { it.kind == "graded" }, quiz).readBytes()
        val answers = quiz.key.mapIndexed { i, k -> when (i) { 2 -> ""; 5 -> "AB"; 8 -> Grading.letters[(Grading.letters.indexOf(k) + 1) % 4]; else -> k } }
        val photos = (0 until sheet.pages).map { n -> shade(render(pdf, n), sheet.indices(n).map { sheet.questions[it].bubbles }, sheet.indices(n).map { answers[it] }) }

        main { app.open("quiz/${quiz.id}") }
        tap("صحّح الأوراق"); waitFor("أي ورقة تصحح؟"); shot("23-grade-ways")
        tap("ورقة الأسئلة"); waitFor("من صاحب الورقة؟"); waitFor("ماجد سالم الزهراني"); shot("24-pick-student")

        val students = store.paperStudents(quiz)
        val scan = PaperScan(store, quiz, students[0])
        val events = ArrayList<PageEvent>()
        val analyzer = PaperAnalyzer(store.paperLayout!!, { it(null) }) { events += it }
        main { scan.analyzer = analyzer }
        fun frame(photo: Bitmap) { analyzer.frame(GrayJpeg.gray(photo)); val seen = events.toList(); events.clear(); main { seen.forEach { scan.handle(it) } } }
        var shown = photos.last()
        scenario.onActivity { a -> a.setContent { GradalTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            PaperScannerContent(app, scan) { m, _ -> Image(shown.asImageBitmap(), null, m, contentScale = ContentScale.Fit) }
        } } } }
        // an answer sheet is not taken for a question paper, and neither is another test's question paper
        val other = quizFor("ar", 20)
        frame(render(AnswerSheetPDF.make(other, emptyList(), store.settings, store.layout!!, false, null)))
        assertEquals(null, scan.seen)
        frame(render(GradedPaperPDF.make(quiz, paper, store.settings, store.paperLayout!!, 9999, null)!!.pdf))
        assertEquals("هذه ورقة اختبار آخر", scan.status)
        // the last page first; two frames that agree take it, a third holds
        frame(shown); assertTrue(scan.pages.isEmpty()); frame(shown); frame(shown)
        if (sheet.pages > 1) { assertEquals(setOf(sheet.pages - 1), scan.pages.keys); assertEquals(null, scan.saved) }
        shot("25-paper-page")
        for (n in 0 until sheet.pages - 1) { shown = photos[n]; frame(shown); frame(shown) }
        val saved = scan.saved
        assertNotNull("every page read: saved by itself", saved)
        assertEquals(answers, saved!!.answers)
        assertEquals(sheet.code, saved.paperCode)
        assertEquals(17.0, store.grade(saved, quiz).first, 0.001)
        assertEquals(listOf(3 to PaperScan.Fault.BLANK, 6 to PaperScan.Fault.DOUBLE, 9 to PaperScan.Fault.WRONG), scan.wrongAll.map { it.number to it.kind })
        waitFor("الطالب التالي"); shot("26-paper-mark")
        assertEquals("a paper survives saving", saved, Store(ctx).scans.first { it.id == saved.id })
        save("27-paper-correction", store.gradedImage(saved, quiz))
        assertTrue(store.gradedPapersFile(quiz).length() > 10_000)

        // the same paper still in view is not the next student's; once it is taken away, the next one is read
        frame(shown)        // the camera never stops: it still sees the paper when the teacher moves on
        main { scan.begin(students[1]) }
        frame(shown); frame(shown); assertTrue("the last paper is not read again", scan.pages.isEmpty())
        Thread.sleep(800); frame(Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) })
        frame(shown); frame(shown); assertEquals(1, scan.pages.size)
        main { app.stack.clear() }
    }

    @Test fun test4_Settings() {
        tap("الإعدادات"); waitFor("عن التطبيق"); waitFor("الدعم الفني"); shot("14-settings")
        assertTrue(Support.url, Support.url.startsWith("https://ibnkabed-support.pages.dev/?app=gradal&v=${BuildConfig.VERSION_NAME}&os=android&lang=ar"))
        tap("الذكاء الاصطناعي"); waitFor("Google Gemini"); shot("14b-settings-ai"); main { app.back() }
        tap("رأس الورقة"); shot("14c-settings-header"); main { app.back() }
        tap("النسخ الاحتياطي"); shot("14d-settings-backup"); main { app.back() }
        tap("عن التطبيق"); waitFor("Gradal على GitHub"); shot("15-settings-about"); main { app.back() }
    }

    /**
     * A school book as its publisher offers it: 300 MB, far more than the app's memory. It is kept whole, only the
     * chosen pages are read, only those without text go to Gemini and never twice, and a backup carries it all.
     */
    @Test fun test5_LargeBook() {
        val file = File(ctx.cacheDir, "Large.pdf").also { LargePdf.write(it, pages = 200, imageBytes = 1_500_000) }
        val size = file.length()
        val times = StringBuilder("heap ${Runtime.getRuntime().maxMemory() / 1_000_000} MB, book ${size / 1_000_000} MB\n")
        fun <T> timed(what: String, f: () -> T): T { val t = System.currentTimeMillis(); return f().also { times.append("$what: ${(System.currentTimeMillis() - t) / 1000.0} s\n") } }
        assertTrue("larger than the memory", size > 290_000_000 && size > Runtime.getRuntime().maxMemory())
        var percent = 0
        val book = timed("add") { onMain { store.addBook(Uri.fromFile(file), "Large.pdf") { percent = it } } }
        file.delete()
        assertEquals(200, book.pages); assertEquals(size, store.bookFile(book.id).length())

        // pages divisible by 3 have text, the others are drawn
        tapIcon("اختبار جديد"); tap("من كتاب"); tap("Large")
        fun page(label: String, value: String) {
            val m = hasSetTextAction() and hasText(label)
            if (rule.onAllNodes(m).fetchSemanticsNodes().isEmpty()) rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(m)
            rule.onNode(m).performTextReplacement(value)
        }
        page("من", "120"); page("إلى", "131"); shot("30-large-book")
        field("اسم الاختبار", "اختبار الكتاب الكبير"); field("المادة", "العلوم")
        tap("التالي"); waitFor("أقسام الورقة"); tap("التالي"); waitFor("كيف يجيب الطلاب؟")
        val gate = CompletableDeferred<Unit>().also { fake.gate = it }
        tap("اكتب الأسئلة")
        rule.waitUntil(60_000) { runCatching { rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("يقرأ Gemini الصفحات المصوّرة: 121–122، 124–125", substring = true)) }.isSuccess }
        shot("31-reading-pages")
        gate.complete(Unit)
        waitFor("راجع الأسئلة", 60_000)
        assertEquals("only the chosen pages without text", 8, fake.pagesRead)
        assertTrue("a small request: ${fake.biggestCall}", fake.biggestCall < 8_000_000)
        val request = store.papers.last().request
        assertEquals(120 to 131, request.pageFrom to request.pageTo); assertEquals(null, store.papers.last().note)
        main { app.stack.clear() }

        fun write(from: Int, to: Int) = onMain { ExamMaker.write(request.copy(pageFrom = from, pageTo = to), store, fake) {} }
        timed("second test") { write(125, 134) }
        assertEquals("a page is never read twice", 8 + 2, fake.pagesRead)
        // Gemini not linked: a test from the rest with a note, or none when most of the pages are missing
        fake.noGemini = true
        val part = write(3, 4)
        assertTrue(part.note!!, "مقروء: 4." in part.note!!)
        assertTrue(runCatching { write(1, 5) }.exceptionOrNull() is AIError)
        main { store.saveDraft(Paper("noted", stamp(), request, part.questions, part.providers, note = part.note)); app.open("draft/noted") }
        waitFor("لم تدخل في هذه الأسئلة"); shot("32-missing-pages"); main { app.stack.clear() }

        val backup = timed("backup") { onMain { store.exportBackup() } }
        onMain { store.deleteBook(book.id) }
        assertTrue(!store.bookFile(book.id).exists() && store.pageText(book.id, 121) == null)
        timed("restore") { onMain { store.restoreBackup(Uri.fromFile(backup)) } }
        assertEquals(size, store.bookFile(book.id).length()); assertNotNull(store.pageText(book.id, 121)); assertNotNull(store.paper("noted"))

        // a broken backup changes nothing
        val broken = File(ctx.cacheDir, "broken.zip").apply { outputStream().use { o -> backup.inputStream().use { i -> o.write(ByteArray(5_000_000).also { i.read(it) }) } } }
        assertTrue(runCatching { onMain { store.restoreBackup(Uri.fromFile(broken)) } }.isFailure)
        assertEquals(size, store.bookFile(book.id).length()); assertNotNull(store.paper("noted")); assertEquals(null, store.notice)
        backup.delete(); broken.delete()

        // deleting asks first
        tapIcon("اختبار جديد"); tap("من كتاب"); tap("Large"); tap("احذف الكتاب"); waitFor("تبقى اختباراتك"); shot("33-delete-book")
        assertTrue(store.bookFile(book.id).exists())
        tap("احذفه")
        assertTrue(store.books.none { it.id == book.id } && !store.bookFile(book.id).exists())
        main { app.stack.clear() }
        assertTrue(percent in 0..100)
        File(shotDir(), "large-book.txt").writeText(times.toString())
    }
}

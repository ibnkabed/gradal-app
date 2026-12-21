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
import androidx.compose.ui.test.hasClickAction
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
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
 * record sheet, a test written from a book by a stand-in for the teacher's AI provider, and the settings. Each step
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
        override suspend fun gemini(file: ByteArray, mime: String, prompt: String, missing: String) = ""
    }

    @Before fun open() {
        fake = FakeAi()
        (ctx.applicationContext as GradalApp).state = AppState(Store(ctx), fake)
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun close() = scenario.close()

    private fun shotDir() = File(ctx.getExternalFilesDir(null), "uitest").apply { mkdirs() }

    private fun shot(name: String) {
        rule.waitForIdle(); Thread.sleep(600)
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(shotDir(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun save(name: String, bmp: Bitmap) = File(shotDir(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun waitFor(text: String, timeout: Long = 15_000) = rule.waitUntil(timeout) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String, substring: Boolean = false) {
        val m = hasText(text, substring = substring) and hasClickAction()
        val seen = runCatching { rule.waitUntil(3_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
        if (!seen) runCatching { rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(m) }
        rule.waitUntil(15_000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onAllNodes(m).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    private fun field(label: String, value: String) = rule.onAllNodes(hasSetTextAction() and hasText(label, substring = true)).onFirst().performTextInput(value)
    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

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
        val c = Canvas(sheet); val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 40) }
        val k = 8f
        quiz.sheet!!.questionBubbles.forEachIndexed { i, row ->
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

    @Test fun test2_Screens() {
        waitFor("الاختبارات"); shot("01-quizzes-empty")
        tap("الطلاب"); shot("02-students-empty")
        field("اسم الفصل (إن لم يكن في الملف)", "أول متوسط 2")
        tap("الصق الأسماء")
        field("الأسماء", "سلمان سعد الشمري\nمحمد فهد العنزي\nيوسف خالد الحربي\nعمر سلطان المطيري")
        shot("03-paste-names")
        tap("أضف")
        waitFor("أول متوسط 2"); tap("أول متوسط 2", substring = true); shot("04-students-class")

        tap("الاختبارات"); tap("اختبار بمفتاح جاهز")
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
        waitFor("امسح الأوراق"); shot("06-quiz-detail")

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
        rule.waitForIdle(); rule.onNode(hasScrollAction()).performScrollToNode(hasText("سلمان", substring = true)); shot("07-results")
        tap("تحليل الأسئلة"); shot("08-analysis"); main { app.back() }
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
        main { store.addBook(Uri.fromFile(pdf), "Science.pdf") }
        tap("اختبار جديد من كتاب")
        field("اسم الاختبار", "اختبار الفصل الأول"); field("المادة", "العلوم")
        tap("الكتاب: اختر"); tap("Science")
        shot("10-new-from-book")
        tap("اكتب الأسئلة")
        waitFor("راجع الأسئلة", 30_000); shot("11-review-draft")
        tap("اعتمد الاختبار")
        waitFor("ورقة الأسئلة"); shot("12-quiz-with-paper")
        val quiz = store.activeQuizzes.first { it.name == "اختبار الفصل الأول" }
        assertEquals(20, quiz.questionCount)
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
        tap("المهارات التي تحتاج إلى تعزيز"); waitFor("سُلّم"); waitFor("3 من ${people.size}"); shot("16-skills")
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

    @Test fun test4_Settings() {
        tap("الإعدادات"); waitFor("Google Gemini"); shot("14-settings")
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Gradal على GitHub")); shot("15-settings-about")
    }
}

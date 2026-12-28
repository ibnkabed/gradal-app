package com.ibnkabed.gradal

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the camera saw of a question paper in one frame. */
sealed interface PageEvent {
    /** LOOKING: a first read, not agreed yet; AGREED: two reads agree (shown at once, while the still is taken); HELD: the same page is still in view. */
    enum class State { LOOKING, AGREED, HELD }
    data object Nothing : PageEvent
    /** The paper of the last student, or a page seen while none is wanted. */
    class Last(val corners: List<Pt>, val w: Int, val h: Int) : PageEvent
    class OtherQuiz(val corners: List<Pt>, val w: Int, val h: Int) : PageEvent
    class Page(val read: SheetRead, val state: State, val corners: List<Pt>, val w: Int, val h: Int) : PageEvent
    /** The agreed page with its review copy. */
    class Done(val read: SheetRead, val image: GrayImage) : PageEvent
}

/**
 * Reads question papers (ios/Gradal/Scanner/CameraController.swift, paper mode): the barcode says the printed layout and,
 * as its version, the page. Nothing is read without a target, which setTarget gives for one student at a time.
 */
class PaperAnalyzer(private val layouts: SheetLayouts, private val still: ((GrayImage?) -> Unit) -> Unit, private val onEvent: (PageEvent) -> Unit) : ImageAnalysis.Analyzer {
    /** Each printed layout's code and, by page, where its questions' bubbles are. */
    private var target: Map<Int, List<List<List<List<Double>>>>>? = null
    private var previousKey: String? = null
    private var lockedId: String? = null
    private var lastSeen = 0L
    private var pending: Any? = null
    /** After a student's paper, the camera waits until it is taken away, so it is never read as the next student's. */
    private var waitGone = false

    @Synchronized fun setTarget(value: Map<Int, List<List<List<List<Double>>>>>?, afterPaper: Boolean = false) {
        target = value
        waitGone = afterPaper && SystemClock.elapsedRealtime() - lastSeen < 700
        previousKey = null; pending = null; lockedId = null
    }

    override fun analyze(image: ImageProxy) { try { frame(SheetAnalyzer.luma(image)) } finally { image.close() } }

    @Synchronized fun frame(gray: GrayImage) {
        val now = SystemClock.elapsedRealtime()
        val located = SheetReader.locate(gray, layouts)
        if (located == null) {
            previousKey = null
            if (now - lastSeen > 700) lockedId = null
            if (now - lastSeen > 300) waitGone = false      // a quick swap to the next student's paper
            onEvent(PageEvent.Nothing); return
        }
        lastSeen = now
        if (pending != null) return          // the still of the agreed page is on its way
        val target = target
        if (target == null || waitGone) { onEvent(PageEvent.Last(located.corners, gray.width, gray.height)); return }
        val rows = target[located.code]?.getOrNull(located.version)
        if (rows == null) { previousKey = null; onEvent(PageEvent.OtherQuiz(located.corners, gray.width, gray.height)); return }
        val read = SheetReader.readBubbles(gray, layouts, located, rows.size, rows)
        val id = "${located.code}/${located.version}"
        fun tell(state: PageEvent.State) = onEvent(PageEvent.Page(read, state, located.corners, gray.width, gray.height))
        if (id == lockedId) { tell(PageEvent.State.HELD); return }
        lockedId = null
        val key = id + "|" + read.answers.joinToString(",")
        if (key != previousKey) { previousKey = key; tell(PageEvent.State.LOOKING); return }
        previousKey = null; lockedId = id
        tell(PageEvent.State.AGREED)
        val token = Any(); pending = token
        still { photo -> finish(token, photo, gray, read) }
    }

    @Synchronized private fun finish(token: Any, photo: GrayImage?, frame: GrayImage, read: SheetRead) {
        if (pending !== token) return
        val image = SheetAnalyzer.review(photo, frame, read, layouts)
        pending = null
        onEvent(PageEvent.Done(read, image))
    }
}

/** Grades one student's question paper: the student is picked first, the pages may come in any order (ios PaperScannerModel). */
class PaperScan(private val store: Store, val quiz: Quiz, first: Student) {
    enum class Fault { WRONG, BLANK, DOUBLE }
    data class Wrong(val number: Int, val kind: Fault)
    class Page(val answers: List<String>, val wrong: List<Wrong>, val image: GrayImage?)      // no image while its still is on the way
    class Seen(val corners: List<Pt>, val w: Int, val h: Int, val marks: List<Pair<Int, Pt>> = emptyList())

    var student by mutableStateOf(first); private set
    var paper by mutableStateOf(quiz.paperSheet!!); private set      // the layout of the pages in hand
    var pages by mutableStateOf(mapOf<Int, Page>()); private set
    var saved by mutableStateOf<Scan?>(null); private set
    var seen by mutableStateOf<Seen?>(null); private set
    var status by mutableStateOf(""); private set
    var analyzer: PaperAnalyzer? = null
        set(v) { field = v; v?.setTarget(target) }
    var onAgreed = {}; var onSaved = {}
    private val target = quiz.paperSheets.associate { s -> s.code to (0 until s.pages).map { n -> s.indices(n).map { s.questions[it].bubbles } } }

    init { status = waiting() }

    private fun waiting(): String {
        val left = (0 until paper.pages).filter { it !in pages }
        return when { left.size < paper.pages -> left.firstOrNull()?.let { "وجّه الكاميرا إلى الصفحة ${it + 1}" } ?: ""
            paper.pages == 1 -> "وجّه الكاميرا إلى الورقة"; else -> "وجّه الكاميرا إلى أي صفحة" }
    }

    /** The next student, or the same one again. */
    fun begin(next: Student) {
        student = next; pages = emptyMap(); saved = null; seen = null; status = "ضع ورقة ${next.name}"
        analyzer?.setTarget(target, afterPaper = true)
    }

    /** The page's wrong questions; a question with no key is not counted. */
    private fun wrong(read: SheetRead) = paper.indices(read.version).zip(read.answers).mapNotNull { (i, a) ->
        val key = quiz.key.getOrElse(i) { "" }
        if (key.isEmpty() || Grading.isCorrect(a, key)) null else Wrong(i + 1, if (a.isEmpty()) Fault.BLANK else if (a.length > 1) Fault.DOUBLE else Fault.WRONG)
    }

    /** Each wrong question's number on the paper's left strip, level with its bubbles. */
    private fun marks(list: List<Wrong>, read: SheetRead) = list.mapNotNull { w ->
        paper.questions[w.number - 1].bubbles.firstOrNull()?.let { w.number to read.homography.apply(15.7, it[1]) }
    }

    fun handle(e: PageEvent) {
        when (e) {
            PageEvent.Nothing -> { seen = null; if (saved == null) status = waiting() }
            is PageEvent.Last -> { seen = Seen(e.corners, e.w, e.h); if (saved == null) status = "ارفع الورقة السابقة، ثم ضع ورقة ${student.name}" }
            is PageEvent.OtherQuiz -> { seen = Seen(e.corners, e.w, e.h); status = "هذه ورقة اختبار آخر" }
            is PageEvent.Page -> {
                if (saved != null) return
                var list = emptyList<Wrong>()
                when (e.state) {
                    PageEvent.State.LOOKING -> status = "ثبّت الجوال…"
                    PageEvent.State.AGREED -> {
                        // a page printed in another layout of the same questions starts the paper again: its pages divide them differently
                        if (e.read.quizCode != paper.code) quiz.paperSheets.firstOrNull { it.code == e.read.quizCode }?.let { paper = it; pages = emptyMap() }
                        list = wrong(e.read)
                        pages = pages + (e.read.version to Page(e.read.answers, list, null))
                        status = "لحظة…"; onAgreed()
                    }
                    PageEvent.State.HELD -> if (e.read.quizCode == paper.code) pages[e.read.version]?.let { list = it.wrong; if (it.image != null) status = waiting() }
                }
                seen = Seen(e.corners, e.w, e.h, marks(list, e.read))
            }
            is PageEvent.Done -> {
                val page = pages[e.read.version]
                if (saved != null || e.read.quizCode != paper.code || page == null) return
                pages = pages + (e.read.version to Page(page.answers, page.wrong, e.image))
                status = waiting()
                finishIfComplete()
            }
        }
    }

    private fun finishIfComplete() {
        val images = (0 until paper.pages).map { pages[it]?.image ?: return }
        val answers = MutableList(paper.questions.size) { "" }
        for (n in 0 until paper.pages) paper.indices(n).zip(pages.getValue(n).answers).forEach { (i, a) -> answers[i] = a }
        analyzer?.setTarget(null)
        saved = store.addPaperScan(quiz, student, answers, paper.code, runCatching { GrayJpeg.encode(ReviewImage.column(images), 80) }.getOrNull())
        pages = pages.mapValues { Page(it.value.answers, it.value.wrong, null) }          // the picture is on disk now
        seen = null; status = ""; onSaved()
    }

    val wrongAll get() = pages.values.flatMap { it.wrong }.sortedBy { it.number }
}

/** «صحّح الأوراق»: which paper. The answer sheet opens the camera at once; a question paper needs its student first. */
@Composable
fun GradingSheet(app: AppState, quizId: String?, close: () -> Unit) {
    val quizzes = app.store.activeQuizzes.filter { it.paperReady && (quizId == null || it.id == quizId) }
    var choosing by remember { mutableStateOf(false) }
    if (quizzes.isEmpty()) { LaunchedEffect(Unit) { close(); app.open("scan") }; return }
    fun pick(q: Quiz) { close(); app.open("pick/${q.id}") }
    WaysSheet(if (choosing) "أي اختبار؟" else "أي ورقة تصحح؟", close) {
        if (choosing) LazyColumn { itemsIndexed(quizzes, key = { _, q -> q.id }) { i, q -> Card { if (i > 0) CardLine(); CardRow(q.name, questionsWord(q.questionCount), onClick = { pick(q) }) { Forward() } } } }
        else {
            WayRow(Icons.Filled.Apps, "ورقة الإجابة", "الجوال يعرف الاختبار والطالب منها") { close(); app.open("scan") }
            WayRow(Icons.Filled.Description, "ورقة الأسئلة", "تختار الطالب، ثم تصوّر صفحاته بأي ترتيب") { if (quizzes.size == 1) pick(quizzes[0]) else choosing = true }
        }
    }
}

/** «من صاحب الورقة؟»: the quiz's students by number, with the marks of those already graded. */
@Composable
fun PickStudentScreen(app: AppState, quizId: String) {
    val store = app.store
    store.version
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    var search by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf<Student?>(null) }
    val all = store.paperStudents(quiz); val papers = store.scansByStudent(quiz)
    val wanted = search.trim()
    val shown = if (wanted.isEmpty()) all else all.filter { wanted in it.name || it.gradalId.startsWith(wanted) }
    fun go(s: Student) = app.open("paper/${quiz.id}/${s.id}")
    Column(Modifier.fillMaxSize()) {
        Bar("من صاحب الورقة؟", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    Footer("${quiz.name}، صُحح ${all.count { it.id in papers }} من ${all.size}")
                    Field(search, "اسم الطالب أو رقمه") { search = it }
                    if (all.isEmpty()) Footer("لا طلاب بعد: أضفهم من تبويب «الطلاب».")
                }
            }
            cardRows(shown, { it.id }) { s ->
                CardRow(s.name, if (quiz.classIds.size > 1) store.className(s, quiz) else "", s.gradalId, onClick = { if (s.id in papers) asking = s else go(s) }) {
                    papers[s.id]?.let { store.grade(it, quiz).let { (e, p) -> MarkLabel(e, p) } } ?: Forward()
                }
            }
        }
    }
    asking?.let { s ->
        AlertDialog({ asking = null }, title = { Text("صُححت ورقة هذا الطالب من قبل") }, text = { Text("${s.name}. تحل الدرجة الجديدة محل القديمة بعد تصوير الورقة كاملة.") },
            confirmButton = { TextButton({ asking = null; go(s) }) { Text("صحّح من جديد") } }, dismissButton = { TextButton({ asking = null }) { Text("إلغاء") } })
    }
}

/** The camera on one student's question paper: the name on top, the wrong questions in red, then the mark. */
@Composable
fun PaperScannerScreen(app: AppState, quizId: String, studentId: String) {
    val store = app.store
    val quiz = store.quiz(quizId); val first = store.student(studentId); val layouts = store.paperLayout
    if (quiz == null || first == null || layouts == null || !quiz.paperReady) { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    val scan = remember { PaperScan(store, quiz, first) }
    val haptic = LocalHapticFeedback.current
    val beep = remember { runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }.getOrNull() }
    DisposableEffect(Unit) {
        scan.onAgreed = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
        scan.onSaved = { beep?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }
        onDispose { beep?.release() }
    }
    PaperScannerContent(app, scan) { modifier, onCamera ->
        CameraFeed(modifier, { still, main -> PaperAnalyzer(layouts, still) { e -> main { scan.handle(e) } }.also { a -> main { scan.analyzer = a } } }, onCamera)
    }
}

/** The screen without the camera itself, so the emulator test can show it with a page of its own. */
@Composable
fun PaperScannerContent(app: AppState, scan: PaperScan, feed: @Composable (Modifier, (Camera) -> Unit) -> Unit) {
    val store = app.store
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val paper = scan.paper; val saved = scan.saved
    val soft = Color.White.copy(alpha = 0.7f)
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IconButton({ app.back(); if (app.stack.lastOrNull()?.startsWith("pick/") == true) app.back() }) { Icon(Icons.Filled.Close, "إغلاق", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(scan.student.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1)
                Text(when { saved != null -> "حُفظت الورقة"; paper.pages == 1 -> "صفحة واحدة"; else -> "صُوّر ${scan.pages.size} من ${paper.pages}" }, color = soft, fontSize = 14.sp)
            }
            IconButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) { Icon(if (torch) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff, "المصباح", tint = Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            feed(Modifier.fillMaxSize()) { camera = it }
            scan.seen?.let { s ->
                Outline(s.corners, s.w, s.h)
                Canvas(Modifier.fillMaxSize()) {
                    val k = minOf(size.width / s.w, size.height / s.h)
                    val ox = (size.width - s.w * k) / 2; val oy = (size.height - s.h * k) / 2
                    val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textAlign = android.graphics.Paint.Align.CENTER; textSize = 15.sp.toPx(); typeface = android.graphics.Typeface.DEFAULT_BOLD }
                    val red = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD93025.toInt() }
                    for ((n, p) in s.marks) {
                        val x = ox + p.x.toFloat() * k; val y = oy + p.y.toFloat() * k
                        val w = text.measureText("$n") / 2 + 5.dp.toPx(); val h = 10.dp.toPx()
                        drawContext.canvas.nativeCanvas.apply { drawRoundRect(x - w, y - h, x + w, y + h, h, h, red); drawText("$n", x, y - (text.ascent() + text.descent()) / 2, text) }
                    }
                }
            }
            if (saved == null && scan.status.isNotEmpty()) Text(scan.status, Modifier.align(Alignment.BottomCenter).padding(12.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(50)).padding(horizontal = 16.dp, vertical = 8.dp),
                color = Color.White, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
        if (scan.pages.isNotEmpty() || saved != null) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (saved != null) store.grade(saved, scan.quiz).let { (e, p) -> Text(markText(e, p), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold) }
            WrongNumbers(scan.wrongAll)
            if (saved != null) {
                val papers = store.scansByStudent(scan.quiz); val all = store.paperStudents(scan.quiz)
                val at = all.indexOfFirst { it.id == scan.student.id }
                val next = (all.drop(at + 1) + all.take(maxOf(at, 0))).firstOrNull { it.id !in papers }
                if (next != null) BigButton("الطالب التالي: ${next.name}") { scan.begin(next) } else Text("صُححت أوراق كل الطلاب", color = Color.White, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DarkButton("أعد التصوير", Modifier.weight(1f)) { scan.begin(scan.student) }
                    DarkButton("قائمة الطلاب", Modifier.weight(1f)) { app.back() }
                }
            }
        }
    }
}

@Composable
private fun DarkButton(title: String, modifier: Modifier, onClick: () -> Unit) =
    Surface(onClick, modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(15.dp), color = Color(0xFF202B27)) { Box(contentAlignment = Alignment.Center) { Text(title, color = Color.White, fontSize = 15.sp) } }

/** The wrong questions' numbers in red boxes; which of them were left blank or marked twice is said under them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WrongNumbers(list: List<PaperScan.Wrong>) {
    if (list.isEmpty()) { Text("✓ كل الإجابات صحيحة", color = Color(0xFF7FDCB8), fontWeight = FontWeight.SemiBold); return }
    Text("الأسئلة الخاطئة", color = Color.White, fontSize = 15.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        list.forEach { w -> Box(Modifier.size(40.dp, 32.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFFC8372D)), contentAlignment = Alignment.Center) { Text("${w.number}", color = Color.White, fontWeight = FontWeight.Bold) } }
    }
    for ((kind, title) in listOf(PaperScan.Fault.BLANK to "بلا إجابة", PaperScan.Fault.DOUBLE to "أكثر من إجابة")) {
        val some = list.filter { it.kind == kind }
        if (some.isNotEmpty()) Text("$title: " + some.joinToString("، ") { "${it.number}" }, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
    }
}

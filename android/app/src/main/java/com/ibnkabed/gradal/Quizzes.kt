package com.ibnkabed.gradal

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EmptyPage(icon: ImageVector, title: String, note: String) = Column(Modifier.fillMaxWidth().padding(vertical = 60.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Icon(icon, null, Modifier.size(44.dp), tint = palette.green)
    Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Text(note, color = palette.muted, textAlign = TextAlign.Center)
}

/** The tests: drafts to review, each test with its grading, a new one with «+», and «صحّح الأوراق» below. */
@Composable
fun QuizListScreen(app: AppState) {
    val store = app.store
    store.version
    var making by remember { mutableStateOf(false) }
    var grading by remember { mutableStateOf(false) }
    val quizzes = store.activeQuizzes; val drafts = store.drafts
    Column(Modifier.fillMaxSize()) {
        Title("الاختبارات") { IconButton({ making = true }) { Icon(Icons.Filled.Add, "اختبار جديد") } }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (drafts.isEmpty() && quizzes.isEmpty()) item {
                EmptyPage(Icons.Filled.Checklist, "لا اختبارات بعد", if (app.ai.linked.isEmpty()) "اضغط + لاختبار بمفتاح جاهز. ولكتابة الأسئلة من كتابك اربط الذكاء الاصطناعي من «الإعدادات»."
                    else "اضغط + ليكتب الذكاء الاصطناعي الأسئلة من كتابك، أو لاختبار بمفتاح جاهز.")
            }
            items(drafts, key = { it.id }) { p -> QuizCard(p.request.name, questionsWord(p.questions.size) + "، راجعها ثم اعتمدها", null, { app.open("draft/${p.id}") }) { Pill("مسودة", Tone.WAIT) } }
            if (drafts.isNotEmpty() && quizzes.isNotEmpty()) item { CardTitle("اختباراتي") }
            items(quizzes, key = { it.id }) { q ->
                val roster = store.roster(q); val papers = store.scansByStudent(q)
                val done = roster.count { it.id in papers }
                val scans = if (roster.isEmpty()) store.countedScans(q).size else done
                val classes = q.classIds.map { store.className(it) }.filter { it.isNotEmpty() }
                val line = listOf(q.header.grade, if (classes.size == 1) classes[0] else if (classes.isEmpty()) "" else classesWord(classes.size), questionsWord(q.questionCount)).filter { it.isNotEmpty() }.joinToString("، ")
                QuizCard(q.name, line, if (done in 1 until roster.size) done.toFloat() / roster.size else null, { app.open("quiz/${q.id}") }) {
                    when {
                        scans == 0 -> Text("لم يُصحح بعد", fontSize = 14.sp, color = palette.muted)
                        roster.isEmpty() -> Text(sheetsWord(scans), fontSize = 14.sp, color = palette.muted)
                        done == roster.size -> Pill("اكتمل التصحيح")
                        else -> Text("$done من ${roster.size}", fontSize = 14.sp, color = palette.muted)
                    }
                }
            }
        }
        BottomBar { BigButton("صحّح الأوراق", Icons.Filled.CenterFocusStrong, enabled = quizzes.isNotEmpty()) { grading = true } }
    }
    if (grading) GradingSheet(app, null) { grading = false }
    if (making) WaysSheet("اختبار جديد", { making = false }) {
        WayRow(Icons.Filled.AutoAwesome, "من كتاب", "الذكاء الاصطناعي يكتب الأسئلة وتراجعها") { making = false; app.open("new") }
        WayRow(Icons.Filled.FormatListNumbered, "بمفتاح جاهز", "اختبار أعددته بنفسك، وتُدخل إجاباته") { making = false; app.open("manual") }
    }
}

/** A test in the list: its name, one line about it and how far its grading is. */
@Composable
private fun QuizCard(name: String, line: String, share: Float?, open: () -> Unit, end: @Composable () -> Unit) = Card {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Text(name, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold); end() }
        Text(line, fontSize = 14.sp, color = palette.muted)
        if (share != null) ShareBar(share, modifier = Modifier.padding(top = 4.dp))
    }
}

/** One test: its numbers, then its students, reports, skills and papers; «صحّح الأوراق» stays below. */
@Composable
fun QuizDetailScreen(app: AppState, quizId: String) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    var part by androidx.compose.runtime.saveable.rememberSaveable(quizId) { mutableStateOf(app.quizPart[quizId] ?: "students") }
    LaunchedEffect(part) { app.quizPart[quizId] = part }        // kept while a student's paper is open above
    var classId by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ReportKind.TOTAL) }
    var problem by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var grading by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val counted = store.countedScans(quiz)
    val percents = counted.map { val (e, p) = store.grade(it, quiz); percentOf(e, p) }
    val classes = quiz.classIds.filter { store.className(it).isNotEmpty() }
    val pdf = "application/pdf"; val excel = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    fun file(then: (java.io.File) -> Unit, make: () -> java.io.File) {
        problem = null
        scope.launch { try { then(withContext(Dispatchers.IO) { make() }) } catch (e: Exception) { problem = "تعذّر إنشاء الملف: ${e.message ?: ""}" } }
    }

    Column(Modifier.fillMaxSize()) {
        Bar(quiz.name, app::back) {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "المزيد") }
                DropdownMenu(menu, { menu = false }) {
                    if (quiz.paperId != null) DropdownMenuItem({ Text("عدّل الأسئلة") }, { menu = false; app.open("draft/${quiz.paperId}") })
                    else DropdownMenuItem({ Text("عدّل المفتاح") }, { menu = false; app.open("manual/${quiz.id}") })
                    DropdownMenuItem({ Text("احذف الاختبار", color = Red) }, { menu = false; confirmDelete = true })
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                    Card { Row(Modifier.padding(vertical = 12.dp)) {
                        fun percent(v: Double?) = v?.let { "${Math.round(it)}٪" } ?: "—"
                        listOf("${percents.size}" to "ورقة", percent(if (percents.isEmpty()) null else percents.average()) to "المتوسط", percent(percents.maxOrNull()) to "الأعلى", percent(percents.minOrNull()) to "الأدنى").forEach { (v, l) ->
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Text(v, fontSize = 20.sp, fontWeight = FontWeight.Bold); Text(l, fontSize = 13.sp, color = palette.muted) }
                        }
                    } }
                    Segmented(listOf("students" to "الطلاب", "reports" to "التقارير", "skills" to "المهارات", "papers" to "الأوراق"), part) { part = it }
                    problem?.let { Text(it, color = Red, fontSize = 14.sp) }
                    if (classes.size > 1 && (part == "students" || part == "skills")) Chips(listOf("" to "الكل") + classes.map { it to store.className(it) }, classId) { classId = it }
                }
            }
            when (part) {
                "students" -> {
                    val papers = store.scansByStudent(quiz); val all = store.roster(quiz)
                    val list = if (classId.isEmpty()) all else all.filter { classId in it.classIds }
                    val inList = all.map { it.id }.toSet()
                    // papers of students outside the quiz's classes, or with an unknown number
                    val others = if (classId.isEmpty()) counted.filter { store.resolvedStudent(it, quiz)?.id !in inList } else emptyList()
                    fun open(s: Scan) = app.open("review/${s.id}/${quiz.id}")
                    if (list.isEmpty() && others.isEmpty()) item { Footer("لا طلاب في هذا الاختبار بعد. اختر فصوله من «المزيد»، أو صحّح أول ورقة.") }
                    cardRows(list, { it.id }) { s ->
                        val scan = papers[s.id]
                        CardRow(s.name, lead = s.gradalId, onClick = scan?.let { { open(it) } }) {
                            if (scan != null) store.grade(scan, quiz).let { (e, p) -> MarkLabel(e, p) } else Text("لم تُصحح", fontSize = 14.sp, color = palette.muted)
                        }
                    }
                    if (others.isNotEmpty()) {
                        if (list.isNotEmpty()) item { CardTitle("أوراق أخرى"); Spacer(Modifier.height(10.dp)) }
                        cardRows(others, { it.id }) { s ->
                            CardRow(store.displayName(s, quiz), tint = if (store.resolvedStudent(s, quiz) == null) Orange else palette.ink, onClick = { open(s) }) { store.grade(s, quiz).let { (e, p) -> MarkLabel(e, p) } }
                        }
                    }
                }
                "reports" -> item {
                    val report = store.gradeReport(quiz)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Chips(ReportKind.entries.filter { it != ReportKind.SECTIONS || report.sections.isNotEmpty() }.map { it to it.title }, kind) { kind = it }
                        ReportTable(report, kind)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            BigButton("PDF", modifier = Modifier.weight(1f), quiet = true) { file({ share(context, it, pdf, kind.title) }) { store.reportFile(quiz, kind, true) } }
                            BigButton("Excel", modifier = Modifier.weight(1f), quiet = true) { file({ share(context, it, excel, kind.title) }) { store.reportFile(quiz, kind, false) } }
                            BigButton("طباعة", modifier = Modifier.weight(1f), quiet = true) { file({ Printing.printPdf(context, it, quiz.name) }) { store.reportFile(quiz, kind, true) } }
                        }
                        Card {
                            CardRow("السجل الكامل", "ملف Excel فيه درجة كل سؤال وقسم", onClick = { file({ share(context, it, excel, "السجل") }) { store.recordFile(quiz) } }) { Icon(Icons.Filled.Share, null, tint = palette.muted) }
                            if (counted.isNotEmpty()) {
                                CardLine()
                                CardRow("الأوراق المصححة", "صور الأوراق وعليها التصحيح، ملف PDF واحد", onClick = { file({ share(context, it, pdf, "الأوراق المصححة") }) { store.gradedPapersFile(quiz) } }) { Icon(Icons.Filled.Share, null, tint = palette.muted) }
                            }
                        }
                    }
                }
                "skills" -> item {
                    val papers = store.skillPapers(quiz, classId).papers
                    val results = SkillRules.results(store.skillItems(quiz), papers).sortedBy { it.percent }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (results.isEmpty()) SkillsEmpty(quiz, papers.isEmpty()) else Card {
                            results.forEachIndexed { i, r ->
                                val wide = InterventionRules.classWide(r, store.settings.classShare)
                                if (i > 0) CardLine()
                                Column(Modifier.fillMaxWidth().clickable { app.open("skills/${quiz.id}/${classPart(classId)}") }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row { Text(Formula.shown(r.skill), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp); Text("${r.percent}٪", fontWeight = FontWeight.SemiBold, fontSize = 17.sp) }
                                    Footer((if (wide) "ضعف عام في الفصل، " + studentsWord(r.below.size) else if (r.below.isEmpty()) "متقنة" else "متابعة فردية، " + studentsWord(r.below.size)) + if (r.early) "، مؤشر أولي" else "")
                                    ShareBar(r.percent / 100f, if (wide) palette.red else if (r.below.isEmpty()) palette.green else palette.amber, Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                        Card {
                            CardRow("الحصة القادمة", "مجموعات ونشاط لكل مجموعة", onClick = { app.open("next/${quiz.id}/${classPart(classId)}") }) { Forward() }
                            CardLine()
                            CardRow("تحليل الأسئلة", "من أصاب في كل سؤال، وماذا اختار الباقون", onClick = { app.open("analysis/${quiz.id}") }) { Forward() }
                        }
                    }
                }
                else -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Card { store.printItems(quiz).forEachIndexed { i, item ->
                            if (i > 0) CardLine()
                            CardRow(item.title, item.note, modifier = Modifier.testTag("print-${item.id}"), onClick = { app.open("print/${quiz.id}/${item.id}") }) { Icon(Icons.Filled.Print, null, tint = palette.muted) }
                        } }
                        if (quiz.paperId != null && !quiz.paperReady) Footer("أسئلة هذا الاختبار أطول من أربع صفحات، فيُصحح بورقة الإجابة.")
                        Footer("رمز الاختبار ${quiz.code}")
                    }
                }
            }
        }
        BottomBar { BigButton("صحّح الأوراق", Icons.Filled.CenterFocusStrong) { grading = true } }
    }
    if (grading) GradingSheet(app, quiz.id) { grading = false }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("يُحذف «${quiz.name}» ونتائجه؟") },
        confirmButton = { TextButton({ store.deleteQuiz(quiz.id); confirmDelete = false; app.back() }) { Text("احذف", color = Red) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } })
}

/** A grade report on the screen: it scrolls sideways when it is wide. */
@Composable
private fun ReportTable(report: GradeReport, kind: ReportKind) {
    val middle = when (kind) { ReportKind.TOTAL -> emptyList(); ReportKind.SECTIONS -> report.sections.map { it.name }; ReportKind.QUESTIONS -> report.questionMax.indices.map { "${it + 1}" } }
    val head = listOf("الرقم", "الطالب") + middle + "المجموع"
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.card)) {
        val name = if (middle.isEmpty()) maxWidth - 46.dp - 74.dp else 150.dp
        val cell = if (middle.isEmpty()) 0.dp else maxOf(if (kind == ReportKind.QUESTIONS) 30.dp else 74.dp, (maxWidth - 46.dp - 150.dp - 74.dp) / middle.size)
        val widths = listOf(46.dp, name) + middle.map { cell } + 74.dp
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            @Composable fun line(cells: List<String>, header: Boolean) = Row(Modifier.heightIn(min = if (header) 44.dp else 40.dp), verticalAlignment = Alignment.CenterVertically) {
                cells.forEachIndexed { i, s ->
                    Text(s, Modifier.width(widths[i]).padding(horizontal = 3.dp), fontSize = if (header) 13.sp else 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = if (i == 1) TextAlign.Start else TextAlign.Center, color = if (header || i == 0) palette.muted else palette.ink,
                        fontWeight = if (header) FontWeight.SemiBold else if (i == cells.size - 1) FontWeight.Bold else FontWeight.Normal)
                }
            }
            line(head, true)
            report.classes.flatMap { it.students }.forEach { s ->
                HorizontalDivider(Modifier.width(widths.reduce { a, b -> a + b }), color = palette.line)
                line(listOf(s.gradalId, s.name) + (report.values(kind, s)?.map { fmt(it) } ?: List(middle.size + 1) { "—" }), false)
            }
        }
    }
}

/** A paper before printing: the pages as they come out, share and print. */
@Composable
fun PrintPreviewScreen(app: AppState, quizId: String, itemId: String) {
    val store = app.store
    val context = LocalContext.current
    val quiz = store.quiz(quizId); val item = quiz?.let { q -> store.printItems(q).firstOrNull { it.id == itemId } }
    if (quiz == null || item == null) { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    var file by remember { mutableStateOf<java.io.File?>(null) }
    var pages by remember { mutableStateOf(listOf<android.graphics.Bitmap>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    val html = remember { if (item.kind == "paper" || item.kind == "model") runCatching { store.paperHtml(quiz, item.kind == "model") }.getOrNull() else null }
    LaunchedEffect(Unit) {
        if (html == null) try { val f = withContext(Dispatchers.IO) { store.sheetFile(item, quiz) }; file = f; withContext(Dispatchers.IO) { Printing.pages(f) { pages = pages + it } } }
        catch (e: Exception) { problem = e.message }
    }
    Column(Modifier.fillMaxSize()) {
        Bar(item.title, app::back)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                html != null -> AndroidView({ android.webkit.WebView(it).apply { settings.useWideViewPort = true; settings.loadWithOverviewMode = true; settings.builtInZoomControls = true; settings.displayZoomControls = false
                    // as wide on the screen as the printed page's text
                    loadDataWithBaseURL(null, html.replace("<head>", "<head><meta name=\"viewport\" content=\"width=760\">").replace("body { margin: 0;", "body { margin: 24px;"), "text/html", "utf-8", null) } }, Modifier.fillMaxSize())
                problem != null -> Text(problem ?: "", color = Red, textAlign = TextAlign.Center)
                pages.isEmpty() -> CircularProgressIndicator()
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(pages) { Image(it.asImageBitmap(), item.title, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
                }
            }
        }
        BottomBar {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (html == null) BigButton("شارك", Icons.Filled.Share, Modifier.weight(1f), quiet = true, enabled = file != null) { file?.let { share(context, it, "application/pdf", item.title) } }
                BigButton("طباعة", Icons.Filled.Print, Modifier.weight(1f), enabled = html != null || file != null) {
                    val title = "${quiz.name} - ${item.title}"
                    if (html != null) Printing.printHtml(context, html, title) else file?.let { Printing.printPdf(context, it, title) }
                }
            }
            Text("الطباعة على A4 بالحجم الكامل، بلا تصغير", Modifier.fillMaxWidth(), fontSize = 13.sp, color = palette.muted, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun AnalysisScreen(app: AppState, quizId: String) {
    val store = app.store
    val quiz = store.quiz(quizId) ?: return
    val scans = store.countedScans(quiz)
    Column(Modifier.fillMaxSize()) {
        Bar("تحليل الأسئلة", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Footer("النسبة نسبة من أجاب صحيحًا، والأعداد عدد من اختار كل حرف. والحرف الأخضر هو الإجابة الصحيحة.") }
            items((0 until quiz.questionCount).toList()) { i ->
                var counted = 0; var correct = 0; var blank = 0; var multiple = 0
                val letters = IntArray(4)
                val accepted = quiz.key.getOrElse(i) { "" }
                for (s in scans) {
                    val a = s.answers.getOrElse(i) { "" }
                    when { a.isEmpty() -> blank++; a.length > 1 -> multiple++; else -> Grading.letters.indexOf(a).takeIf { it >= 0 }?.let { letters[it]++ } }
                    if (accepted.isNotEmpty()) { counted++; if (Grading.isCorrect(a, accepted)) correct++ }
                }
                Panel {
                    Row { Text("السؤال ${i + 1}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); Text(if (counted == 0) "لا يُحتسب" else "${Math.round(correct * 100.0 / counted)}٪", fontWeight = FontWeight.Bold) }
                    CompositionLocalProvider(LocalLayoutDirection provides if (quiz.isArabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Grading.letters.forEachIndexed { j, l ->
                                val isKey = accepted.contains(l)
                                Text("${Grading.display(l, quiz.language)} ${letters[j]}", fontWeight = if (isKey) FontWeight.Bold else FontWeight.Normal, color = if (isKey) Green else MaterialTheme.colorScheme.onSurface)
                            }
                            Text("فارغ $blank", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (multiple > 0) Text("متعدد $multiple", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** A new test written from a book's pages by the linked AI, in the parts the teacher names. */
@Composable
fun NewFromBookScreen(app: AppState) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("") }
    var language by remember { mutableStateOf("ar") }
    var bookId by remember { mutableStateOf("") }
    var pageFrom by remember { mutableIntStateOf(1) }
    var pageTo by remember { mutableIntStateOf(10) }
    val parts = remember { mutableStateListOf<PaperSection>().apply { addAll(PaperSection.defaults("ar")) } }
    var partsEdited by remember { mutableStateOf(false) }
    var classIds by remember { mutableStateOf(listOf<String>()) }
    var notes by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(listOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var answerWay by remember { mutableStateOf(AnswerWay.BOTH) }
    var step by remember { mutableIntStateOf(1) }
    var deleting by remember { mutableStateOf(false) }
    val book = store.books.firstOrNull { it.id == bookId }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        if (app.adding != null) return@rememberLauncherForActivityResult
        error = null; app.adding = 0
        app.scope.launch {      // a large book takes a while: it is added even when the teacher leaves the screen
            try { val b = store.addBook(uri, displayName(context, uri, "كتاب")) { app.adding = it }; bookId = b.id; pageFrom = 1; pageTo = minOf(b.pages, 10) }
            catch (e: Exception) { error = e.message }
            finally { app.adding = null }
        }
    }
    val ordinals = listOf("الأول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن", "التاسع", "العاشر")

    fun request(b: Book) = PaperRequest(name.trim(), subject, grade, language, classIds, b.id, pageFrom, pageTo, parts.filter { it.kind == Kind.MCQ }.sumOf { it.count },
            parts.filter { it.kind == Kind.TF }.sumOf { it.count }, notes, parts.toList(), answerWay)

    fun next() {
        error = null
        val b = book
        if (step == 1) error = when { b == null -> "اختر الكتاب أولًا"; name.isBlank() -> "اكتب اسم الاختبار"
            pageFrom < 1 || pageTo < pageFrom || pageTo > b.pages -> "الصفحات من 1 إلى ${b.pages}، والأولى قبل الأخيرة"; else -> null }
        else if (b != null) try { ExamMaker.validate(request(b), b.pages) } catch (e: Exception) { error = e.message }
        if (error == null) step++
    }

    fun start() {
        val b = book ?: return
        val req = request(b)
        error = null; lines = emptyList()
        try { ExamMaker.validate(req, b.pages) } catch (e: Exception) { error = e.message; return }
        running = true
        scope.launch {
            try {
                val done = ExamMaker.write(req, store, app.ai) { line -> lines = lines + line }
                val paper = Paper(createdAt = stamp(), request = req, questions = ExamMaker.assign(done.questions, req.parts), providers = done.providers, note = done.note)
                store.saveDraft(paper)
                app.replaceTop("draft/${paper.id}")
            } catch (e: Exception) { error = e.message }
            running = false
        }
    }

    if (deleting && book != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("حذف «${book.name}» من التطبيق؟") },
        text = { Text("تبقى اختباراتك التي كُتبت منه، ويبقى ملفك الأصلي كما هو.") },
        confirmButton = { TextButton({ deleting = false; bookId = ""; store.deleteBook(book.id) }) { Text("احذفه", color = Red) } },
        dismissButton = { TextButton({ deleting = false }) { Text("إلغاء") } })

    val previous = { error = null; if (step == 1) app.back() else step-- }
    androidx.activity.compose.BackHandler(running || step > 1) { if (!running) previous() }
    Column(Modifier.fillMaxSize().imePadding()) {
        Bar("اختبار من كتاب", { if (!running) previous() }) { Text("$step من 3", Modifier.padding(horizontal = 12.dp), color = palette.muted) }
        ShareBar(step / 3f, modifier = Modifier.padding(horizontal = 16.dp))
        key(step) { LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (step) {
                1 -> {
                    if (app.ai.linked.isEmpty()) item { Text("اربط مزوّد ذكاء اصطناعي أولًا من «الإعدادات»: Gemini مجاني ويكفي.", color = Orange) }
                    item { CardTitle("من أي كتاب؟") }
                    items(store.books, key = { it.id }) { b -> WayRow(Icons.Filled.MenuBook, b.name, pagesWord(b.pages), b.id == bookId) { bookId = b.id; pageFrom = 1; pageTo = minOf(b.pages, 10) } }
                    item { WayRow(Icons.Filled.Add, "أضف كتابًا PDF", app.adding?.let { "يُحفظ الكتاب كاملًا: $it٪" } ?: "من ملفات الجوال، مهما كان حجمه") { if (app.adding == null) pick.launch(arrayOf("application/pdf")) } }
                    if (book != null) item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CardTitle("الصفحات")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Field(if (pageFrom > 0) "$pageFrom" else "", "من", Modifier.weight(1f), number = true) { pageFrom = it.filter(Char::isDigit).take(4).toIntOrNull() ?: 0 }
                                Field(if (pageTo > 0) "$pageTo" else "", "إلى", Modifier.weight(1f), number = true) { pageTo = it.filter(Char::isDigit).take(4).toIntOrNull() ?: 0 }
                            }
                            Footer("في الكتاب ${pagesWord(book.pages)}. الأرقام كما في الملف نفسه، وثلاثون صفحة على الأكثر. والكتاب محفوظ كاملًا، ولا يُرسل إلى الذكاء الاصطناعي إلا ما تختاره.")
                            TextButton({ deleting = true }) { Text("احذف الكتاب", color = Red) }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CardTitle("الاختبار")
                            Field(name, "اسم الاختبار (مثال: اختبار الوحدة الثالثة)") { name = it }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field(subject, "المادة", Modifier.weight(1f)) { subject = it }; Field(grade, "الصف", Modifier.weight(1f)) { grade = it } }
                            Segmented(listOf("ar" to "العربية", "en" to "English"), language) { language = it; if (!partsEdited) { parts.clear(); parts.addAll(PaperSection.defaults(it)) } }
                        }
                    }
                }
                2 -> {
                    item { CardTitle("أقسام الورقة: " + questionsWord(parts.sumOf { it.count })) }
                    items(parts.indices.toList(), key = { parts[it].id }) { i ->
                        val part = parts[i]
                        Panel {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(part.name, { parts[i] = part.copy(name = it); partsEdited = true }, label = { Text("اسم القسم") }, singleLine = true, modifier = Modifier.weight(1f))
                                if (parts.size > 1) IconButton({ parts.removeAt(i); partsEdited = true }) { Icon(Icons.Filled.DeleteOutline, "احذف القسم", tint = Red) }
                            }
                            Segmented(listOf(Kind.MCQ.id to "اختيار من متعدد", Kind.TF.id to "صح أو خطأ"), part.kind.id) { parts[i] = part.copy(kind = Kind.of(it)); partsEdited = true }
                            Stepper("عدد الأسئلة", part.count, 1..60) { parts[i] = part.copy(count = it); partsEdited = true }
                        }
                    }
                    item { BigButton("أضف قسمًا", Icons.Filled.Add, quiet = true) {
                        parts += PaperSection(name = if (language == "ar") "السؤال ${ordinals.getOrElse(parts.size) { (parts.size + 1).toString() }}" else "Part ${parts.size + 1}", kind = Kind.MCQ, count = 5); partsEdited = true
                    } }
                    item { Footer("المجموع من ${SheetGeometry.MIN_QUESTIONS} إلى ${SheetGeometry.MAX_QUESTIONS} سؤالًا.") }
                    item { CardTitle("ملاحظة للكاتب (اختياري)") }
                    item { Field(notes, "مثال: ركّز على المفاهيم لا على الأرقام", singleLine = false) { notes = it } }
                }
                else -> {
                    item { CardTitle("كيف يجيب الطلاب؟") }
                    item { WayRow(Icons.Filled.Description, "على ورقة الأسئلة نفسها", "ورقة واحدة فيها الأسئلة والدوائر، وتختار الطالب عند التصحيح", answerWay == AnswerWay.QUESTIONS) { answerWay = AnswerWay.QUESTIONS } }
                    item { WayRow(Icons.Filled.Apps, "على ورقة إجابة منفصلة", "الجوال يعرف الطالب من ورقته", answerWay == AnswerWay.SHEET) { answerWay = AnswerWay.SHEET } }
                    item { WayRow(Icons.Filled.LibraryBooks, "الطريقتان", "تُجهَّز الورقتان وتختار عند التصحيح", answerWay == AnswerWay.BOTH) { answerWay = AnswerWay.BOTH } }
                    item { CardTitle("الفصول") }
                    item { ClassChips(app, classIds) { classIds = it } }
                    if (running || lines.isNotEmpty()) item { Panel { lines.forEach { Text(it, fontSize = 14.sp) }; if (running) LinearProgressIndicator(Modifier.fillMaxWidth()) } }
                }
            }
            error?.let { item { Text(it, color = Red) } }
        } }
        BottomBar {
            if (step < 3) BigButton("التالي", onClick = ::next)
            else BigButton("اكتب الأسئلة", Icons.Filled.AutoAwesome, enabled = app.ai.linked.isNotEmpty(), busy = running, onClick = ::start)
        }
    }
}

/** The draft (or an approved test's questions): edit, then approve to make the test and its papers. */
@Composable
fun PaperReviewScreen(app: AppState, paperId: String) {
    val store = app.store
    var paper by remember(paperId) { mutableStateOf(store.paper(paperId)) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val p = paper ?: run { Column { Bar("", app::back); Footer("المسودة غير موجودة.") }; return }
    val ar = p.request.language == "ar"
    val letters = if (ar) Grading.arabicLetters else Grading.letters
    val tfWords = if (ar) listOf("صح", "خطأ") else listOf("True", "False")
    val parts = p.request.parts
    val groups = parts.indices.toList() + if (p.questions.any { it.section == null || it.section >= parts.size }) listOf(-1) else emptyList()
    fun indices(si: Int) = p.questions.indices.filter { i -> val s = p.questions[i].section; if (si >= 0) s == si else s == null || s >= parts.size }
    fun update(i: Int, q: Question) { paper = p.copy(questions = p.questions.toMutableList().also { it[i] = q }) }
    fun add(kind: Kind, si: Int) {
        val q = Question(kind = kind, text = "", options = if (kind == Kind.MCQ) List(4) { "" } else emptyList(), answer = 0, section = if (si >= 0) si else null)
        val last = indices(si).lastOrNull()
        paper = p.copy(questions = p.questions.toMutableList().also { if (last != null) it.add(last + 1, q) else it.add(q) })
    }

    Column(Modifier.fillMaxSize()) {
        Bar(if (p.quizId == null) "راجع الأسئلة" else "تعديل الأسئلة", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            p.note?.let { item { Text(it, color = Orange) } }
            item {
                Panel {
                    OutlinedTextField(p.request.name, { paper = p.copy(request = p.request.copy(name = it)) }, label = { Text("اسم الاختبار") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.request.subject, { paper = p.copy(request = p.request.copy(subject = it)) }, label = { Text("المادة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.request.grade, { paper = p.copy(request = p.request.copy(grade = it)) }, label = { Text("الصف") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Footer("عدّل ما تشاء، ثم اعتمد الاختبار لتُجهَّز أوراقه. والمهارة وسبب الخطأ لك وحدك، ولا يُطبعان.")
                }
            }
            item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { CardTitle("الفصول"); ClassChips(app, p.request.classIds) { paper = p.copy(request = p.request.copy(classIds = it)) } } }
            for (si in groups) {
                item(key = "head$si") {
                    val sections = p.request.sections
                    if (si >= 0 && sections != null && si < sections.size) OutlinedTextField(sections[si].name, { v ->
                        paper = p.copy(request = p.request.copy(sections = sections.toMutableList().also { it[si] = it[si].copy(name = v) }))
                    }, label = { Text("اسم القسم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    else Text(if (si >= 0) parts[si].name else "أسئلة أخرى", fontWeight = FontWeight.Bold)
                }
                for (qi in indices(si)) item(key = p.questions[qi].id) {
                    val q = p.questions[qi]
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${qi + 1}.", fontWeight = FontWeight.Bold); Spacer(Modifier.width(6.dp))
                            Text(if (q.kind == Kind.MCQ) "اختيار من متعدد" else "صح أو خطأ", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            IconButton({ paper = p.copy(questions = p.questions.filterIndexed { i, _ -> i != qi }) }) { Icon(Icons.Filled.DeleteOutline, "احذف السؤال") }
                        }
                        OutlinedTextField(q.text, { update(qi, q.copy(text = it)) }, label = { Text("نص السؤال") }, modifier = Modifier.fillMaxWidth())
                        if (q.kind == Kind.MCQ) for (k in 0 until 4) { Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ update(qi, q.copy(answer = k)) }) { Icon(if (q.answer == k) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (q.answer == k) Green else MaterialTheme.colorScheme.onSurfaceVariant) }
                            Text(letters[k] + ")")
                            OutlinedTextField(q.options.getOrElse(k) { "" }, { v -> update(qi, q.copy(options = (0 until 4).map { j -> if (j == k) v else q.options.getOrElse(j) { "" } })) },
                                label = { Text("البديل") }, textStyle = formulaStyle(q.options.getOrElse(k) { "" }), singleLine = true, modifier = Modifier.weight(1f))
                        }
                            if (q.answer != k) OutlinedTextField(q.reasons.getOrElse(k) { "" }, { v -> update(qi, q.copy(reasons = (0 until 4).map { j -> if (j == k) v else q.reasons.getOrElse(j) { "" } })) },
                                label = { Text("لماذا قد يختاره الطالب؟ (اختياري)", fontSize = 12.sp) }, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp), modifier = Modifier.fillMaxWidth().padding(start = 48.dp))
                        } else Segmented(listOf("0" to tfWords[0], "1" to tfWords[1]), q.answer.toString()) { update(qi, q.copy(answer = it.toInt())) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            var pick by remember { mutableStateOf(false) }
                            OutlinedTextField(q.skill, { update(qi, q.copy(skill = it)) }, label = { Text("المهارة (اختياري)") }, singleLine = true, modifier = Modifier.weight(1f))
                            val skills = SkillRules.distinct(p.questions.map { it.skill })
                            if (skills.isNotEmpty()) Box {
                                IconButton({ pick = true }) { Icon(Icons.Filled.ArrowDropDown, "مهارات الاختبار") }
                                DropdownMenu(pick, { pick = false }) { skills.forEach { s -> DropdownMenuItem({ Text(s) }, { pick = false; update(qi, q.copy(skill = s)) }) } }
                            }
                        }
                    }
                }
                item(key = "add$si") {
                    val kind = if (si >= 0) parts[si].kind else null
                    Row { if (kind != Kind.TF) TextButton({ add(Kind.MCQ, si) }) { Text("+ سؤال اختيار") }; Spacer(Modifier.weight(1f)); if (kind != Kind.MCQ) TextButton({ add(Kind.TF, si) }) { Text("+ صح أو خطأ") } }
                }
            }
            item { Footer("الأسئلة: ${questionsWord(p.questions.size)}. والمجموع من ${SheetGeometry.MIN_QUESTIONS} إلى ${SheetGeometry.MAX_QUESTIONS}.") }
            error?.let { item { Text(it, color = Red) } }
            item {
                Button({ error = null; try { val q = store.approve(p); app.stack.clear(); app.open("quiz/${q.id}") } catch (e: Exception) { error = e.message } }, Modifier.fillMaxWidth().height(48.dp)) {
                    Text(if (p.quizId == null) "اعتمد الاختبار" else "احفظ التعديل", fontWeight = FontWeight.Bold)
                }
                if (p.quizId == null) {
                    TextButton({ store.saveDraft(p); app.back() }) { Text("احفظ المسودة") }
                    TextButton({ confirmDelete = true }) { Text("احذف المسودة", color = Red) }
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("تُحذف المسودة نهائيًا؟") },
        confirmButton = { TextButton({ store.deleteDraft(paperId); confirmDelete = false; app.back() }) { Text("احذف", color = Red) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } })
}

/** A test prepared elsewhere: Gradal prints its answer sheets and grades them with the key typed here. */
@Composable
fun ManualQuizScreen(app: AppState, quizId: String?) {
    val store = app.store
    val existing = store.quiz(quizId)
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var subject by remember { mutableStateOf(existing?.header?.subject ?: "") }
    var language by remember { mutableStateOf(existing?.language ?: "ar") }
    var count by remember { mutableIntStateOf(existing?.questionCount ?: 20) }
    var classIds by remember { mutableStateOf(existing?.classIds ?: emptyList()) }
    val key = remember { mutableStateListOf<String>().apply { addAll(existing?.key ?: List(20) { "" }) } }
    val skills = remember { mutableStateListOf<QuizSection>().apply { addAll(existing?.skills ?: emptyList()) } }
    var error by remember { mutableStateOf<String?>(null) }
    fun save() {
        val k = (key.toList() + List(maxOf(0, count - key.size)) { "" }).take(count)
        try { val q = store.saveManualQuiz(quizId, name, subject, language, classIds, k, skills.toList()); if (quizId == null) app.replaceTop("quiz/${q.id}") else app.back() } catch (e: Exception) { error = e.message }
    }
    Column(Modifier.fillMaxSize()) {
        Bar(if (quizId == null) "اختبار بمفتاح جاهز" else "تعديل المفتاح", app::back) { TextButton(::save) { Text("احفظ", fontWeight = FontWeight.Bold) } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    OutlinedTextField(name, { name = it }, label = { Text("اسم الاختبار") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("quiz-name"))
                    OutlinedTextField(subject, { subject = it }, label = { Text("المادة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("ورقة الإجابة")
                    Segmented(listOf("ar" to "العربية (أ ب ج د)", "en" to "English (A B C D)"), language) { language = it }
                    Stepper("عدد الأسئلة: $count", count, SheetGeometry.MIN_QUESTIONS..SheetGeometry.MAX_QUESTIONS) { count = it }
                    Footer("لاختبار أعددته بنفسك: يطبع Gradal ورقة الإجابة، ويصحح بالمفتاح الذي تدخله هنا.")
                }
            }
            item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { CardTitle("الفصول"); ClassChips(app, classIds) { classIds = it } } }
            item { Text("مفتاح الإجابة", fontWeight = FontWeight.SemiBold) }
            items((0 until count).toList()) { i ->
                CompositionLocalProvider(LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${i + 1}", Modifier.width(30.dp))
                        Grading.letters.forEach { l ->
                            val on = key.getOrElse(i) { "" } == l
                            Box(Modifier.size(36.dp).background(if (on) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f) else Color.Gray.copy(alpha = 0.12f), CircleShape)
                                .clickable { while (key.size <= i) key += ""; key[i] = if (on) "" else l }.testTag("key-$i-$l"), contentAlignment = Alignment.Center) {
                                Text(Grading.display(l, language), fontWeight = FontWeight.Bold, color = if (on) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
            item {
                Panel {
                    Text("المهارات (اختياري)", fontWeight = FontWeight.SemiBold)
                    skills.forEachIndexed { i, s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(s.name, { skills[i] = s.copy(name = it) }, label = { Text("اسم المهارة") }, singleLine = true, modifier = Modifier.weight(1f))
                            IconButton({ skills.removeAt(i) }) { Icon(Icons.Filled.DeleteOutline, "احذف المهارة") }
                        }
                        Stepper("من السؤال", s.from, 1..count) { skills[i] = s.copy(from = it) }
                        Stepper("إلى السؤال", s.to, 1..count) { skills[i] = s.copy(to = it) }
                    }
                    TextButton({ skills += QuizSection("", minOf((skills.maxOfOrNull { it.to } ?: 0) + 1, count), count) }) { Text("+ مهارة") }
                    Footer("وزّع الأسئلة على المهارات لترى أيها يحتاج إلى تعزيز. ولا يُطبع منها شيء.")
                }
            }
            error?.let { item { Text(it, color = Red) } }
        }
    }
}

/** One scanned paper: its correction copy, the student, the score, and the answers to correct by hand. */
@Composable
fun ScanReviewScreen(app: AppState, scanId: String, quizId: String) {
    val store = app.store
    store.version
    val quiz = store.quiz(quizId)
    var draft by remember { mutableStateOf<Scan?>(null) }
    val scan = draft ?: store.scan(scanId)
    var confirmDelete by remember { mutableStateOf(false) }
    var pickStudent by remember { mutableStateOf(false) }
    if (quiz == null || scan == null) { Column { Bar("", app::back); Footer("حُذفت هذه الورقة.") }; return }
    val graded = remember(scan, store.version) { if (store.imageFile(scanId).exists()) runCatching { store.gradedImage(scan, quiz) }.getOrNull() else null }
    val (e, p) = Grading.grade(quiz, scan.answers)
    Column(Modifier.fillMaxSize()) {
        Bar(store.displayName(scan, quiz), app::back) { if (draft != null) TextButton({ draft?.let { store.updateScan(it) }; draft = null }) { Text("حفظ", fontWeight = FontWeight.Bold) } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                if (graded != null) Image(graded.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                else Footer("صورة الورقة غير متاحة.")
            }
            item {
                Panel {
                    Box {
                        OutlinedButton({ pickStudent = true }, Modifier.fillMaxWidth()) { Text("الطالب: " + (store.student(scan.studentId)?.let { "${it.name} (${it.gradalId})" } ?: "غير محدد")) }
                        DropdownMenu(pickStudent, { pickStudent = false }) {
                            DropdownMenuItem({ Text("غير محدد") }, { draft = scan.copy(studentId = null); pickStudent = false })
                            store.studentsFor(quiz).forEach { s -> DropdownMenuItem({ Text("${s.name} (${s.gradalId})") }, { draft = scan.copy(studentId = s.id); pickStudent = false }) }
                        }
                    }
                    Text(store.displayName(scan, quiz), color = if (store.resolvedStudent(scan, quiz) == null) Orange else MaterialTheme.colorScheme.onSurfaceVariant)
                    Labeled(if (scan.paperCode == null) "الرقم المقروء" else "رقم الطالب", scan.gradalId.ifEmpty { "—" })
                    Labeled("الدرجة", "${fmt(e)} من ${fmt(p)} (${Math.round(percentOf(e, p))}٪)")
                    if (scan.edited) Footer("عُدّلت يدويًا")
                }
            }
            item { Text("الإجابات", fontWeight = FontWeight.SemiBold) }
            items((0 until quiz.questionCount).toList()) { i ->
                val accepted = quiz.key.getOrElse(i) { "" }
                val answer = scan.answers.getOrElse(i) { "" }
                CompositionLocalProvider(LocalLayoutDirection provides if (quiz.isArabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${i + 1}", Modifier.width(30.dp))
                        Grading.letters.forEach { l ->
                            val on = answer.contains(l); val right = accepted.contains(l)
                            Box(Modifier.size(34.dp).background(when { on && right -> Green; on -> Red; else -> Color.Gray.copy(alpha = 0.12f) }, CircleShape)
                                .clickable {
                                    val now = if (on) answer.replace(l, "") else Grading.letters.filter { it == l || answer.contains(it) }.joinToString("")
                                    draft = scan.copy(answers = (0 until quiz.questionCount).map { j -> if (j == i) now else scan.answers.getOrElse(j) { "" } })
                                }, contentAlignment = Alignment.Center) {
                                Text(Grading.display(l, quiz.language), fontWeight = if (right) FontWeight.Bold else FontWeight.Normal, color = if (on) Color.White else if (right) Green else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                        if (accepted.isEmpty()) Text("لا يُحتسب", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { TextButton({ confirmDelete = true }) { Text("حذف الورقة", color = Red) } }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("تُحذف هذه الورقة؟") },
        confirmButton = { TextButton({ store.deleteScan(scanId); confirmDelete = false; app.back() }) { Text("حذف", color = Red) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } })
}

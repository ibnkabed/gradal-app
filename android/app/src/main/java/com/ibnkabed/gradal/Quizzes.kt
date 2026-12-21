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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tests: make one (from a book, or with a ready key), review drafts, open a test, scan any sheet. */
@Composable
fun QuizListScreen(app: AppState) {
    val store = app.store
    store.version
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Title("الاختبارات") }
                FilledTonalButton({ app.open("scan") }, enabled = store.activeQuizzes.isNotEmpty()) { Icon(Icons.Filled.CameraAlt, null); Spacer(Modifier.width(6.dp)); Text("امسح") }
            }
        }
        item {
            Button({ app.open("new") }, Modifier.fillMaxWidth().height(52.dp)) { Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("اختبار جديد من كتاب", fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(8.dp))
            OutlinedButton({ app.open("manual") }, Modifier.fillMaxWidth()) { Icon(Icons.Filled.FormatListNumbered, null); Spacer(Modifier.width(8.dp)); Text("اختبار بمفتاح جاهز") }
            if (app.ai.linked.isEmpty()) Footer("لكتابة الأسئلة من كتاب اربط مزوّد ذكاء اصطناعي مجانيًا من «الإعدادات».")
        }
        if (store.drafts.isNotEmpty()) {
            item { Text("مسودات بانتظار مراجعتك", fontWeight = FontWeight.SemiBold) }
            items(store.drafts, key = { it.id }) { p ->
                ElevatedCard(Modifier.fillMaxWidth().clickable { app.open("draft/${p.id}") }) {
                    Column(Modifier.padding(14.dp)) { Text(p.request.name, fontWeight = FontWeight.Bold); Text(questionsWord(p.questions.size) + " — راجعها واعتمدها", fontSize = 12.sp, color = Orange) }
                }
            }
        }
        item { Text("اختباراتي", fontWeight = FontWeight.SemiBold) }
        if (store.activeQuizzes.isEmpty()) item { Footer("لا اختبارات بعد.") }
        items(store.activeQuizzes, key = { it.id }) { q ->
            val n = store.countedScans(q).size
            ElevatedCard(Modifier.fillMaxWidth().clickable { app.open("quiz/${q.id}") }) {
                Column(Modifier.padding(14.dp)) {
                    Text(q.name, fontWeight = FontWeight.Bold)
                    Footer("${q.date} · ${questionsWord(q.questionCount)} · " + if (n == 0) "لم يُمسح بعد" else sheetsWord(n))
                }
            }
        }
    }
}

/** One test: its papers to print, the scan button, the results, the analysis and the record sheet. */
@Composable
fun QuizDetailScreen(app: AppState, quizId: String) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val rows = store.countedScans(quiz).map { s -> val (e, p) = store.grade(s, quiz); Triple(s, store.displayName(s, quiz), e to p) }.sortedBy { it.second }
    val percents = rows.map { percentOf(it.third.first, it.third.second) }
    val classes = quiz.classIds.map { store.className(it) }.filter { it.isNotEmpty() }.joinToString("، ")

    fun open(item: PrintItem, share: Boolean) {
        problem = null; busy = item.id
        scope.launch {
            try {
                if (item.kind == "paper" || item.kind == "model") {
                    Printing.printHtml(context, store.paperHtml(quiz, item.kind == "model"), "${quiz.name} — ${item.title}")
                } else {
                    val file = withContext(Dispatchers.IO) { store.sheetFile(item, quiz) }
                    if (share) share(context, file, "application/pdf", item.title) else Printing.printPdf(context, file, "${quiz.name} — ${item.title}")
                }
            } catch (e: Exception) { problem = e.message }
            busy = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Bar(quiz.name, app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Button({ app.open("scan") }, Modifier.fillMaxWidth().height(56.dp)) { Icon(Icons.Filled.CameraAlt, null); Spacer(Modifier.width(8.dp)); Text("امسح الأوراق", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                Footer("رمز الاختبار ${quiz.code} · ${questionsWord(quiz.questionCount)} · $classes")
            }
            item {
                Panel {
                    Text("الأوراق", fontWeight = FontWeight.SemiBold)
                    store.printItems(quiz).forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ open(item, false) }, Modifier.weight(1f).testTag("print-${item.id}"), enabled = busy == null) {
                                Icon(Icons.Filled.Print, null); Spacer(Modifier.width(6.dp)); Text(item.title, Modifier.weight(1f))
                            }
                            if (busy == item.id) CircularProgressIndicator(Modifier.size(20.dp))
                            if (item.kind != "paper" && item.kind != "model") IconButton({ open(item, true) }, enabled = busy == null) { Icon(Icons.Filled.Share, "مشاركة PDF") }
                        }
                    }
                    problem?.let { Text(it, color = Red, fontSize = 12.sp) }
                    Footer("اختر الطابعة وعدد النسخ في نافذة الطباعة (A4، بلا تصغير)، أو احفظها PDF. وزر المشاركة يرسل الملف.")
                }
            }
            item {
                Panel {
                    Text("الإحصاءات", fontWeight = FontWeight.SemiBold)
                    Labeled("عدد الأوراق", "${rows.size}")
                    Labeled("المتوسط", "${Math.round(if (percents.isEmpty()) 0.0 else percents.average())}٪")
                    Labeled("الأعلى", "${Math.round(percents.maxOrNull() ?: 0.0)}٪")
                    Labeled("الأدنى", "${Math.round(percents.minOrNull() ?: 0.0)}٪")
                    TextButton({ app.open("analysis/${quiz.id}") }) { Text("تحليل الأسئلة") }
                    TextButton({ app.open("skills/${quiz.id}") }) { Text("المهارات التي تحتاج إلى تعزيز") }
                    TextButton({ app.open("next/${quiz.id}") }) { Text("الحصة القادمة") }
                }
            }
            item { Text("النتائج", fontWeight = FontWeight.SemiBold) }
            if (rows.isEmpty()) item { Footer("لم تُمسح أوراق بعد.") }
            items(rows, key = { it.first.id }) { (scan, name, g) ->
                ElevatedCard(Modifier.fillMaxWidth().clickable { app.open("review/${scan.id}/${quiz.id}") }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, color = if (store.resolvedStudent(scan, quiz) == null) Orange else MaterialTheme.colorScheme.onSurface)
                            Footer("${fmt(g.first)} من ${fmt(g.second)}")
                        }
                        Text("${Math.round(percentOf(g.first, g.second))}٪", fontWeight = FontWeight.Bold)
                    }
                }
            }
            item {
                Panel {
                    TextButton({ try { share(context, store.recordFile(quiz), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "السجل") } catch (e: Exception) { problem = "تعذّر إنشاء ملف السجل." } }) {
                        Icon(Icons.Filled.TableChart, null); Spacer(Modifier.width(6.dp)); Text("مشاركة السجل (Excel)")
                    }
                    if (rows.isNotEmpty()) TextButton({
                        scope.launch { try { share(context, withContext(Dispatchers.IO) { store.gradedPapersFile(quiz) }, "application/pdf", "الأوراق المصححة") } catch (e: Exception) { problem = "تعذّر إنشاء ملف الأوراق المصححة." } }
                    }) { Icon(Icons.Filled.Description, null); Spacer(Modifier.width(6.dp)); Text("الأوراق المصححة (PDF)") }
                    if (quiz.paperId != null) TextButton({ app.open("draft/${quiz.paperId}") }) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(6.dp)); Text("عدّل الأسئلة") }
                    else TextButton({ app.open("manual/${quiz.id}") }) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(6.dp)); Text("عدّل المفتاح") }
                    TextButton({ confirmDelete = true }) { Text("احذف الاختبار", color = Red) }
                    Footer("السجل ملف Excel فيه ورقة لكل فصل ودرجة كل طالب في كل سؤال.")
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("يُحذف «${quiz.name}» ونتائجه؟") },
        confirmButton = { TextButton({ store.deleteQuiz(quiz.id); confirmDelete = false; app.back() }) { Text("احذف", color = Red) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } })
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
    var pickBook by remember { mutableStateOf(false) }
    val book = store.books.firstOrNull { it.id == bookId }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        try { val b = store.addBook(uri, displayName(context, uri, "كتاب")); bookId = b.id; pageFrom = 1; pageTo = minOf(b.pages, 10) } catch (e: Exception) { error = e.message }
    }
    val ordinals = listOf("الأول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن", "التاسع", "العاشر")

    fun start() {
        val b = book ?: return
        val req = PaperRequest(name.trim(), subject, grade, language, classIds, b.id, pageFrom, pageTo, parts.filter { it.kind == Kind.MCQ }.sumOf { it.count },
            parts.filter { it.kind == Kind.TF }.sumOf { it.count }, notes, parts.toList())
        error = null; lines = emptyList()
        try { ExamMaker.validate(req, b.pages) } catch (e: Exception) { error = e.message; return }
        running = true
        scope.launch {
            try {
                val (qs, providers) = ExamMaker.write(req, store.bookFile(b.id), app.ai) { line -> lines = lines + line }
                val paper = Paper(createdAt = stamp(), request = req, questions = ExamMaker.assign(qs, req.parts), providers = providers)
                store.saveDraft(paper)
                app.replaceTop("draft/${paper.id}")
            } catch (e: Exception) { error = e.message }
            running = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Bar("اختبار من كتاب", { if (!running) app.back() }) {
            TextButton(::start, enabled = !running && app.ai.linked.isNotEmpty() && book != null) { Text("اكتب الأسئلة", fontWeight = FontWeight.Bold) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (app.ai.linked.isEmpty()) item { Text("اربط مزوّد ذكاء اصطناعي أولًا من «الإعدادات»: Gemini مجاني ويكفي.", color = Orange) }
            item {
                Panel {
                    Text("الاختبار", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(name, { name = it }, label = { Text("اسم الاختبار (مثال: اختبار الفترة الأولى)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(subject, { subject = it }, label = { Text("المادة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(grade, { grade = it }, label = { Text("الصف") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("لغة الأسئلة")
                    Segmented(listOf("ar" to "العربية", "en" to "English"), language) { language = it; if (!partsEdited) { parts.clear(); parts.addAll(PaperSection.defaults(it)) } }
                }
            }
            item {
                Panel {
                    Text("الكتاب", fontWeight = FontWeight.SemiBold)
                    Box {
                        OutlinedButton({ pickBook = true }, Modifier.fillMaxWidth()) { Text("الكتاب: " + (book?.name ?: "اختر")) }
                        DropdownMenu(pickBook, { pickBook = false }) { store.books.forEach { b -> DropdownMenuItem({ Text(b.name) }, { bookId = b.id; pageFrom = 1; pageTo = minOf(b.pages, 10); pickBook = false }) } }
                    }
                    TextButton({ pick.launch(arrayOf("application/pdf")) }) { Icon(Icons.Filled.NoteAdd, null); Spacer(Modifier.width(6.dp)); Text("أضف كتاب PDF") }
                    if (book != null) {
                        Stepper("من صفحة $pageFrom", pageFrom, 1..maxOf(book.pages, 1)) { pageFrom = it }
                        Stepper("إلى صفحة $pageTo", pageTo, 1..maxOf(book.pages, 1)) { pageTo = it }
                        Footer("في الكتاب ${pagesWord(book.pages)}. أرقام الصفحات كما في الملف نفسه، وثلاثون صفحة على الأكثر.")
                    }
                }
            }
            item {
                Panel {
                    Text("الأقسام: " + questionsWord(parts.sumOf { it.count }), fontWeight = FontWeight.SemiBold)
                    parts.forEachIndexed { i, part ->
                        Column(Modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(part.name, { parts[i] = part.copy(name = it); partsEdited = true }, label = { Text("اسم القسم") }, singleLine = true, modifier = Modifier.weight(1f))
                                IconButton({ parts.removeAt(i); partsEdited = true }) { Icon(Icons.Filled.DeleteOutline, "احذف القسم") }
                            }
                            Segmented(listOf(Kind.MCQ.id to "اختيار من متعدد", Kind.TF.id to "صح أو خطأ"), part.kind.id) { parts[i] = part.copy(kind = Kind.of(it)); partsEdited = true }
                            Stepper("عدد الأسئلة: ${part.count}", part.count, 1..60) { parts[i] = part.copy(count = it); partsEdited = true }
                        }
                    }
                    TextButton({ parts += PaperSection(name = if (language == "ar") "السؤال ${ordinals.getOrElse(parts.size) { (parts.size + 1).toString() }}" else "Part ${parts.size + 1}", kind = Kind.MCQ, count = 5); partsEdited = true }) {
                        Icon(Icons.Filled.Add, null); Text("أضف قسمًا")
                    }
                    Footer("سمِّ كل قسم كما تريده في الورقة، واختر نوعه وعدد أسئلته. والمجموع من ${SheetGeometry.MIN_QUESTIONS} إلى ${SheetGeometry.MAX_QUESTIONS}.")
                }
            }
            item { Panel { Text("الفصول", fontWeight = FontWeight.SemiBold); ClassPicker(app, classIds) { classIds = it } } }
            item { Panel { OutlinedTextField(notes, { notes = it }, label = { Text("ملاحظة للكاتب (اختياري)") }, placeholder = { Text("مثال: ركّز على المفاهيم لا على الأرقام") }, modifier = Modifier.fillMaxWidth()) } }
            if (running || lines.isNotEmpty() || error != null) item {
                Panel { lines.forEach { Text(it, fontSize = 14.sp) }; if (running) LinearProgressIndicator(Modifier.fillMaxWidth()); error?.let { Text(it, color = Red) } }
            }
        }
    }
}

/** The draft (or an approved test's questions): edit, then approve to make the test and its papers. */
@Composable
fun PaperReviewScreen(app: AppState, paperId: String) {
    val store = app.store
    var paper by remember { mutableStateOf(store.paper(paperId)) }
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
            item {
                Panel {
                    OutlinedTextField(p.request.name, { paper = p.copy(request = p.request.copy(name = it)) }, label = { Text("اسم الاختبار") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.request.subject, { paper = p.copy(request = p.request.copy(subject = it)) }, label = { Text("المادة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.request.grade, { paper = p.copy(request = p.request.copy(grade = it)) }, label = { Text("الصف") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Footer("عدّل ما تشاء، ثم اعتمد الاختبار لتُجهَّز أوراقه. والمهارة وسبب الخطأ لك وحدك، ولا يُطبعان.")
                }
            }
            item { Panel { Text("الفصول", fontWeight = FontWeight.SemiBold); ClassPicker(app, p.request.classIds) { paper = p.copy(request = p.request.copy(classIds = it)) } } }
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
                                label = { Text("البديل") }, singleLine = true, modifier = Modifier.weight(1f))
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
            item { Panel { Text("الفصول", fontWeight = FontWeight.SemiBold); ClassPicker(app, classIds) { classIds = it } } }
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
    val graded = remember(scan, store.version) { if (store.imageFile(scanId).exists()) GradedPage.image(store.gradedPage(scan, quiz), store.bubbleRadiusMm) else null }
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
                    Labeled("الرقم المقروء", scan.gradalId.ifEmpty { "—" })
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

package com.ibnkabed.gradal

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

// «المهارات التي تحتاج إلى تعزيز» and «الحصة القادمة», like ios/Gradal/Views/SkillsView.swift and NextLessonView.swift.

/** A class in a route: "all" stands for every class of the test (""). */
fun classPart(classId: String) = classId.ifEmpty { "all" }
fun classOf(part: String?) = if (part == null || part == "all") "" else part

@Composable
private fun SkillClassPicker(app: AppState, quiz: Quiz, classId: String, onChange: (String) -> Unit) {
    val classes = quiz.classIds.filter { app.store.className(it).isNotEmpty() }
    if (quiz.classIds.size < 2) return
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text("الفصل: " + if (classId.isEmpty()) "كل الفصول" else app.store.className(classId)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("كل الفصول") }, { open = false; onChange("") })
            classes.forEach { id -> DropdownMenuItem({ Text(app.store.className(id)) }, { open = false; onChange(id) }) }
        }
    }
}

/** Why there is nothing to show yet. */
@Composable
fun SkillsEmpty(quiz: Quiz, noPapers: Boolean) = Footer(when {
    noPapers -> "لم تُمسح أوراق بعد."
    quiz.paperId == null -> "لا مهارات لهذا الاختبار بعد. وزّع أسئلته على المهارات من «عدّل المفتاح»."
    else -> "لا مهارات لهذا الاختبار بعد. اكتب مهارة كل سؤال من «عدّل الأسئلة»."
})

@Composable
private fun SkillLine(name: String, percent: Int, basis: String, blank: Int, early: Boolean) {
    val color = if (percent < SkillRules.PASS_PERCENT) Red else if (percent < 80) Orange else Green
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row { Text(name, Modifier.weight(1f), fontWeight = FontWeight.Bold); Text("$percent٪", fontWeight = FontWeight.Bold, color = color) }
        LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth(), color = color)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Footer(basis + if (blank > 0) " · فارغ $blank" else "")
            if (early) Text("مؤشر أولي", fontSize = 13.sp, color = Orange)
        }
    }
}

@Composable
private fun SharePicker(share: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ضعف عام إذا ضعف", Modifier.weight(1f))
        Box {
            TextButton({ open = true }) { Text("$share٪ من الطلاب"); Icon(Icons.Filled.ExpandMore, null) }
            DropdownMenu(open, { open = false }) { InterventionConfig.CLASS_SHARES.forEach { n -> DropdownMenuItem({ Text("$n٪ من الطلاب") }, { open = false; onChange(n) }) } }
        }
    }
}

/** «أولوية المتابعة»: the students of a class who need the teacher first, and why (Intervention.kt). */
@Composable
fun PriorityScreen(app: AppState, classId: String) {
    val store = app.store
    val version = store.version
    val report = remember(classId, version) { store.priorities(classId) }
    var showSteady by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Bar("أولوية المتابعة", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    Labeled("الفصل", store.className(classId))
                    Labeled("الاختبارات المصححة", "${report.tests}")
                    Footer(if (report.enoughTests) "الترتيب حساب ثابت في جوالك بلا ذكاء اصطناعي: تكرار ضعف المهارة نفسها، وانخفاض الدرجات، والمتوسط، والاختبارات التي لم يُسلّمها، وتذبذب الدرجات. ولكل سبب حد أعلى فلا يطغى على غيره."
                        else "البيانات لا تكفي للترتيب بعد: يلزم اختباران مصححان على الأقل لهذا الفصل.")
                }
            }
            if (!report.enoughTests) return@LazyColumn
            if (report.ranked.isEmpty()) item { Panel { Footer("لا أحد تظهر عنده علامة تستدعي المتابعة.") } }
            else {
                item { Text("ابدأ بهم", fontWeight = FontWeight.SemiBold) }
                itemsIndexed(report.ranked, key = { _, s -> s.id }) { i, s ->
                    Panel {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(s.name, fontWeight = FontWeight.Bold)
                                s.reasons.forEach { Text("• $it", Modifier.fillMaxWidth(), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
            }
            if (report.unranked.isNotEmpty()) item {
                Panel {
                    Text("بيانات غير كافية", fontWeight = FontWeight.SemiBold)
                    report.unranked.forEach { Labeled(it.name, it.why) }
                    Footer("لا يُرتَّب الطالب بأقل من ورقتين.")
                }
            }
            if (report.steady.isNotEmpty()) item {
                Panel {
                    TextButton({ showSteady = !showSteady }) { Text("لا علامات مقلقة: ${studentsWord(report.steady.size)}"); Icon(if (showSteady) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null) }
                    if (showSteady) Footer(report.steady.joinToString("، ") { it.name })
                }
            }
        }
    }
}

/** Each skill over the scanned papers, by fixed code (Skills.kt). */
@Composable
fun SkillsScreen(app: AppState, quizId: String, classId: String) {
    val store = app.store
    store.version
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    val data = store.skillPapers(quiz, classId)
    val items = store.skillItems(quiz)
    val results = SkillRules.results(items, data.papers)
    val unnamed = items.count { it.key.isNotEmpty() && SkillRules.key(it.skill).isEmpty() }
    var view by remember { mutableStateOf("skill") }
    var showMissing by remember { mutableStateOf(false) }
    val share = store.settings.classShare
    // the class's weaknesses, then the students' own, then the rest, each weakest first
    val parts = listOf(
        "ضعف عام: أعد شرحها للفصل كله" to results.filter { InterventionRules.classWide(it, share) },
        "متابعة فردية" to results.filter { it.below.isNotEmpty() && !InterventionRules.classWide(it, share) },
        "لا تحتاج إلى تعزيز" to results.filter { it.below.isEmpty() })

    Column(Modifier.fillMaxSize()) {
        Bar("المهارات التي تحتاج إلى تعزيز", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    SkillClassPicker(app, quiz, classId) { app.replaceTop("skills/$quizId/${classPart(it)}") }
                    Labeled("سُلّم", "${data.roster - data.missing.size} من ${data.roster}")
                    if (data.missing.isNotEmpty()) {
                        TextButton({ showMissing = !showMissing }) { Text("لم يُسلّم: ${studentsWord(data.missing.size)}"); Icon(if (showMissing) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null) }
                        if (showMissing) Footer(data.missing.joinToString("، "))
                    }
                    if (results.isNotEmpty()) Segmented(listOf("skill" to "حسب المهارة", "student" to "حسب الطالب"), view) { view = it }
                    if (results.isNotEmpty() && view == "skill") SharePicker(share) { store.setClassShare(it) }
                    Footer("من لم يُسلّم ورقة لا يدخل في النسب. والسؤال المتروك فارغًا لا يُعدّ صحيحًا، ويظهر عدده وحده." +
                        if (unnamed > 0 && results.isNotEmpty()) " وخارج الحساب ${questionsWord(unnamed)} بلا مهارة." else "" +
                        if (results.isNotEmpty() && view == "skill") "\nويُحسب الطالب مرة واحدة في المهارة مهما تكرر خطؤه، ولا يكون الضعف عامًا بأقل من ${InterventionConfig.CLASS_MIN_STUDENTS} طلاب." else "")
                }
            }
            if (results.isEmpty()) item { Panel { SkillsEmpty(quiz, data.papers.isEmpty()) } }
            else if (view == "student") items(data.papers, key = { it.id }) { paper ->
                Panel {
                    Text(paper.name, fontWeight = FontWeight.SemiBold)
                    results.mapNotNull { r -> r.students.firstOrNull { it.id == paper.id }?.let { r to it } }.sortedBy { it.second.percent }.forEach { (r, s) ->
                        SkillLine(r.skill, s.percent, "${s.right} من ${s.questions}", s.blank, r.early)
                    }
                }
            } else for ((title, list) in parts) {
              if (list.isEmpty()) continue
              item(key = title) { Text(title, fontWeight = FontWeight.SemiBold) }
              items(list, key = { it.skill }) { r ->
                Panel {
                    SkillLine(r.skill, r.percent, "مبني على " + questionsWord(r.questions), r.blank, r.early)
                    r.below.forEach { s -> Labeled(s.name, "${s.right} من ${s.questions}" + if (s.blank > 0) " · فارغ ${s.blank}" else "") }
                    Footer(if (r.below.isEmpty()) "لا أحد دون ${SkillRules.PASS_PERCENT}٪" else "دون ${SkillRules.PASS_PERCENT}٪: " + studentsWord(r.below.size) + " من ${r.students.size}")
                }
              }
            }
            if (results.isNotEmpty()) item {
                Button({ app.open("next/$quizId/${classPart(classId)}") }, Modifier.fillMaxWidth()) { Icon(Icons.Filled.Groups, null); Spacer(Modifier.width(8.dp)); Text("الحصة القادمة") }
                (classId.ifEmpty { quiz.classIds.singleOrNull() ?: "" }).let { id ->
                    if (id.isNotEmpty()) OutlinedButton({ app.open("priority/$id") }, Modifier.fillMaxWidth()) { Icon(Icons.Filled.FormatListNumbered, null); Spacer(Modifier.width(8.dp)); Text("أولوية المتابعة") }
                }
            }
        }
    }
}

/** The groups to work with next lesson, by weak skill and by repeated mistake. */
@Composable
fun NextLessonScreen(app: AppState, quizId: String, classId: String) {
    val store = app.store
    store.version
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    val papers = store.skillPapers(quiz, classId).papers
    val items = store.skillItems(quiz)
    val groups = SkillRules.groups(items, papers, store.settings.classShare)
    val named = items.any { SkillRules.key(it.skill).isNotEmpty() }

    Column(Modifier.fillMaxSize()) {
        Bar("الحصة القادمة", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                SkillClassPicker(app, quiz, classId) { app.replaceTop("next/$quizId/${classPart(it)}") }
                Footer("تجمع المجموعة من هم دون ${SkillRules.PASS_PERCENT}٪ في مهارة، أو من كرروا الخطأ نفسه في سؤالين أو أكثر. وقد يكون الطالب في أكثر من مجموعة." +
                    if (app.ai.linked.isEmpty()) "\nولكتابة نشاط المجموعة اربط مزوّد ذكاء اصطناعي من «الإعدادات»." else "")
            }
            if (groups.isEmpty()) item { Panel { if (papers.isEmpty() || !named) SkillsEmpty(quiz, papers.isEmpty()) else Footer("لا مجموعات تحتاج إلى تعزيز.") } }
            for ((title, part) in listOf("إعادة شرح للفصل كله" to groups.filter { it.classWide },
                "متابعة فردية حسب المهارة" to groups.filter { it.mistake.isEmpty() && !it.classWide }, "حسب الخطأ المتكرر" to groups.filter { it.mistake.isNotEmpty() })) {
                if (part.isEmpty()) continue
                item(key = title) { Text(title, fontWeight = FontWeight.SemiBold) }
                items(part, key = { it.id }) { g ->
                    ElevatedCard(Modifier.fillMaxWidth().clickable { app.open("lesson/$quizId/${classPart(classId)}/${g.id}") }) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(Formula.shown(g.mistake.ifEmpty { g.skill }), fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Footer(studentsWord(g.students.size) + " · " + questionsWord(g.questions))
                                if (g.early) Text("مؤشر أولي", fontSize = 13.sp, color = Orange)
                                if (store.lesson(Lesson.id(quizId, classId, g.id)) != null) Text("النشاط جاهز", fontSize = 13.sp, color = Green)
                            }
                            Text(g.students.joinToString("، ") { it.name }, fontSize = 13.sp, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

fun shareText(context: Context, text: String, title: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title))

/** One group: its students, and on request its activity, two exercises and follow-up quiz, to edit, share and print. */
@Composable
fun LessonScreen(app: AppState, quizId: String, classId: String, groupKey: String) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val quiz = store.quiz(quizId) ?: run { Column { Bar("", app::back); Footer("حُذف هذا الاختبار.") }; return }
    val group = SkillRules.groups(store.skillItems(quiz), store.skillPapers(quiz, classId).papers).firstOrNull { it.id == groupKey }
        ?: run { Column { Bar("", app::back); Footer("لم تعد هذه المجموعة تحتاج إلى تعزيز.") }; return }
    val id = Lesson.id(quizId, classId, groupKey)
    val writing = id in app.writingLessons
    var lesson by remember(id, store.lesson(id)?.createdAt) { mutableStateOf(store.lesson(id)) }    // a new writing replaces what is shown, an edit does not
    var copy by remember { mutableStateOf("students") }
    var problem by remember { mutableStateOf<String?>(null) }
    var showNames by remember { mutableStateOf(false) }

    fun keep() { lesson?.let { if (id !in app.writingLessons && store.quiz(quizId) != null && store.lesson(id) != it) store.saveLesson(it) } }
    fun write() {
        problem = null; keep()
        app.writingLessons += id
        app.scope.launch {
            try { val made = LessonMaker.make(group, quiz, classId, app.ai); if (store.quiz(quizId) != null) store.saveLesson(made) }
            catch (e: Exception) { problem = e.message }
            finally { app.writingLessons -= id }
        }
    }

    // edits are kept when the teacher leaves the screen or the app
    val owner = LocalLifecycleOwner.current
    val keepNow by rememberUpdatedState(::keep)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) keepNow() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); keepNow() }
    }

    val letters = if (quiz.isArabic) Grading.arabicLetters else Grading.letters
    val wide = Modifier.fillMaxWidth()
    Column(Modifier.fillMaxSize()) {
        Bar(if (group.mistake.isEmpty()) group.skill else "خطأ متكرر", app::back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    if (group.skill.isNotEmpty()) { Footer("المهارة"); Text(Formula.shown(group.skill), fontWeight = FontWeight.SemiBold) }
                    if (group.mistake.isNotEmpty()) { Footer("الخطأ المتكرر"); Text(Formula.shown(group.mistake), fontWeight = FontWeight.SemiBold) }
                    TextButton({ showNames = !showNames }) { Text("المجموعة: ${studentsWord(group.students.size)}"); Icon(if (showNames) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null) }
                    if (showNames) group.students.forEach { Text(it.name) }
                }
            }
            item {
                Panel {
                    if (writing) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(10.dp)); Text("أكتب النشاط والتمارين…") }
                    else Button(::write, wide, enabled = app.ai.linked.isNotEmpty()) { Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text(if (lesson == null) "اكتب نشاط المجموعة" else "اكتب نشاطًا آخر بدلًا منه") }
                    problem?.let { Text(it, color = Red, fontSize = 13.sp) }
                    Footer(if (app.ai.linked.isEmpty()) "اربط مزوّد ذكاء اصطناعي من «الإعدادات» لكتابة النشاط."
                        else "يُرسل إلى مزوّدك المهارة والخطأ وعدد المجموعة والصف والمادة فقط، بلا أسماء ولا أرقام ولا إجابات. وراجع ما يُكتب قبل استعماله.")
                }
            }
            val l = lesson
            if (l != null && !writing) {
                item {
                    Panel {
                        Text("نشاط ${LessonRules.MINUTES} دقائق", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(l.activity, { lesson = l.copy(activity = it) }, label = { Text("النشاط") }, modifier = wide)
                    }
                }
                item {
                    Panel {
                        Text("التمارين", fontWeight = FontWeight.SemiBold)
                        l.exercises.forEachIndexed { i, e ->
                            fun set(x: LessonExercise) { lesson = l.copy(exercises = l.exercises.toMutableList().also { it[i] = x }) }
                            OutlinedTextField(e.text, { set(e.copy(text = it)) }, label = { Text("التمرين ${i + 1}") }, modifier = wide)
                            OutlinedTextField(e.answer, { set(e.copy(answer = it)) }, label = { Text("الإجابة") }, textStyle = formulaStyle(e.answer), modifier = wide)
                        }
                    }
                }
                item { Text("اختبار المتابعة", fontWeight = FontWeight.SemiBold) }
                items(l.quiz.indices.toList(), key = { l.quiz[it].id }) { i ->
                    val q = l.quiz[i]
                    fun set(x: Question) { lesson = l.copy(quiz = l.quiz.toMutableList().also { it[i] = x }) }
                    Panel {
                        OutlinedTextField(q.text, { set(q.copy(text = it)) }, label = { Text("السؤال ${i + 1}") }, modifier = wide)
                        q.options.forEachIndexed { k, o ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton({ set(q.copy(answer = k)) }) { Icon(if (q.answer == k) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (q.answer == k) Green else MaterialTheme.colorScheme.onSurfaceVariant) }
                                Text(letters[minOf(k, 3)] + ")")
                                OutlinedTextField(o, { v -> set(q.copy(options = q.options.toMutableList().also { it[k] = v })) }, label = { Text("البديل") }, textStyle = formulaStyle(o), singleLine = true, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                item {
                    Panel {
                        val teacher = copy == "teacher"
                        Segmented(listOf("students" to "ورقة الطلاب", "teacher" to "نسخة المعلم"), copy) { copy = it }
                        TextButton({ keep(); Printing.printHtml(context, store.lessonHtml(l, quiz, teacher), LessonRules.title(l, quiz.language)) }) { Icon(Icons.Filled.Print, null); Spacer(Modifier.width(6.dp)); Text("اطبع أو احفظ PDF") }
                        TextButton({ keep(); shareText(context, LessonRules.text(l, quiz.language, teacher).let { if (quiz.isArabic) Formula.shown(it) else it }, "مشاركة النص") }) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text("مشاركة النص") }
                        Footer("ورقة الطلاب فيها التمارين والاختبار بلا إجابات، ونسخة المعلم تضيف النشاط والإجابات.")
                    }
                }
            }
        }
    }
}

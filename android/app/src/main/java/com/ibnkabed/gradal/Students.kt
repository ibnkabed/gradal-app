package com.ibnkabed.gradal

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The class lists, and who needs the teacher first. */
@Composable
fun StudentsScreen(app: AppState) {
    val store = app.store
    val version = store.version
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmYear by remember { mutableStateOf(false) }
    if (adding) { AddStudentsScreen(app) { adding = false }; return }
    val classes = store.activeClasses
    // the first three over all the classes, the strongest signals first
    val first = remember(version) { classes.flatMap { c -> store.priorities(c.id).ranked.take(3).map { it to c.id } }.sortedByDescending { it.first.score }.take(3) }
    Column(Modifier.fillMaxSize()) {
        Title("الطلاب") {
            IconButton({ adding = true }) { Icon(Icons.Filled.Add, "إضافة") }
            if (classes.isNotEmpty()) Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "المزيد") }
                DropdownMenu(menu, { menu = false }) { DropdownMenuItem({ Text("ابدأ سنة دراسية جديدة", color = Red) }, { menu = false; confirmYear = true }) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (classes.isEmpty()) item { EmptyPage(Icons.Filled.Groups, "لا فصول بعد", "اضغط + لتستورد قائمة نور أو تلصق الأسماء.") }
            if (first.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CardTitle("الأولى بالمتابعة")
                    Card { first.forEachIndexed { i, (s, id) ->
                        if (i > 0) CardLine()
                        CardRow(s.name, s.reasons.firstOrNull() ?: "", onClick = { app.open("priority/$id") }) { Pill(listOf("أولًا", "ثانيًا", "ثالثًا")[i], if (i == 0) Tone.BAD else Tone.WAIT) }
                    } }
                }
            }
            if (classes.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CardTitle("الفصول")
                    Card { classes.forEachIndexed { i, c -> if (i > 0) CardLine(); CardRow(c.name, studentsWord(store.studentsInClass(c.id).size), onClick = { app.open("class/${c.id}") }) { Forward() } } }
                }
            }
        }
    }
    if (confirmYear) AlertDialog(onDismissRequest = { confirmYear = false }, title = { Text("تُنقل كل الفصول الحالية إلى الأرشيف لتبدأ سنة جديدة؟") }, text = { Text("تبقى الأسماء في نتائج الاختبارات القديمة.") },
        confirmButton = { TextButton({ store.startNewYear(); confirmYear = false }) { Text("ابدأ سنة جديدة", color = Red) } },
        dismissButton = { TextButton({ confirmYear = false }) { Text("إلغاء") } })
}

/** One class: its students and their numbers. */
@Composable
fun ClassScreen(app: AppState, classId: String) {
    val store = app.store
    store.version
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val list = store.studentsInClass(classId)
    Column(Modifier.fillMaxSize()) {
        Bar(store.className(classId), app::back) {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "المزيد") }
                DropdownMenu(menu, { menu = false }) { DropdownMenuItem({ Text("انقل الفصل إلى الأرشيف", color = Red) }, { menu = false; confirm = true }) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Card { CardRow("أولوية المتابعة", "من يحتاج إليك أولًا، ولماذا", onClick = { app.open("priority/$classId") }) { Forward() } }
                CardTitle(studentsWord(list.size)); Spacer(Modifier.height(10.dp))
            }
            cardRows(list, { it.id }) { CardRow(it.name, lead = it.gradalId) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("يُنقل الفصل وطلابه إلى الأرشيف، وتبقى نتائجه القديمة؟") },
        confirmButton = { TextButton({ store.archiveClass(classId); confirm = false; app.back() }) { Text("انقل إلى الأرشيف", color = Red) } },
        dismissButton = { TextButton({ confirm = false }) { Text("إلغاء") } })
}

/** A class from Noor's Excel or PDF export or pasted names, or one student; each gets a 3-digit number printed on his sheet. */
@Composable
private fun AddStudentsScreen(app: AppState, close: () -> Unit) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var className by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(adding, pasting) { if (!adding && !pasting) { focus.clearFocus(); keyboard?.hide() } }   // the keyboard leaves with the dialog

    fun run(action: () -> List<RosterSummary>) {
        try {
            val summary = action()
            failed = false
            message = if (summary.isEmpty()) null else summary.joinToString(" · ") { "${it.name}: ${studentsWord(it.count)}" + if (it.added > 0) "، الجدد ${it.added}" else "" }
        } catch (e: Exception) { failed = true; message = e.message }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val data = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (data == null) { failed = true; message = "تعذّرت قراءة الملف"; return@rememberLauncherForActivityResult }
        if (data.size > 5 && String(data, 0, 5) == "%PDF-") {
            reading = true
            scope.launch {
                try { val s = store.importStudentsPdf(data, className, app.ai); run { s } } catch (e: Exception) { failed = true; message = e.message }
                reading = false
            }
        } else run { store.importStudents(data, displayName(context, uri, "list"), className) }
    }

    BackHandler { if (!reading) close() }
    Column(Modifier.fillMaxSize()) {
        Bar("إضافة طلاب", { if (!reading) close() })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { WayRow(Icons.Filled.Download, "ملف نور", "قائمة الطلاب ملف Excel أو PDF، ويعرف Gradal الفصول وحده") { if (!reading) pick.launch(arrayOf("*/*")) } }
            item { WayRow(Icons.Filled.ContentPaste, "الصق الأسماء", "اسم في كل سطر") { pasting = true } }
            item { WayRow(Icons.Filled.PersonAdd, "طالب واحد", "إلى فصل موجود أو جديد") { adding = true } }
            item { Field(className, "اسم الفصل، إن لم يكن في الملف") { className = it } }
            if (reading) item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("أقرأ الملف…") } }
            message?.let { item { Text(it, color = if (failed) Red else Green) } }
            item { Footer("لكل طالب رقم من ثلاث خانات يُطبع في ورقته: الأولى رقم الفصل، والباقيتان ترتيبه. والفصول تسعة على الأكثر في السنة. وملف PDF يقرؤه الذكاء الاصطناعي إن رُبط.") }
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var classId by remember { mutableStateOf(store.activeClasses.firstOrNull()?.id ?: "") }
        var newClass by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("أضف طالبًا") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم الطالب") }, singleLine = true)
                store.activeClasses.forEach { c -> Row(Modifier.clickable { classId = c.id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(classId == c.id, { classId = c.id }); Text(c.name) } }
                Row(Modifier.clickable { classId = "" }, verticalAlignment = Alignment.CenterVertically) { RadioButton(classId.isEmpty(), { classId = "" }); Text("فصل جديد") }
                if (classId.isEmpty()) OutlinedTextField(newClass, { newClass = it }, label = { Text("اسم الفصل الجديد") }, singleLine = true)
                error?.let { Text(it, color = Red) }
            }
        }, confirmButton = {
            TextButton({
                try { val s = store.addStudent(name, if (classId.isEmpty()) newClass else store.className(classId)); failed = false; message = "أُضيف ${s.name} برقم ${s.gradalId}"; adding = false }
                catch (e: Exception) { error = e.message }
            }, enabled = name.isNotBlank()) { Text("أضف") }
        }, dismissButton = { TextButton({ adding = false }) { Text("إلغاء") } })
    }

    if (pasting) {
        var cname by remember { mutableStateOf(className) }
        var text by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { pasting = false }, title = { Text("الصق الأسماء") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(cname, { cname = it }, label = { Text("اسم الفصل") }, singleLine = true)
                OutlinedTextField(text, { text = it }, label = { Text("الأسماء، اسم في كل سطر") }, minLines = 6, modifier = Modifier.heightIn(max = 300.dp))
            }
        }, confirmButton = { TextButton({ run { store.pasteStudents(text, cname) }; pasting = false }, enabled = text.isNotBlank()) { Text("أضف") } },
            dismissButton = { TextButton({ pasting = false }) { Text("إلغاء") } })
    }
}

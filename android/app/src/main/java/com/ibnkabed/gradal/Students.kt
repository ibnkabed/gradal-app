package com.ibnkabed.gradal

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

/** Class lists: imported from Noor's Excel or PDF export, pasted, or one by one; each student with a 3-digit ID printed on his sheet. */
@Composable
fun StudentsScreen(app: AppState) {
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
    var confirmYear by remember { mutableStateOf(false) }
    var archiveId by remember { mutableStateOf<String?>(null) }
    val open = remember { mutableStateMapOf<String, Boolean>() }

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

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Title("الطلاب") }
        item {
            Panel {
                Text("إضافة فصل", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(className, { className = it }, label = { Text("اسم الفصل (إن لم يكن في الملف)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton({ pick.launch(arrayOf("*/*")) }, enabled = !reading) { Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp)); Text("استورد ملف Excel أو PDF من نور") }
                TextButton({ pasting = true }) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("الصق الأسماء") }
                TextButton({ adding = true }) { Icon(Icons.Filled.PersonAdd, null); Spacer(Modifier.width(6.dp)); Text("أضف طالبًا") }
                if (reading) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("أقرأ الملف…") }
                message?.let { Text(it, color = if (failed) Red else Green) }
                Footer("صدّر قائمة الطلاب من نور ملف Excel أو PDF، ثم اختره هنا: يعرف Gradal الفصول ويعطي كل طالب رقمه وحده. وملف PDF يقرؤه الذكاء الاصطناعي إن رُبط. ولكل طالب رقم من ثلاث خانات يُطبع مظللًا في ورقته: الأولى رقم الفصل، والباقيتان ترتيبه. والفصول تسعة على الأكثر في السنة.")
            }
        }
        items(store.activeClasses, key = { it.id }) { cls ->
            val list = store.studentsInClass(cls.id)
            Panel {
                Row(Modifier.fillMaxWidth().clickable { open[cls.id] = !(open[cls.id] ?: false) }, verticalAlignment = Alignment.CenterVertically) {
                    Text(cls.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(studentsWord(list.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(if (open[cls.id] == true) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                }
                TextButton({ app.open("priority/${cls.id}") }) { Icon(Icons.Filled.FormatListNumbered, null); Spacer(Modifier.width(6.dp)); Text("أولوية المتابعة") }
                if (open[cls.id] == true) {
                    list.forEach { s -> Row { Text(s.gradalId, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(10.dp)); Text(s.name) } }
                    TextButton({ archiveId = cls.id }) { Text("انقل الفصل إلى الأرشيف", color = Red) }
                }
            }
        }
        if (store.activeClasses.isNotEmpty()) item {
            Panel {
                TextButton({ confirmYear = true }) { Text("ابدأ سنة دراسية جديدة", color = Red) }
                Footer("تُنقل الفصول الحالية وطلابها إلى الأرشيف، وتبقى أسماؤهم في نتائج الاختبارات القديمة. ثم تستورد قوائم السنة الجديدة.")
            }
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

    if (confirmYear) AlertDialog(onDismissRequest = { confirmYear = false }, title = { Text("تُنقل كل الفصول الحالية إلى الأرشيف لتبدأ سنة جديدة؟") },
        confirmButton = { TextButton({ store.startNewYear(); confirmYear = false }) { Text("ابدأ سنة جديدة", color = Red) } },
        dismissButton = { TextButton({ confirmYear = false }) { Text("إلغاء") } })

    archiveId?.let { id ->
        AlertDialog(onDismissRequest = { archiveId = null }, title = { Text("يُنقل الفصل وطلابه إلى الأرشيف، وتبقى نتائجه القديمة؟") },
            confirmButton = { TextButton({ run { store.archiveClass(id); emptyList() }; archiveId = null }) { Text("انقل إلى الأرشيف", color = Red) } },
            dismissButton = { TextButton({ archiveId = null }) { Text("إلغاء") } })
    }
}

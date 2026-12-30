package com.ibnkabed.gradal

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

/** Everything the screens share, and the screen stack above the tabs. */
class AppState(val store: Store, val ai: Ai) {
    val stack = mutableStateListOf<String>()
    /** Outlives the screens: a lesson being written is kept when the teacher leaves its screen. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val writingLessons = mutableStateListOf<String>()
    /** The percent of a book being added, or null. */
    var adding by mutableStateOf<Int?>(null)
    /** A backup is being written or restored: the books in it are large. */
    var savingBackup by mutableStateOf(false)
    /** The part of each test's page last open. */
    val quizPart = HashMap<String, String>()
    fun open(route: String) { stack += route }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) }
    fun replaceTop(route: String) { back(); open(route) }
}

class GradalApp : android.app.Application() {
    lateinit var state: AppState
    override fun onCreate() { super.onCreate(); state = AppState(Store(this), AIClient(this)) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = (application as GradalApp).state
        setContent { GradalTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { Root(app) } } }
    }
}

@Composable
fun Root(app: AppState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val top = app.stack.lastOrNull()
    app.store.notice?.let { AlertDialog(onDismissRequest = { app.store.notice = null }, title = { Text("بياناتك") }, text = { Text(it) },
        confirmButton = { TextButton({ app.store.notice = null }) { Text("حسنًا") } }) }
    if (top != null) {
        BackHandler { app.back() }
        Surface(Modifier.fillMaxSize()) { Route(app, top) }
        return
    }
    Scaffold(bottomBar = {
        NavigationBar {
            listOf(Triple("الاختبارات", Icons.Filled.Checklist, 0), Triple("الطلاب", Icons.Filled.Groups, 1), Triple("الإعدادات", Icons.Filled.Settings, 2)).forEach { (label, icon, i) ->
                NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(label) })
            }
        }
    }) { pad ->
        Box(Modifier.padding(bottom = pad.calculateBottomPadding()).fillMaxSize()) {
            when (tab) { 0 -> QuizListScreen(app); 1 -> StudentsScreen(app); else -> SettingsScreen(app) }
        }
    }
}

/** Screens above the tabs, by route: "quiz/<id>", "draft/<id>", "new", "manual", "manual/<id>", "scan", "pick/<quizId>", "paper/<quizId>/<studentId>", "print/<quizId>/<item>", "class/<id>", "settings/<page>", "review/<scanId>/<quizId>", "analysis/<id>", "skills/<id>/<class>", "priority/<class>", "next/<id>/<class>", "lesson/<id>/<class>/<group>". */
@Composable
fun Route(app: AppState, route: String) {
    val parts = route.split("/")
    when (parts[0]) {
        "quiz" -> QuizDetailScreen(app, parts[1])
        "analysis" -> AnalysisScreen(app, parts[1])
        "skills" -> SkillsScreen(app, parts[1], classOf(parts.getOrNull(2)))
        "priority" -> PriorityScreen(app, parts[1])
        "next" -> NextLessonScreen(app, parts[1], classOf(parts.getOrNull(2)))
        "lesson" -> LessonScreen(app, parts[1], classOf(parts[2]), parts[3])
        "draft" -> PaperReviewScreen(app, parts[1])
        "new" -> NewFromBookScreen(app)
        "manual" -> ManualQuizScreen(app, parts.getOrNull(1))
        "scan" -> ScannerScreen(app) { app.back() }
        "pick" -> PickStudentScreen(app, parts[1])
        "paper" -> PaperScannerScreen(app, parts[1], parts[2])
        "print" -> PrintPreviewScreen(app, parts[1], parts[2])
        "class" -> ClassScreen(app, parts[1])
        "settings" -> SettingsPage(app, parts[1])
        "review" -> ScanReviewScreen(app, parts[1], parts[2])
    }
}

// shared pieces

@Composable
fun Bar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") }
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1)
        actions()
    }
}

@Composable
fun Title(text: String, end: @Composable RowScope.() -> Unit = {}) = Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 18.dp, end = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
    end()
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) = Card {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
fun Footer(text: String) = Text(text, Modifier.fillMaxWidth(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Labeled(label: String, value: String) = Row { Text(label, Modifier.weight(1f)); Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        IconButton({ if (value > range.first) onChange(value - 1) }) { Icon(Icons.Filled.Remove, "أقل") }
        Text("$value", fontWeight = FontWeight.Bold)
        IconButton({ if (value < range.last) onChange(value + 1) }) { Icon(Icons.Filled.Add, "أكثر") }
    }
}

@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(selected == value, { onSelect(value) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label) }
        }
    }
}

fun share(context: Context, file: File, mime: String, title: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), title))
}

fun displayName(context: Context, uri: Uri, fallback: String): String {
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { return c.getString(it) }
    }
    return fallback
}

// settings: AI providers, the school header, backup, about

private val settingsPages = mapOf("ai" to "الذكاء الاصطناعي", "header" to "رأس الورقة", "backup" to "النسخ الاحتياطي", "about" to "عن التطبيق")

/** A short list; each part opens on its own page. */
@Composable
fun SettingsScreen(app: AppState) {
    val context = LocalContext.current
    val linked = AIProviders.all.filter { p -> app.ai.linked.any { it.id == p.id } }
    Column(Modifier.fillMaxSize()) {
        Title("الإعدادات")
        Card(Modifier.padding(horizontal = 16.dp)) {
            CardRow("الذكاء الاصطناعي", if (linked.isEmpty()) "يكتب الأسئلة من كتابك، بمفتاح مجاني" else linked.joinToString("، ") { it.name }, onClick = { app.open("settings/ai") }) {
                Pill(if (linked.isEmpty()) "لم يُربط" else "مربوط", if (linked.isEmpty()) Tone.WAIT else Tone.GOOD)
            }
            CardLine()
            CardRow("رأس الورقة", "المدرسة والمعلم والشعار", onClick = { app.open("settings/header") }) { Forward() }
            CardLine()
            CardRow("النسخ الاحتياطي", "بياناتك في هذا الجوال وحده", onClick = { app.open("settings/backup") }) { Forward() }
            CardLine()
            CardRow("الدعم الفني", "بلّغ عن مشكلة أو اسأل سؤالًا", onClick = { Support.open(context) }) { Forward() }
            CardLine()
            CardRow("عن التطبيق", "الإصدار ${BuildConfig.VERSION_NAME}", onClick = { app.open("settings/about") }) { Forward() }
        }
    }
}

@Composable
fun SettingsPage(app: AppState, page: String) {
    val store = app.store
    store.version
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = app.ai as? AIClient
    val keys = remember { mutableStateMapOf<String, String>() }
    val messages = remember { mutableStateMapOf<String, String>() }
    var linking by remember { mutableStateOf<String?>(null) }
    var s by remember(store.version) { mutableStateOf(store.settings) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoreUri = it }
    fun backup(what: String, work: suspend () -> String?) {
        if (app.savingBackup) return
        app.savingBackup = true; backupMessage = what
        app.scope.launch { backupMessage = try { work() } catch (e: Exception) { e.message }; app.savingBackup = false }
    }
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return@rememberLauncherForActivityResult
        val scale = minOf(1f, 600f / maxOf(bmp.width, bmp.height))
        val small = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true)
        s = s.copy(logoPNG = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    Column(Modifier.fillMaxSize()) {
    Bar(settingsPages[page] ?: "", app::back)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (page == "ai") items(AIProviders.all, key = { it.id }) { p ->
            val mine = app.ai.linked.firstOrNull { it.id == p.id }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.name, fontWeight = FontWeight.Bold); Spacer(Modifier.width(8.dp))
                    Text(if (p.free) "مجاني" else "رخيص", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background((if (p.free) Green else Orange).copy(alpha = 0.15f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp))
                    Spacer(Modifier.weight(1f))
                    if (mine != null) Icon(Icons.Filled.Verified, null, tint = Green)
                }
                Footer(p.note)
                if (mine != null) {
                    Footer("النموذج: ${mine.model}")
                    mine.lastError?.let { Text("آخر خطأ: $it", fontSize = 12.sp, color = Red) }
                    TextButton({ client?.unlink(p.id) }) { Text("ألغِ الربط", color = Red) }
                } else {
                    TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl))) }) { Icon(Icons.Filled.OpenInBrowser, null); Text("افتح صفحة المفتاح") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(keys[p.id] ?: "", { keys[p.id] = it }, label = { Text("الصق المفتاح هنا") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f))
                        if (linking == p.id) CircularProgressIndicator(Modifier.padding(8.dp).size(24.dp))
                        else TextButton({
                            linking = p.id; messages.remove(p.id)
                            scope.launch {
                                messages[p.id] = try { val m = client!!.link(p.id, keys[p.id] ?: ""); keys.remove(p.id); "رُبط بنجاح، والنموذج المختار $m" } catch (e: Exception) { e.message ?: "" }
                                linking = null
                            }
                        }, enabled = !(keys[p.id] ?: "").isBlank() && linking == null) { Text("اربط") }
                    }
                }
                messages[p.id]?.let { Text(it, fontSize = 12.sp, color = if (it.startsWith("رُبط")) Green else Red) }
            }
        }
        if (page == "ai") item { Footer("يكتب الأسئلة من كتابك. افتح صفحة المفتاح، وأنشئ مفتاحًا مجانيًا، ثم الصقه هنا. يكفي واحد، وربط اثنين يجعل الثاني يراجع ما كتبه الأول. والمفاتيح تبقى في هذا الجوال.") }
        if (page == "header") item {
            Panel {
                for (i in 0 until 4) OutlinedTextField(s.schoolLines.getOrElse(i) { "" }, { v ->
                    s = s.copy(schoolLines = (0 until 4).map { j -> if (j == i) v else s.schoolLines.getOrElse(j) { "" } })
                }, label = { Text("سطر ${i + 1} من رأس الورقة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(s.schoolName, { s = s.copy(schoolName = it) }, label = { Text("اسم المدرسة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(s.teacher, { s = s.copy(teacher = it) }, label = { Text("اسم المعلم (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (s.logoPNG == null) Row(verticalAlignment = Alignment.CenterVertically) { Text("شعار وزارة التعليم", Modifier.weight(1f)); Switch(s.ministryLogo, { s = s.copy(ministryLogo = it) }) }
                Row {
                    TextButton({ pickLogo.launch("image/*") }) { Text(if (s.logoPNG == null) "اختر شعارًا (اختياري)" else "غيّر الشعار") }
                    if (s.logoPNG != null) TextButton({ s = s.copy(logoPNG = null) }) { Text("أزله", color = Red) }
                }
                if (s != store.settings) Button({ store.updateSettings(s) }) { Text("احفظ رأس الورقة") }
                Footer("يُطبع أعلى ورقة الأسئلة وورقة الإجابة. في الاختبار العربي: أسطر الوزارة يمينًا، والشعار في الوسط، والمدرسة والمادة والصف والمعلم يسارًا. وفي الإنجليزي: الأسطر يمينًا وبيانات الاختبار يسارًا.")
            }
        }
        if (page == "backup") item {
            Panel {
                TextButton({ backup("تُجهَّز النسخة الاحتياطية…") { share(context, store.exportBackup(), "application/zip", "انسخ بياناتك احتياطًا"); null } }, enabled = !app.savingBackup) {
                    Icon(Icons.Filled.Backup, null); Spacer(Modifier.width(6.dp)); Text("انسخ بياناتك احتياطًا")
                }
                TextButton({ restore.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !app.savingBackup) { Icon(Icons.Filled.Restore, null); Spacer(Modifier.width(6.dp)); Text("استعد نسخة احتياطية") }
                if (app.savingBackup) LinearProgressIndicator(Modifier.fillMaxWidth())
                backupMessage?.let { Text(it, fontSize = 14.sp) }
                Footer("كل بياناتك في هذا الجوال وحده: الكتب والاختبارات والطلاب والأوراق الممسوحة. احفظ نسخة في مكان آمن من حين لآخر.")
            }
        }
        if (page == "about") item {
            Panel {
                Labeled("النسخة", BuildConfig.VERSION_NAME)
                TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ibnkabed/gradal-app"))) }) { Text("Gradal على GitHub") }
                Footer("مجاني ومفتوح المصدر. يكتب الاختبار من كتابك بالذكاء الاصطناعي، ويطبع أوراقه، ويصححها بالكاميرا.")
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text("Copyright (c) 2026 IbnKabed", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
    }

    restoreUri?.let { uri ->
        AlertDialog(onDismissRequest = { restoreUri = null }, title = { Text("تحل النسخة الاحتياطية محل كل بياناتك الحالية؟") },
            confirmButton = { TextButton({ restoreUri = null; backup("تُستعاد النسخة الاحتياطية…") { store.restoreBackup(uri); "استُعيدت النسخة الاحتياطية." } }) { Text("استعدها", color = Red) } },
            dismissButton = { TextButton({ restoreUri = null }) { Text("إلغاء") } })
    }
}

package com.ibnkabed.gradal

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** What the camera saw in one frame. */
sealed interface ScanEvent {
    data object Nothing : ScanEvent
    data class Seen(val corners: List<Pt>, val w: Int, val h: Int, val holding: Boolean) : ScanEvent
    data class Blocked(val code: Int, val known: Boolean, val corners: List<Pt>, val w: Int, val h: Int) : ScanEvent
    data class Accepted(val read: SheetRead, val jpeg: ByteArray?, val corners: List<Pt>, val w: Int, val h: Int) : ScanEvent
}

/**
 * The camera's luma plane -> SheetReader, frames dropped while one is being read (ios/Gradal/Scanner/CameraController.swift):
 * a paper is accepted when two consecutive reads agree; then nothing more until the markers are gone for 0.7 s or a
 * different paper shows up. The answers come from the frame; the review copy from a full-resolution still taken right then.
 */
class SheetAnalyzer(private val layouts: SheetLayouts, private val grids: () -> Map<Int, Pair<Int, List<List<List<Double>>>?>>,
                    private val still: ((GrayImage?) -> Unit) -> Unit, private val onEvent: (ScanEvent) -> Unit) : ImageAnalysis.Analyzer {
    private var previousKey: String? = null
    private var locked = false
    private var lockedId = ""
    private var lastSeen = 0L
    @Volatile private var pending = false

    override fun analyze(image: ImageProxy) {
        try { frame(luma(image)) } finally { image.close() }
    }

    private fun frame(gray: GrayImage) {
        val now = SystemClock.elapsedRealtime()
        val located = SheetReader.locate(gray, layouts)
        if (located == null) {
            previousKey = null
            if (locked && now - lastSeen > 700) locked = false
            onEvent(ScanEvent.Nothing); return
        }
        lastSeen = now
        if (pending) return
        val grid = grids()[located.code]
        val bubbles = grid?.second
        if (grid == null || bubbles == null || bubbles.size < grid.first) {
            previousKey = null
            onEvent(ScanEvent.Blocked(located.code, grid != null, located.corners, gray.width, gray.height)); return
        }
        val read = SheetReader.readBubbles(gray, layouts, located, grid.first, bubbles)
        val paperId = "${read.quizCode}/${read.studentId}"
        if (locked) {
            if (paperId == lockedId) { onEvent(ScanEvent.Seen(located.corners, gray.width, gray.height, true)); return }
            locked = false
        }
        val key = paperId + "|" + read.version + "|" + read.answers.joinToString(",")
        if (key == previousKey) {
            previousKey = null; locked = true; lockedId = paperId; pending = true
            still { photo ->
                onEvent(ScanEvent.Accepted(read, GrayJpeg.encode(review(photo, gray, read, layouts)), located.corners, gray.width, gray.height))
                pending = false
            }
        } else {
            previousKey = key
            onEvent(ScanEvent.Seen(located.corners, gray.width, gray.height, false))
        }
    }

    companion object {
        fun luma(image: ImageProxy): GrayImage {
            val plane = image.planes[0]
            val w = image.width; val h = image.height
            val buf = plane.buffer; val row = plane.rowStride
            val px = ByteArray(w * h)
            for (y in 0 until h) { buf.position(y * row); buf.get(px, y * w, w) }
            return rotate(GrayImage(w, h, px), image.imageInfo.rotationDegrees)
        }

        /** The accepted paper's review copy: from the still when it shows the same paper, else from the frame. */
        fun review(photo: GrayImage?, frame: GrayImage, read: SheetRead, layouts: SheetLayouts): GrayImage {
            val at = photo?.let { SheetReader.locate(it, layouts) }?.takeIf { it.code == read.quizCode && it.version == read.version }
            return if (at != null) ReviewImage.warp(photo, at.h, layouts.pageWidthMm, layouts.pageHeightMm)
                else ReviewImage.warp(frame, read.homography, layouts.pageWidthMm, layouts.pageHeightMm)
        }

        /** The frame turned upright, so the reader sees what the screen shows. */
        fun rotate(g: GrayImage, degrees: Int): GrayImage {
            if (degrees % 360 == 0) return g
            val w = g.width; val h = g.height
            return when (degrees % 360) {
                90 -> GrayImage(h, w, ByteArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[x * h + (h - 1 - y)] = g.pixels[y * w + x] })
                180 -> GrayImage(w, h, ByteArray(w * h) { g.pixels[w * h - 1 - it] })
                else -> GrayImage(h, w, ByteArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[(w - 1 - x) * h + y] = g.pixels[y * w + x] })
            }
        }
    }
}

/** The sheet's outline over the picture (the frame is fitted like the preview). */
@Composable
fun Outline(corners: List<Pt>, w: Int, h: Int) = Canvas(Modifier.fillMaxSize()) {
    val s = minOf(size.width / w, size.height / h)
    val ox = (size.width - w * s) / 2; val oy = (size.height - h * s) / 2
    val path = Path().apply { corners.forEachIndexed { i, p -> val x = (ox + p.x * s).toFloat(); val y = (oy + p.y * s).toFloat(); if (i == 0) moveTo(x, y) else lineTo(x, y) }; close() }
    drawPath(path, Color(0xFF1F9A6E), style = Stroke(width = 6f))
}

/** The camera's live picture, its frames given to the analyzer that `make` builds from a still taker and a way back to the main thread. */
@Composable
fun CameraFeed(modifier: Modifier, make: (still: ((GrayImage?) -> Unit) -> Unit, main: (() -> Unit) -> Unit) -> ImageAnalysis.Analyzer, onCamera: (Camera) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; denied = !it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val gone = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(Unit) { onDispose { gone.set(true); provider?.unbindAll(); executor.shutdown() } }
    Box(modifier.background(Color.Black)) {
        if (granted) AndroidView({ ctx ->
            val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
            val main = ContextCompat.getMainExecutor(ctx)
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                if (gone.get()) return@addListener
                val p = future.get(); provider = p
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                val analysis = ImageAnalysis.Builder().setTargetResolution(android.util.Size(1080, 1920)).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor, make({ done ->
                    if (!executor.isShutdown) capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            val bytes = runCatching { val b = image.planes[0].buffer; ByteArray(b.remaining()).also { b.get(it) } }.getOrNull()
                            val rotation = image.imageInfo.rotationDegrees
                            image.close()
                            done(bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.let { SheetAnalyzer.rotate(GrayJpeg.gray(it), rotation) })
                        }
                        override fun onError(exception: ImageCaptureException) = done(null)
                    })
                }) { action -> main.execute { if (!gone.get()) action() } })
                p.unbindAll()
                // a phone without a back camera shows no picture
                runCatching { onCamera(p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)) }
            }, main)
            view
        }, Modifier.fillMaxSize())
        else if (denied) Text("اسمح لـ Gradal باستعمال الكاميرا من إعدادات الجوال لتصحيح الأوراق.", Modifier.align(Alignment.Center).padding(24.dp), color = Color.White, textAlign = TextAlign.Center)
    }
}

/** The scanner: point the camera at a paper until its four black squares show; it is graded and saved by itself, no button. */
@Composable
fun ScannerScreen(app: AppState, close: () -> Unit) {
    val store = app.store
    val idle = "وجّه الكاميرا إلى الورقة حتى تظهر مربعاتها السوداء الأربعة في الزوايا. تُصحَّح وتُحفظ وحدها، بلا زر"
    var status by remember { mutableStateOf(if (store.layout == null) "ملف تخطيط الأوراق مفقود من التطبيق." else idle) }
    var outline by remember { mutableStateOf<Triple<List<Pt>, Int, Int>?>(null) }
    var lastCard by remember { mutableStateOf<ResultCard?>(null) }
    var count by remember { mutableIntStateOf(0) }
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val beep = remember { runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { beep?.release() } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val layouts = store.layout
        if (layouts != null) CameraFeed(Modifier.fillMaxSize(), { still, main ->
            SheetAnalyzer(layouts, { store.scanGrids }, still) { event -> main {
                when (event) {
                    ScanEvent.Nothing -> { outline = null; status = if (lastCard == null) idle else "ضع الورقة التالية" }
                    is ScanEvent.Blocked -> { outline = Triple(event.corners, event.w, event.h)
                        status = if (event.known) "افتح الاختبار واحفظه من جديد لتجهيز ورقته" else "ورقة اختبار غير موجود في هذا الجوال (${event.code})" }
                    is ScanEvent.Seen -> { outline = Triple(event.corners, event.w, event.h); status = if (event.holding) "تم حفظ هذه الورقة. ضع الورقة التالية" else "ثبّت الجوال…" }
                    is ScanEvent.Accepted -> {
                        outline = Triple(event.corners, event.w, event.h)
                        val card = store.addScan(event.read, event.jpeg)
                        if (card != null) { lastCard = card; count++; status = "تم حفظ الورقة"; beep?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }
                        else status = "اختبار غير معروف (${event.read.quizCode})"
                    }
                }
            } }
        }) { camera = it }
        outline?.let { Outline(it.first, it.second, it.third) }

        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Filled.Close, "إغلاق", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            if (count > 0) Text(sheetsWord(count), color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) { Icon(if (torch) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff, "الكشاف", tint = Color.White) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lastCard?.let { c ->
                Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).padding(14.dp)) {
                    Text(c.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = if (c.known) Color.Black else Color(0xFFEF6C00))
                    Row { Text(c.score, Modifier.weight(1f)); c.percent?.let { Text("$it٪", fontWeight = FontWeight.Bold) } }
                    Text(c.quizName, fontSize = 12.sp, color = Color.Gray)
                }
            }
            Text(status, Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(12.dp), color = Color.White, textAlign = TextAlign.Center)
        }
    }
}

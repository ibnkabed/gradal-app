package com.ibnkabed.gradal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayOutputStream
import java.io.File

/** Whose answer sheet a page is: printed in the name box, the class line and the pre-filled ID bubbles. */
data class SheetPerson(val studentName: String, val gradalId: String, val className: String)

/** Drawing in page millimetres with y down on an Android canvas (PDF page or bitmap). */
class MmCanvas(val c: Canvas) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { isLinearText = true; isSubpixelText = true }

    enum class Anchor { START, MIDDLE, END }

    fun fillRect(x: Double, y: Double, w: Double, h: Double, color: Int) {
        fill.color = color; c.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), fill)
    }

    fun strokeRect(x: Double, y: Double, w: Double, h: Double, color: Int, sw: Double, rx: Double = 0.0) {
        stroke.color = color; stroke.strokeWidth = sw.toFloat()
        val r = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        if (rx > 0) c.drawRoundRect(r, rx.toFloat(), rx.toFloat(), stroke) else c.drawRect(r, stroke)
    }

    fun line(x1: Double, y1: Double, x2: Double, y2: Double, color: Int, sw: Double) {
        stroke.color = color; stroke.strokeWidth = sw.toFloat(); stroke.strokeCap = Paint.Cap.BUTT
        c.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), stroke)
    }

    fun fillRound(x: Double, y: Double, w: Double, h: Double, r: Double, color: Int) {
        fill.color = color; c.drawRoundRect(RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()), r.toFloat(), r.toFloat(), fill)
    }

    /** A dotted line to write on. */
    fun dotted(x1: Double, y: Double, x2: Double) {
        fill.color = Color.BLACK
        var x = minOf(x1, x2)
        while (x < maxOf(x1, x2)) { c.drawRect(x.toFloat(), (y - 0.12).toFloat(), (x + 0.4).toFloat(), (y + 0.12).toFloat(), fill); x += 1.2 }
    }

    /** A bubble: solid black when filled (no outline), else outlined #555555, 0.2 mm. */
    fun bubble(cx: Double, cy: Double, r: Double, filled: Boolean) {
        if (filled) { fill.color = Color.BLACK; c.drawCircle(cx.toFloat(), cy.toFloat(), r.toFloat(), fill) }
        else { stroke.color = 0xFF555555.toInt(); stroke.strokeWidth = 0.2f; c.drawCircle(cx.toFloat(), cy.toFloat(), r.toFloat(), stroke) }
    }

    fun ring(cx: Double, cy: Double, r: Double, color: Int, sw: Double) {
        stroke.color = color; stroke.strokeWidth = sw.toFloat(); c.drawCircle(cx.toFloat(), cy.toFloat(), r.toFloat(), stroke)
    }

    /** A box's title band: top corners rounded like the box, flat bottom. */
    fun band(x0: Double, y0: Double, x1: Double, y1: Double, r: Double, color: Int) {
        val p = Path().apply {
            moveTo(x0.toFloat(), y1.toFloat()); lineTo(x0.toFloat(), (y0 + r).toFloat())
            quadTo(x0.toFloat(), y0.toFloat(), (x0 + r).toFloat(), y0.toFloat()); lineTo((x1 - r).toFloat(), y0.toFloat())
            quadTo(x1.toFloat(), y0.toFloat(), x1.toFloat(), (y0 + r).toFloat()); lineTo(x1.toFloat(), y1.toFloat()); close()
        }
        fill.color = color; c.drawPath(p, fill)
    }

    fun image(bmp: Bitmap, x: Double, y: Double, w: Double, h: Double) {
        val s = minOf(w / bmp.width, h / bmp.height)
        val dw = bmp.width * s; val dh = bmp.height * s
        val left = x + (w - dw) / 2; val top = y + (h - dh) / 2
        c.drawBitmap(bmp, null, RectF(left.toFloat(), top.toFloat(), (left + dw).toFloat(), (top + dh).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    /** Text at a point in mm: anchor start/middle/end puts the run's left edge/centre/right edge at x; vCenter centres the em box on y. */
    fun text(s: String, x: Double, y: Double, sizeMm: Double, anchor: Anchor = Anchor.START, bold: Boolean = false, color: Int = Color.BLACK, vCenter: Boolean = false) {
        if (s.isEmpty()) return
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.textSize = sizeMm.toFloat(); text.color = color
        val w = text.measureText(s)
        val left = when (anchor) { Anchor.START -> x.toFloat(); Anchor.MIDDLE -> x.toFloat() - w / 2; Anchor.END -> x.toFloat() - w }
        val fm = text.fontMetrics
        val baseline = if (vCenter) y.toFloat() - (fm.ascent + fm.descent) / 2 else y.toFloat()
        c.drawText(s, left, baseline, text)
    }
}

/** Printable answer sheets, one A4 page per person: the same shapes, positions and colours as ios/Gradal/Sheet/AnswerSheetPDF.swift. */
object AnswerSheetPDF {
    const val K = 72.0 / 25.4
    private val boxStroke = 0xFF5F5F5F.toInt()
    private val bandColor = 0xFFE6E6E6.toInt()
    private val letter = 0xFFA8A8A8.toInt()
    private val soft = 0xFF6B7280.toInt()

    private class Labels(val name: String, val cls: String, val code: String, val id: String, val key: String, val correct: String, val wrong: String,
                         val rules: List<String>, val choices: List<String>)

    private fun labels(language: String) = if (language == "ar")
        Labels("الاسم", "الفصل:", "رمز", "رقم الطالب", "مفتاح الإجابة", "صحيح", "خطأ",
            listOf("ظلّل دائرة واحدة لكل سؤال", "تظليلًا كاملًا بقلم رصاص داكن", "أو أزرق، وامسح الخطأ جيدًا."), Grading.arabicLetters)
    else Labels("Name", "Class:", "Code", "Student ID", "ANSWER KEY", "Correct", "Wrong",
        listOf("Fill one circle per question", "completely with a dark pencil", "or blue pen. Erase mistakes."), Grading.letters)

    fun make(quiz: Quiz, people: List<SheetPerson>, settings: Settings, layout: SheetLayouts, key: Boolean, logo: Bitmap?): ByteArray {
        val doc = PdfDocument()
        val w = Math.round(layout.pageWidthMm * K).toInt(); val h = Math.round(layout.pageHeightMm * K).toInt()
        val pages = people.ifEmpty { listOf(SheetPerson("", "", "")) }
        val sheet = quiz.sheet ?: runCatching { SheetGeometry.compute(quiz.questionCount, quiz.sections, quiz.isArabic, layout) }.getOrNull()
        pages.forEachIndexed { i, person ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
            page.canvas.scale(K.toFloat(), K.toFloat())
            draw(MmCanvas(page.canvas), quiz, sheet, person, settings, logo, layout, key)
            doc.finishPage(page)
        }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    fun draw(c: MmCanvas, quiz: Quiz, sheet: QuizSheet?, person: SheetPerson, settings: Settings, logo: Bitmap?, L: SheetLayouts, key: Boolean) {
        val P = L.print
        val T = labels(quiz.language)
        val rtl = quiz.language == "ar"
        val code = quiz.code
        val r = L.bubbleDiameterMm / 2
        c.fillRect(0.0, 0.0, L.pageWidthMm, L.pageHeightMm, Color.WHITE)
        header(c, P.headerBox, settings, quiz, logo)

        // frame: corner markers, orientation mark, barcode — solid black
        val m = L.markerSizeMm
        for (p in L.markerCenters) c.fillRect(p[0] - m / 2, p[1] - m / 2, m, m, Color.BLACK)
        c.fillRect(L.orientCenter[0] - L.orientSizeMm / 2, L.orientCenter[1] - L.orientSizeMm / 2, L.orientSizeMm, L.orientSizeMm, Color.BLACK)
        SheetBarcode.encode(code, 0, L)?.let { bits ->
            val cw = L.barcode.cellMm[0]; val ch = L.barcode.cellMm[1]
            bits.zip(L.barcode.cells).forEach { (bit, cell) -> if (bit != 0) c.fillRect(cell[0] - cw / 2, cell[1] - ch / 2, cw, ch, Color.BLACK) }
        }

        // name box, class, quiz
        if (P.nameBox.size >= 4) {
            val (nx0, ny0, nx1, ny1) = P.nameBox
            c.strokeRect(nx0, ny0, nx1 - nx0, ny1 - ny0, Color.BLACK, 0.3)
            c.text(T.name, if (rtl) nx1 - 1.5 else nx0 + 1.5, ny0 + 2.6, 2.3, if (rtl) MmCanvas.Anchor.END else MmCanvas.Anchor.START, color = soft, vCenter = true)
            val shown = if (key) T.key else person.studentName
            if (shown.isNotEmpty()) c.text(shown, (nx0 + nx1) / 2, ny0 + (ny1 - ny0) * 0.62, 4.2, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
        }
        if (P.infoAt.size >= 2) {
            val ix = P.infoAt[0]; val iy = P.infoAt[1]
            val className = person.className.take(22); val quizName = quiz.name.take(26)
            if (rtl) {
                val rx = ix + 30.0
                if (className.isNotEmpty()) c.text("${T.cls} $className", rx, iy - 4.0, 2.9, MmCanvas.Anchor.END, bold = true, vCenter = true)
                c.text("${T.code} $code", rx, iy + 1.5, 2.6, MmCanvas.Anchor.END, color = soft, vCenter = true)
                if (quiz.name.isNotEmpty()) c.text(quizName, rx, iy + 6.3, 2.5, MmCanvas.Anchor.END, color = soft, vCenter = true)
            } else {
                if (className.isNotEmpty()) { c.text(T.cls, ix, iy - 4.0, 2.9, bold = true, vCenter = true); c.text(className, ix + 10.6, iy - 4.0, 2.9, vCenter = true) }
                c.text(T.code, ix, iy + 1.5, 2.6, color = soft, vCenter = true); c.text(code.toString(), ix + 10.6, iy + 1.5, 2.6, color = soft, vCenter = true)
                if (quiz.name.isNotEmpty()) c.text(quizName, ix, iy + 6.3, 2.5, color = soft, vCenter = true)
            }
        }

        // student ID: label, write-in boxes, bubbles 0-9 (pre-filled solid when personalised)
        if (P.idLabelAt.size >= 2) c.text(T.id, P.idLabelAt[0], P.idLabelAt[1], 2.8, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
        if (P.idBoxesY.size >= 2) {
            val by0 = P.idBoxesY[0]; val by1 = P.idBoxesY[1]
            val gid = person.gradalId.filter { it in '0'..'9' }.take(L.idDigits)
            L.idBubbles.forEachIndexed { d, column ->
                val first = column.firstOrNull() ?: return@forEachIndexed
                val cx = first[0]; val bw = 5.2
                c.strokeRect(cx - bw / 2, by0, bw, by1 - by0, Color.BLACK, 0.25)
                if (d < gid.length) c.text(gid[d].toString(), cx, (by0 + by1) / 2, 3.6, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
                column.forEachIndexed { v, p ->
                    val filled = d < gid.length && gid[d].digitToInt() == v
                    c.bubble(p[0], p[1], r, filled)
                    if (!filled) c.text(v.toString(), p[0], p[1], 2.0, MmCanvas.Anchor.MIDDLE, color = letter, vCenter = true)
                }
            }
        }

        // instructions under the ID block, and the sample bubbles
        val tx = if (rtl) 190.0 else 159.5
        val anchor = if (rtl) MmCanvas.Anchor.END else MmCanvas.Anchor.START
        L.idBubbles.firstOrNull()?.lastOrNull()?.let { lastBubble ->
            val ay = lastBubble[1] + 11
            T.rules.forEachIndexed { i, line -> c.text(line, tx, ay + i * 4.2, 2.5, anchor, vCenter = true) }
            val exY = ay + T.rules.size * 4.2 + 3.5
            val sx = if (rtl) 163.0 else 175.5
            c.text(T.correct, tx, exY, 2.7, anchor, bold = true, vCenter = true)
            c.bubble(sx, exY, r, true)
            c.text(T.wrong, tx, exY + 6, 2.7, anchor, bold = true, vCenter = true)
            listOf("✓", "✗", "•").forEachIndexed { i, mark ->
                val cx = sx + i * 5.4
                c.bubble(cx, exY + 6, r, false); c.text(mark, cx, exY + 6, 2.6, MmCanvas.Anchor.MIDDLE, vCenter = true)
            }
        }

        // the question area: one column of framed boxes per section
        sheet ?: return
        val bubbles = sheet.questionBubbles
        for (col in sheet.columns) for (bx in col.boxes) {
            val rr = 1.5
            c.band(bx.x0, bx.y0, bx.x1, bx.titleY1, rr, bandColor)
            c.line(bx.x0, bx.titleY1, bx.x1, bx.titleY1, boxStroke, 0.25)
            c.strokeRect(bx.x0, bx.y0, bx.x1 - bx.x0, bx.y1 - bx.y0, boxStroke, 0.3, rr)
            c.text(bx.title, (bx.x0 + bx.x1) / 2, (bx.y0 + bx.titleY1) / 2, 2.8, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
            if (bx.from < 1 || bx.to < bx.from) continue
            for (q in bx.from..bx.to) {
                val row = bubbles.getOrNull(q - 1) ?: continue
                val first = row.firstOrNull() ?: continue
                c.text(q.toString(), bx.numberX, first[1], 2.8, if (bx.numberAnchorStart) MmCanvas.Anchor.START else MmCanvas.Anchor.END, bold = true, vCenter = true)
                val right = if (key) quiz.key.getOrElse(q - 1) { "" } else ""
                row.forEachIndexed { ci, p ->
                    if (ci < L.choices.size && right.isNotEmpty() && right.contains(L.choices[ci])) { c.bubble(p[0], p[1], r, true); return@forEachIndexed }
                    c.bubble(p[0], p[1], r, false)
                    if (ci < T.choices.size) c.text(T.choices[ci], p[0], p[1], 2.1, MmCanvas.Anchor.MIDDLE, color = letter, vCenter = true)
                }
            }
        }
    }

    /** The bordered header strip: the school lines and the quiz lines (or the Arabic letter grid), the logo in the middle. */
    fun header(c: MmCanvas, box: List<Double>, settings: Settings, quiz: Quiz, logo: Bitmap?) {
        if (box.size < 4) return
        val (x0, y0, x1, y1) = box
        val h = y1 - y0
        c.strokeRect(x0, y0, x1 - x0, h, Color.BLACK, 0.35)
        if (quiz.isArabic) {
            val w = x1 - x0
            val grid = listOf(1971.0, 990.0, 5070.0, 2415.0); val total = grid.sum()
            val valX1 = x0 + w * grid[0] / total; val labX1 = valX1 + w * grid[1] / total; val logoX1 = labX1 + w * grid[2] / total
            val ministry = settings.lines.take(4)
            val labels = listOf("المدرسة:", "المادة:", "الصف:", "المعلم:")
            val values = listOf(settings.schoolName, quiz.header.subject, quiz.header.grade, settings.teacher)
            val pitch = (h - 2.0) / 4
            for (i in 0 until 4) {
                val y = y0 + 1.0 + pitch * (i + 0.5)
                val value = values[i].trim()
                if (value.isNotEmpty()) c.text(value.take(30), (x0 + valX1) / 2, y, 2.7, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
                c.text(labels[i], labX1 - 1.2, y, 2.7, MmCanvas.Anchor.END, bold = true, vCenter = true)
                if (i < ministry.size) c.text(ministry[i], (logoX1 + x1) / 2, y, 2.7, MmCanvas.Anchor.MIDDLE, bold = true, vCenter = true)
            }
            logo?.let { c.image(it, (labX1 + logoX1) / 2 - 17, y0 + 1.0, 34.0, h - 2) }
            return
        }
        val school = settings.lines.take(4); val mine = quiz.header.lines.take(4)
        val pitch = 3.9
        for ((lines, x, anchor) in listOf(Triple(school, x1 - 3, MmCanvas.Anchor.END), Triple(mine, x0 + 3, MmCanvas.Anchor.START))) {
            val top = y0 + h / 2 - pitch * (lines.size - 1) / 2
            lines.forEachIndexed { i, line -> c.text(line, x, top + i * pitch, 2.9, anchor, bold = i == 0, vCenter = true) }
        }
        logo?.let { c.image(it, (x0 + x1) / 2 - 15, y0 + 1.5, 30.0, h - 3) }
    }
}

/** A scanned paper as its correction copy: the photo, green rings on accepted letters, red on wrong marks, points and the score. */
object GradedPage {
    class Question(val bubbles: List<List<Double>>, val answer: String, val key: String, val earned: Double)
    class Page(val image: Bitmap?, val questions: List<Question>, val earned: Double, val possible: Double, val scoreLabel: String, val noImage: String, val place: Place = Place.ANSWER_SHEET)

    /** Where the score and the points go: beside an answer sheet's bubbles, or in a question paper's margin, whose first page alone carries the score. */
    enum class Place { ANSWER_SHEET, PAPER_FIRST, PAPER_NEXT }
    /** Right of the frame's corner markers (191.3–197.3 mm), so a mark never lands on one. */
    private const val PAPER_POINTS_X = 201.0

    const val WIDTH_MM = 210.0
    const val HEIGHT_MM = 297.0
    private val green = Color.rgb(0, 158, 61)
    private val red = Color.rgb(219, 20, 20)
    private val grey = Color.rgb(115, 115, 115)

    fun draw(c: MmCanvas, page: Page, r: Double) {
        c.fillRect(0.0, 0.0, WIDTH_MM, HEIGHT_MM, Color.WHITE)
        if (page.image != null) c.c.drawBitmap(page.image, null, RectF(0f, 0f, WIDTH_MM.toFloat(), HEIGHT_MM.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        else c.text(page.noImage, WIDTH_MM / 2, 120.0, 4.0, MmCanvas.Anchor.MIDDLE, color = grey, vCenter = true)
        val ring = r + 0.85
        for (q in page.questions) {
            val first = q.bubbles.firstOrNull() ?: continue; val last = q.bubbles.lastOrNull() ?: continue
            val counted = q.key.isNotEmpty()
            if (counted) Grading.letters.forEachIndexed { i, letter ->
                if (i >= q.bubbles.size) return@forEachIndexed
                val accepted = q.key.contains(letter); val marked = q.answer.contains(letter)
                if (accepted || marked) c.ring(q.bubbles[i][0], q.bubbles[i][1], ring, if (accepted) green else red, 0.5)
            }
            val dir = if (last[0] >= first[0]) 1.0 else -1.0
            val sheet = page.place == Place.ANSWER_SHEET
            val ax = if (sheet) last[0] + dir * (r + 2.1) else PAPER_POINTS_X
            val ay = if (sheet) last[1] else first[1]
            if (counted) c.text(number(q.earned), ax, ay, 2.6, MmCanvas.Anchor.MIDDLE, bold = true, color = if (q.earned > 0) green else red, vCenter = true)
            else c.text("—", ax, ay, 2.6, MmCanvas.Anchor.MIDDLE, bold = true, color = grey, vCenter = true)
        }
        if (page.place == Place.PAPER_NEXT) return
        val bx = if (page.place == Place.ANSWER_SHEET) 157.0 else 86.0; val by = if (page.place == Place.ANSWER_SHEET) 162.0 else 6.0
        val bw = 38.0; val bh = 26.0
        c.c.drawRoundRect(RectF(bx.toFloat(), by.toFloat(), (bx + bw).toFloat(), (by + bh).toFloat()), 2f, 2f, Paint().apply { color = Color.argb(240, 255, 255, 255) })
        c.strokeRect(bx, by, bw, bh, red, 0.6, 2.0)
        val percent = if (page.possible > 0) Math.round(page.earned / page.possible * 100).toInt() else 0
        c.text(page.scoreLabel, bx + bw / 2, by + 4.5, 3.2, MmCanvas.Anchor.MIDDLE, bold = true, color = red, vCenter = true)
        c.text("${number(page.earned)} / ${number(page.possible)}", bx + bw / 2, by + 12.8, 7.0, MmCanvas.Anchor.MIDDLE, bold = true, color = red, vCenter = true)
        c.text("$percent%", bx + bw / 2, by + 21.2, 3.6, MmCanvas.Anchor.MIDDLE, color = red, vCenter = true)
    }

    /** One page at a time: a class's photos do not fit in memory together. */
    fun pdf(pages: Sequence<Page>, r: Double): ByteArray {
        val doc = PdfDocument()
        val k = AnswerSheetPDF.K
        pages.forEachIndexed { i, p ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(Math.round(WIDTH_MM * k).toInt(), Math.round(HEIGHT_MM * k).toInt(), i + 1).create())
            page.canvas.scale(k.toFloat(), k.toFloat())
            draw(MmCanvas(page.canvas), p, r)
            doc.finishPage(page)
            p.image?.recycle()
        }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    fun image(page: Page, r: Double, pxPerMm: Double = 4.0): Bitmap {
        val bmp = Bitmap.createBitmap((WIDTH_MM * pxPerMm).toInt(), (HEIGHT_MM * pxPerMm).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { scale(pxPerMm.toFloat(), pxPerMm.toFloat()) }
        draw(MmCanvas(canvas), page, r)
        return bmp
    }

    /** The pages of one paper under each other, for the screen. */
    fun column(pages: List<Bitmap>): Bitmap {
        if (pages.size == 1) return pages[0]
        val out = Bitmap.createBitmap(pages[0].width, pages.sumOf { it.height }, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); var y = 0f
        for (p in pages) { c.drawBitmap(p, 0f, y, null); y += p.height; p.recycle() }
        return out
    }

    fun number(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else "%g".format(v).trimEnd('0').trimEnd('.')
}

/** Grayscale pictures to and from JPEG (the straightened review copy is kept as JPEG, like the iPhone app). */
object GrayJpeg {
    fun encode(g: GrayImage, quality: Int = 85): ByteArray {
        // strip by strip: a question paper is up to four pages tall
        val bmp = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(g.width * 64)
        for (y in 0 until g.height step 64) {
            val n = minOf(64, g.height - y)
            for (i in 0 until n * g.width) { val v = g.at(y * g.width + i); px[i] = Color.rgb(v, v, v) }
            bmp.setPixels(px, 0, g.width, 0, y, g.width, n)
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it); bmp.recycle() }.toByteArray()
    }

    fun gray(bmp: Bitmap): GrayImage {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return GrayImage(bmp.width, bmp.height, ByteArray(px.size) { val c = px[it]; ((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000).toByte() })
    }

    /** Page n (of count) of a question paper's tall picture. */
    fun part(file: File, n: Int, count: Int): Bitmap? = runCatching {
        @Suppress("DEPRECATION") val d = android.graphics.BitmapRegionDecoder.newInstance(file.path, false)!!
        val h = d.height / count
        d.decodeRegion(android.graphics.Rect(0, n * h, d.width, (n + 1) * h), null).also { _ -> d.recycle() }
    }.getOrNull()

    fun bitmap(file: File): Bitmap? = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
}

/** The question paper or the answer model as HTML (the same HTML and CSS as ios/Gradal/Paper/PaperPDF.swift), printed by WebView. */
object PaperHtml {
    const val CSS = """
@page { size: A4; margin: 12mm 12mm 14mm }
* { box-sizing: border-box }
body { margin: 0; font: 11.5pt/1.45 'Segoe UI', Tahoma, Arial, sans-serif; color: #000 }
table.head { width: 100%; border: 1.2px solid #000; border-collapse: collapse; margin-bottom: 4mm }
table.head td { vertical-align: middle; padding: 2mm 3mm; font-size: 10pt; line-height: 1.5 }
table.head td.mid { text-align: center; width: 34% }
table.head td.mid img { max-height: 18mm; max-width: 40mm }
.who { display: flex; gap: 6mm; margin-bottom: 3mm; font-size: 10.5pt }
.who span { flex: 1; border-bottom: 1px dotted #000; padding-bottom: 1mm }
.note { font-size: 10pt; margin: 0 0 3mm; padding: 1.5mm 3mm; border: 1px solid #000; border-radius: 2mm; background: #f2f2f2 }
h2 { font-size: 11.5pt; margin: 4mm 0 2mm; padding: 1mm 2mm; background: #e6e6e6; border-radius: 1.5mm }
.q { break-inside: avoid; page-break-inside: avoid; padding: 1.6mm 0 1.8mm; border-bottom: 1px solid #ddd }
.q .t { font-weight: 600 }
.q .n { display: inline-block; min-width: 7mm; font-weight: 700 }
.opts { display: grid; grid-template-columns: repeat(4, 1fr); gap: 1mm 4mm; margin-top: 1mm; padding-inline-start: 7mm }
.opts.tf { grid-template-columns: repeat(4, 1fr) }
.opt b { margin-inline-end: 1.5mm }
.opt.right { font-weight: 700; text-decoration: underline }
.opt.right::after { content: " ✔" }
table.head.ar { direction: ltr; font-size: 10pt }
table.head.ar td { padding: 0.6mm 2mm; line-height: 1.35; font-weight: 700; direction: rtl }
table.head.ar td.val { text-align: center; width: 19% }
table.head.ar td.lab { text-align: right; width: 9.5%; white-space: nowrap }
table.head.ar td.logo { text-align: center; width: 48.5% }
table.head.ar td.logo img { max-height: 21mm; max-width: 45mm }
table.head.ar td.min { text-align: center; width: 23% }
.title { text-align: center; font-weight: 700; font-size: 12.5pt; margin: 0 0 3mm }
"""

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#x27;")

    /** Text of an Arabic paper with its formulas read from the left. */
    private fun drawn(s: String, ar: Boolean) = escape(if (ar) Formula.shown(s) else s)

    private fun img(logo: ByteArray?) = logo?.let { "<img src=\"data:image/png;base64,${android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)}\" alt=\"\">" } ?: ""

    fun header(settings: Settings, quiz: Quiz, logo: ByteArray?): String {
        if (quiz.isArabic) {
            val ministry = settings.lines.take(4)
            val labels = listOf("المدرسة:", "المادة:", "الصف:", "المعلم:")
            val values = listOf(settings.schoolName, quiz.header.subject, quiz.header.grade, settings.teacher)
            val rows = StringBuilder()
            for (i in 0 until 4) {
                rows.append("<tr><td class=\"val\">${escape(values[i])}</td><td class=\"lab\">${labels[i]}</td>")
                if (i == 0) rows.append("<td class=\"logo\" rowspan=\"4\">${img(logo)}</td>")
                rows.append("<td class=\"min\">${escape(ministry.getOrElse(i) { "" })}</td></tr>")
            }
            return "<table class=\"head ar\">$rows</table><div class=\"title\">${drawn(quiz.name, true)}</div>"
        }
        val right = settings.lines.take(4).mapIndexed { i, t -> if (i == 0) "<b>${escape(t)}</b>" else escape(t) }.joinToString("<br>")
        val left = quiz.header.lines.take(4).mapIndexed { i, t -> if (i == 0) "<b>${escape(t)}</b>" else escape(t) }.joinToString("<br>")
        return "<table class=\"head\" dir=\"rtl\"><tr><td style=\"text-align:right\">$right</td><td class=\"mid\">${img(logo)}</td><td style=\"text-align:left\" dir=\"auto\">$left</td></tr></table>"
    }

    fun html(quiz: Quiz, paper: Paper, settings: Settings, logo: ByteArray?, mark: Boolean): String {
        val ar = quiz.language == "ar"
        val letters = if (ar) listOf("أ", "ب", "ج", "د") else listOf("A", "B", "C", "D")
        val tf = if (ar) listOf("صح", "خطأ") else listOf("True", "False")
        val out = StringBuilder("<!DOCTYPE html><html lang=\"${if (ar) "ar" else "en"}\" dir=\"${if (ar) "rtl" else "ltr"}\"><head><meta charset=\"utf-8\"><title>${escape(quiz.name)}</title><style>$CSS</style></head><body>")
        out.append(header(settings, quiz, logo))
        if (mark) out.append("<div class=\"note\"><b>${if (ar) "نموذج الإجابة" else "Answer key"}</b> — ${drawn(quiz.name, ar)} (${quiz.code})</div>")
        else {
            out.append("<div class=\"who\"><span>${if (ar) "اسم الطالب:" else "Student's name:"}</span><span style=\"flex:.45\">${if (ar) "الفصل:" else "Class:"}</span></div>")
            out.append("<div class=\"note\">${if (ar) "أجب في ورقة الإجابة بتظليل دائرة واحدة لكل سؤال." else "Answer on the answer sheet: fill one circle per question."}</div>")
        }
        val sections = HashMap<Int, String>(); quiz.sections.forEach { sections[it.from] = it.name }
        paper.questions.forEachIndexed { i, q ->
            val n = i + 1
            sections[n]?.let { out.append("<h2>${drawn(it, ar)}</h2>") }
            val opts = if (q.kind == Kind.MCQ) q.options else tf
            val cells = opts.take(4).mapIndexed { j, o -> "<div class=\"opt${if (mark && j == q.answer) " right" else ""}\"><b>${letters[j]})</b>${drawn(o, ar)}</div>" }.joinToString("")
            out.append("<div class=\"q\"><div class=\"t\"><span class=\"n\">$n.</span> ${drawn(q.text, ar)}</div><div class=\"opts${if (q.kind == Kind.TF) " tf" else ""}\">$cells</div></div>")
        }
        out.append("<p style=\"text-align:center;margin-top:5mm;font-weight:600\">${if (ar) "انتهت الأسئلة، بالتوفيق" else "End of the questions. Good luck!"}</p></body></html>")
        return out.toString()
    }

    /**
     * A group's follow-up paper: the exercises and the quiz for the students (no answers, no mistake), or the teacher's
     * copy with the activity and the answers. No student is named.
     */
    fun lesson(l: Lesson, quiz: Quiz, settings: Settings, logo: ByteArray?, teacher: Boolean): String {
        val ar = quiz.isArabic
        val title = LessonRules.title(l, quiz.language)
        val letters = if (ar) Grading.arabicLetters else Grading.letters
        fun text(s: String) = drawn(s, ar).replace("\n", "<br>")
        val out = StringBuilder("<!DOCTYPE html><html lang=\"${if (ar) "ar" else "en"}\" dir=\"${if (ar) "rtl" else "ltr"}\"><head><meta charset=\"utf-8\"><title>${escape(title)}</title><style>$CSS</style></head><body>")
        out.append(header(settings, quiz.copy(name = title, header = quiz.header.copy(title = title)), logo))
        if (teacher) {
            out.append("<div class=\"note\"><b>${if (ar) "نسخة المعلم" else "Teacher's copy"}</b>")
            if (l.mistake.isNotEmpty()) out.append(" — ${if (ar) "الخطأ المتكرر:" else "Repeated mistake:"} ${drawn(l.mistake, ar)}")
            out.append("</div><h2>${if (ar) "نشاط ${LessonRules.MINUTES} دقائق" else "${LessonRules.MINUTES}-minute activity"}</h2><p>${text(l.activity)}</p>")
        } else out.append("<div class=\"who\"><span>${if (ar) "اسم الطالب:" else "Student's name:"}</span></div>")
        out.append("<h2>${if (ar) "التمارين" else "Exercises"}</h2>")
        l.exercises.forEachIndexed { i, e ->
            out.append("<div class=\"q\"><div class=\"t\"><span class=\"n\">${i + 1}.</span> ${text(e.text)}</div>")
            out.append(if (teacher) "<div><b>${if (ar) "الإجابة:" else "Answer:"}</b> ${text(e.answer)}</div></div>" else "<div style=\"height:22mm\"></div></div>")
        }
        out.append("<h2>${if (ar) "اختبار المتابعة" else "Follow-up quiz"}</h2>")
        l.quiz.forEachIndexed { i, q ->
            val cells = q.options.take(4).mapIndexed { j, o -> "<div class=\"opt${if (teacher && j == q.answer) " right" else ""}\"><b>${letters[j]})</b>${drawn(o, ar)}</div>" }.joinToString("")
            out.append("<div class=\"q\"><div class=\"t\"><span class=\"n\">${i + 1}.</span> ${drawn(q.text, ar)}</div><div class=\"opts\">$cells</div></div>")
        }
        return out.append("</body></html>").toString()
    }
}

/** The system print dialog (a printer, or «Save as PDF»), for a PDF file or for HTML laid out by WebView. */
object Printing {
    fun printPdf(context: Context, file: File, title: String) {
        val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(title, object : PrintDocumentAdapter() {
            override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                cb.onLayoutFinished(PrintDocumentInfo.Builder(file.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
            }
            override fun onWrite(pages: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
                runCatching {
                    file.inputStream().use { input -> ParcelFileDescriptor.AutoCloseOutputStream(dest).use { input.copyTo(it) } }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }.onFailure { cb.onWriteFailed(it.message) }
            }
        }, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
    }

    /** The pages of a PDF as pictures for the screen, one by one; a class's sheets differ in the name alone, so a few are enough. */
    fun pages(file: File, most: Int = 6, onPage: (Bitmap) -> Unit) {
        android.graphics.pdf.PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            for (i in 0 until minOf(r.pageCount, most)) r.openPage(i).use { p ->
                val bmp = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                onPage(bmp)
            }
        }
    }

    /** Lays the HTML out in a WebView, then opens the print dialog (A4). The WebView must stay alive until then. */
    fun printHtml(context: Context, html: String, title: String, onReady: (WebView) -> Unit = {}) {
        val web = WebView(context)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
                pm.print(title, view.createPrintDocumentAdapter(title), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
                onReady(view)
            }
        }
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}

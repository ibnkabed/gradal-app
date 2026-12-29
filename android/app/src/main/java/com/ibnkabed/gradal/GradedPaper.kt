package com.ibnkabed.gradal

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import java.io.ByteArrayOutputStream

/**
 * The self-grading question paper: the questions with a bubble at every option, so the student answers on the paper
 * itself and the camera grades it. The frame comes from shared/paper-layout.json; the barcode carries the paper's code
 * and, as its version, the page (0-3). The bubbles' places are returned with the PDF and kept in the quiz (PaperSheet),
 * and the reader reads them there. The same page as ios/Gradal/Paper/GradedPaperPDF.swift, in this phone's own font.
 */
object GradedPaperPDF {
    const val MAX_PAGES = 4
    /** The text column, clear of the markers and the barcode, in page millimetres. */
    private const val LEFT = 22.0; private const val RIGHT = 188.0
    private const val FIRST_TOP = 35.0; private const val NEXT_TOP = 16.0; private const val BOTTOM = 283.0
    private val sizes = listOf(11.5, 10.5, 9.5, 8.5)
    private const val NUMBER_W = 8.5; private const val BUBBLE_GAP = 1.6; private const val COLUMN_GAP = 3.0
    private const val K = AnswerSheetPDF.K
    private val grey = 0xFF737373.toInt(); private val ring = 0xFF4D4D4D.toInt()
    private val hair = 0xFFD1D1D1.toInt(); private val band = 0xFFE6E6E6.toInt(); private val letter = 0xFFA8A8A8.toInt()

    class Made(val pdf: ByteArray, val sheet: PaperSheet)

    private class Texts(val name: String, val cls: String, val note: String, val letters: List<String>, val tf: List<String>)
    private fun texts(language: String) = if (language == "ar")
        Texts("اسم الطالب:", "الفصل:", "ظلّل دائرة واحدة لكل سؤال تظليلًا كاملًا، وامسح الخطأ جيدًا.", Grading.arabicLetters, listOf("صح", "خطأ"))
    else Texts("Student's name:", "Class:", "Fill one circle per question completely, and erase mistakes well.", Grading.letters, listOf("True", "False"))

    /** Text wrapped to a width: its lines and their height, in millimetres. */
    private class Block(val lines: List<String>, val sizeMm: Double, val bold: Boolean, val rtl: Boolean) {
        val pitch = sizeMm * 1.42
        val height get() = lines.size * pitch
    }

    /** Lines are broken at twenty times their size: StaticLayout measures in whole units. */
    private const val FINE = 20

    private fun block(text: String, size: Double, bold: Boolean, rtl: Boolean, width: Double): Block {
        val mm = size / K
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            isLinearText = true; isSubpixelText = true
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textSize = (mm * FINE).toFloat()
        }
        val b = StaticLayout.Builder.obtain(text, 0, text.length, paint, ((width - 0.2) * FINE).toInt())
            .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).setIncludePad(false)
        if (Build.VERSION.SDK_INT >= 28) b.setUseLineSpacingFromFallbacks(false)
        val layout = b.build()
        // broken on the text itself, so the bubbles stay where they are; then each line with its formulas read from the left
        if (rtl) return Block(Formula.rows(text, (0 until layout.lineCount).map { n ->
            val from = layout.getLineStart(n); from to from + text.substring(from, layout.getLineEnd(n)).trimEnd().length
        }), mm, bold, true)
        // the mark gives each line the paper's own direction, whatever its first word is
        return Block((0 until layout.lineCount).map { "\u200E" + text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trimEnd() }, mm, bold, false)
    }

    /** The block with its leading edge at x (its right edge on a right-to-left paper) and its top at y. */
    private fun draw(c: MmCanvas, b: Block, x: Double, y: Double) = b.lines.forEachIndexed { i, line ->
        c.text(line, x, y + (i + 0.5) * b.pitch, b.sizeMm, if (b.rtl) MmCanvas.Anchor.END else MmCanvas.Anchor.START, b.bold, vCenter = true)
    }

    private class Option(val text: Block, val x: Double, val y: Double)      // y from the question's top
    private sealed class Item(val height: Double) {
        class Section(val b: Block) : Item(b.height + 5.0)
        class Q(val index: Int, val stem: Block, val options: List<Option>, height: Double) : Item(height)
    }
    private class Placed(val y: Double, val item: Item)

    /** The questions at one text size, over as many pages as they need. A section's title stays with its first question. */
    private fun lay(quiz: Quiz, paper: Paper, size: Double, start: Double, r: Double): List<List<Placed>> {
        val rtl = quiz.isArabic; val t = texts(quiz.language)
        val dir = if (rtl) -1.0 else 1.0
        val edge = if (rtl) RIGHT else LEFT
        val inner = RIGHT - LEFT - NUMBER_W
        val titles = quiz.sections.associate { it.from to it.name }
        val pages = arrayListOf(ArrayList<Placed>())
        var y = start
        paper.questions.forEachIndexed { i, q ->
            val group = ArrayList<Item>()
            titles[i + 1]?.takeIf { it.isNotEmpty() }?.let { group += Item.Section(block(it, size, true, rtl, RIGHT - LEFT - 4)) }
            val stem = block(q.text, size, true, rtl, inner)
            val words = if (q.kind == Kind.MCQ) q.options.take(4) else t.tf
            var columns = 1
            var cells = emptyList<Block>()
            for (n in listOf(4, 2, 1)) {
                val cell = (inner - (n - 1) * COLUMN_GAP) / n
                cells = words.map { block(it, size, false, rtl, cell - 2 * r - BUBBLE_GAP) }
                columns = n
                if ((cells.maxOfOrNull { it.lines.size } ?: 0) <= (if (n == 4) 1 else if (n == 2) 2 else Int.MAX_VALUE)) break
            }
            val cell = (inner - (columns - 1) * COLUMN_GAP) / columns
            var top = stem.height + 0.8
            val options = ArrayList<Option>()
            for (part in cells.chunked(columns)) {
                part.forEachIndexed { c, b -> options += Option(b, edge + dir * (NUMBER_W + c * (cell + COLUMN_GAP)), top) }
                top += maxOf(part.maxOf { it.height }, 2 * r + 1.0) + 0.6
            }
            group += Item.Q(i, stem, options, top + 2.4)
            if (y + group.sumOf { it.height } > BOTTOM && pages.last().isNotEmpty()) { pages += ArrayList<Placed>(); y = NEXT_TOP + 10 }
            for (item in group) { pages.last() += Placed(y, item); y += item.height }
        }
        return pages
    }

    /** The paper and the places of its bubbles; null when its questions do not fit in the pages the barcode can say. */
    fun make(quiz: Quiz, paper: Paper, settings: Settings, layout: SheetLayouts, code: Int, logo: android.graphics.Bitmap?): Made? {
        if (paper.questions.isEmpty() || paper.questions.size != quiz.questionCount) return null
        val r = layout.bubbleDiameterMm / 2
        val rtl = quiz.isArabic; val t = texts(quiz.language)
        val title = block(quiz.name, 12.5, true, rtl, RIGHT - LEFT)
        val bodyTop = FIRST_TOP + title.height + 16.5
        val tries = sizes.map { it to lay(quiz, paper, it, bodyTop, r) }
        // two pages at the largest size that allows it; a longer test keeps a readable size
        val (size, pages) = tries.firstOrNull { it.second.size <= 2 } ?: tries.firstOrNull { it.second.size <= MAX_PAGES } ?: return null

        val doc = PdfDocument()
        val places = MutableList(paper.questions.size) { PaperSheet.Place(1, emptyList()) }
        val edge = if (rtl) RIGHT else LEFT; val dir = if (rtl) -1.0 else 1.0
        val anchor = if (rtl) MmCanvas.Anchor.END else MmCanvas.Anchor.START
        pages.forEachIndexed { n, items ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(Math.round(layout.pageWidthMm * K).toInt(), Math.round(layout.pageHeightMm * K).toInt(), n + 1).create())
            page.canvas.scale(K.toFloat(), K.toFloat())
            val c = MmCanvas(page.canvas)
            c.fillRect(0.0, 0.0, layout.pageWidthMm, layout.pageHeightMm, Color.WHITE)
            frame(c, layout, code, n)
            var nameY = NEXT_TOP + 2.0
            if (n == 0) {
                AnswerSheetPDF.header(c, layout.print.headerBox, settings, quiz, logo)
                if (title.lines.size == 1) c.text(title.lines[0], (LEFT + RIGHT) / 2, FIRST_TOP + title.pitch / 2, title.sizeMm, MmCanvas.Anchor.MIDDLE, true, vCenter = true)
                else draw(c, title, edge, FIRST_TOP)
                nameY = FIRST_TOP + title.height + 4.0
                c.text(t.note, edge, nameY + 7.6, 3.1, anchor, color = grey, vCenter = true)
            }
            fun line(label: String, from: Double, to: Double, w: Double) {
                c.text(label, from, nameY, 3.8, anchor, true, vCenter = true)
                c.dotted(from + dir * w, nameY + 2, to)
            }
            line(t.name, edge, if (rtl) LEFT + 58 else RIGHT - 58, if (rtl) 26.0 else 32.0)
            line(t.cls, if (rtl) LEFT + 53 else RIGHT - 53, if (rtl) LEFT else RIGHT, 13.0)

            for (placed in items) when (val item = placed.item) {
                is Item.Section -> {
                    c.fillRound(LEFT, placed.y + 1.0, RIGHT - LEFT, item.b.height + 1.6, 1.4, band)
                    draw(c, item.b, edge + dir * 2, placed.y + 1.8)
                }
                is Item.Q -> {
                    draw(c, block("${item.index + 1}.", size, true, rtl, NUMBER_W), edge, placed.y)
                    draw(c, item.stem, edge + dir * NUMBER_W, placed.y)
                    val bubbles = item.options.mapIndexed { j, o ->
                        val cx = o.x + dir * r; val cy = placed.y + o.y + o.text.pitch / 2
                        c.ring(cx, cy, r, ring, 0.22)
                        c.text(t.letters[j], cx, cy, 2.2, MmCanvas.Anchor.MIDDLE, color = letter, vCenter = true)
                        draw(c, o.text, o.x + dir * (2 * r + BUBBLE_GAP), placed.y + o.y)
                        listOf(SheetGeometry.r3(cx), SheetGeometry.r3(cy))
                    }
                    places[item.index] = PaperSheet.Place(n + 1, bubbles)
                    c.line(LEFT, placed.y + item.height - 1.2, RIGHT, placed.y + item.height - 1.2, hair, 0.2)
                }
            }
            if (pages.size > 1) c.text("${n + 1} / ${pages.size}", (LEFT + RIGHT) / 2, 288.5, 3.2, MmCanvas.Anchor.MIDDLE, color = grey, vCenter = true)
            doc.finishPage(page)
        }
        val pdf = ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
        return Made(pdf, PaperSheet(code, layout.version, pages.size, places))
    }

    private fun frame(c: MmCanvas, l: SheetLayouts, code: Int, page: Int) {
        fun fill(p: List<Double>, w: Double, h: Double) = c.fillRect(p[0] - w / 2, p[1] - h / 2, w, h, Color.BLACK)
        l.markerCenters.forEach { fill(it, l.markerSizeMm, l.markerSizeMm) }
        fill(l.orientCenter, l.orientSizeMm, l.orientSizeMm)
        SheetBarcode.encode(code, page, l)?.zip(l.barcode.cells)?.forEach { (bit, cell) -> if (bit != 0) fill(cell, l.barcode.cellMm[0], l.barcode.cellMm[1]) }
    }
}

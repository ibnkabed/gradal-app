package com.ibnkabed.gradal

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

/** The grade reports of a quiz, as .xlsx and as a PDF for printing and sharing (ios/Gradal/Record/GradeReports.swift). */
enum class ReportKind(val title: String) { TOTAL("المجموع"), SECTIONS("الأقسام"), QUESTIONS("الأسئلة") }

class GradeReport(val quizName: String, val questionMax: List<Double>, sections: List<RecordSection>, val classes: List<RecordClass>) {
    val max get() = questionMax.sum()
    /** Sections inside the quiz's questions only, in the quiz's order. */
    val sections = sections.filter { it.from in 1..it.to && it.to <= questionMax.size }

    private fun part(v: List<Double>, s: RecordSection) = v.subList(s.from - 1, s.to).sum()

    /** Header row texts; a section or total column names its maximum: «القراءة (10)». */
    fun header(kind: ReportKind): List<String> = listOf("ID", "اسم الطالب") + when (kind) {
        ReportKind.SECTIONS -> sections.map { "${it.name} (${fmt(part(questionMax, it))})" }
        ReportKind.TOTAL -> emptyList()
        ReportKind.QUESTIONS -> questionMax.indices.map { "${it + 1}" }
    } + "المجموع (${fmt(max)})"

    /** The numbers after the name, the total last; null = no paper (the row stays empty, never a zero). */
    fun values(kind: ReportKind, student: RecordStudent): List<Double>? {
        val points = student.points ?: return null
        val all = questionMax.indices.map { points.getOrElse(it) { 0.0 } }
        return when (kind) { ReportKind.SECTIONS -> sections.map { part(all, it) }; ReportKind.TOTAL -> emptyList(); ReportKind.QUESTIONS -> all } + all.sum()
    }

    fun workbook(kind: ReportKind): ByteArray {
        val head = header(kind); val middle = head.size - 3
        val widths = listOf(8.0, 34.0) + List(middle) { if (kind == ReportKind.QUESTIONS) 5.0 else 16.0 } + 14.0
        return XLSXWriter.workbook(classes.map { cls ->
            val rows = arrayListOf(head.mapIndexed { i, s -> if (kind == ReportKind.QUESTIONS && i in 2 until head.size - 1) XCell.Num(s.toDouble()) else XCell.Text(s) })
            cls.students.forEach { st ->
                val id = st.gradalId.toIntOrNull()?.let { XCell.Num(it.toDouble()) } ?: if (st.gradalId.isEmpty()) XCell.Empty else XCell.Text(st.gradalId)
                rows += listOf(id, XCell.Text(st.name)) + (values(kind, st)?.map { XCell.Num(it) } ?: List(middle + 1) { XCell.Empty })
            }
            XSheet(cls.name, true, widths, 13.0, rows, true)
        })
    }

    /** A4, right to left, each class on its own page (or pages); the per-question report lies on its side. */
    fun pdf(kind: ReportKind): ByteArray {
        val wide = kind == ReportKind.QUESTIONS
        val w = if (wide) 842 else 595; val h = if (wide) 595 else 842
        val margin = 36f; val headHeight = 24f; val titleHeight = 46f
        val rowHeight = if (wide) 15.5f else 21f; val size = if (wide) 8f else 11f
        val head = header(kind); val middle = head.size - 3
        val area = w - 2 * margin
        val idW = if (wide) 28f else 44f; val totalW = if (wide) 58f else 90f
        val nameW = if (middle == 0) area - idW - totalW else if (wide) 150f else (area - idW - totalW - middle * 80f).coerceIn(130f, 200f)
        val cell = if (middle == 0) 0f else (area - idW - totalW - nameW) / middle
        val widths = listOf(idW, nameW) + List(middle) { cell } + totalW
        val perPage = maxOf(1, ((h - 2 * margin - titleHeight - headHeight) / rowHeight).toInt())
        val doc = PdfDocument()
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isLinearText = true; isSubpixelText = true }
        val box = Paint().apply { style = Paint.Style.STROKE; color = Color.rgb(153, 153, 153); strokeWidth = 0.5f }
        val shade = Paint().apply { color = Color.rgb(232, 237, 244) }
        var number = 0
        for (cls in classes) {
            val parts = cls.students.chunked(perPage).ifEmpty { listOf(emptyList()) }
            parts.forEachIndexed { n, part ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, ++number).create())
                val c = page.canvas
                fun put(s: String, x0: Float, x1: Float, y0: Float, y1: Float, pt: Float, bold: Boolean) {
                    text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    text.textSize = pt
                    val long = text.measureText(s)
                    if (long > x1 - x0) text.textSize = pt * (x1 - x0) / long
                    c.drawText(s, (x0 + x1) / 2, (y0 + y1) / 2 - (text.ascent() + text.descent()) / 2, text)
                }
                put(quizName, margin, w - margin, margin, margin + 20, 14f, true)
                put("${cls.name} — ${kind.title}" + if (parts.size > 1) " — ${n + 1} / ${parts.size}" else "", margin, w - margin, margin + 22, margin + 40, 11f, false)
                fun row(cells: List<String>, y: Float, tall: Float, header: Boolean) {
                    var x = w - margin
                    widths.forEachIndexed { i, wide ->
                        x -= wide
                        if (header) c.drawRect(x, y, x + wide, y + tall, shade)
                        c.drawRect(x, y, x + wide, y + tall, box)
                        put(cells[i], x + 1.5f, x + wide - 1.5f, y, y + tall, size, header || i == widths.size - 1)
                    }
                }
                var y = margin + titleHeight
                row(head, y, headHeight, true); y += headHeight
                for (st in part) {
                    row(listOf(st.gradalId, st.name) + (values(kind, st)?.map { fmt(it) } ?: (List(middle) { "" } + "—")), y, rowHeight, false)
                    y += rowHeight
                }
                doc.finishPage(page)
            }
        }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }
}

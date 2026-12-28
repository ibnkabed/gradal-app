package com.ibnkabed.gradal

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.time.LocalDate
import java.util.zip.ZipInputStream

data class ImportedStudent(val name: String, val nationalId: String)
data class ImportedClass(val name: String, val students: List<ImportedStudent>)
class StudentsImportError(message: String) : Exception(message)

/** Class lists from a file the teacher already has (Noor's Excel export, its HTML .xls, a CSV) or pasted names: ios/Gradal/Import/StudentsImport.swift. */
object StudentsImport {
    private val nameWords = listOf("اسم الطالب", "اسم الطالبة", "الاسم", "اسم", "name", "student")
    private val classWords = listOf("الفصل", "الشعبة", "الصف", "class", "section")
    private val idWords = listOf("رقم الهوية", "الهوية", "السجل المدني", "رقم الطالب", "national", "id")
    const val LEGACY_XLS = "هذا ملف Excel قديم (xls). افتحه في Excel أو Numbers واحفظه بصيغة xlsx ثم أعد المحاولة."
    const val UNREADABLE = "تعذّرت قراءة الملف. احفظه من Excel بصيغة xlsx ثم أعد المحاولة."

    fun read(data: ByteArray, filename: String, className: String): List<ImportedClass> {
        val rows = try { fileRows(data, filename) } catch (e: StudentsImportError) { throw e } catch (e: Exception) { throw StudentsImportError(UNREADABLE) }
        return fromRows(rows, className)
    }

    fun pasted(text: String, className: String): List<ImportedClass> {
        val strip = " \t-•.0123456789٠١٢٣٤٥٦٧٨٩".toSet()
        val names = lines(text).map { collapse(it).trim { c -> c in strip } }.filter { it.isNotEmpty() }
        if (names.isEmpty()) throw StudentsImportError("الصق الأسماء، اسمًا في كل سطر")
        val cname = className.trim()
        if (cname.isEmpty()) throw StudentsImportError("اكتب اسم الفصل")
        return listOf(ImportedClass(cname, names.map { ImportedStudent(it, "") }))
    }

    fun fileRows(data: ByteArray, filename: String): List<List<String>> {
        if (data.size >= 2 && data[0] == 0x50.toByte() && data[1] == 0x4B.toByte()) return XLSXReader.rows(data).map { r -> r.map(::collapse) }
        val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        if (data.size >= 8 && data.copyOf(8).contentEquals(ole)) throw StudentsImportError(LEGACY_XLS)
        val text = decode(data)
        val head = data.dropWhile { it == 0x20.toByte() || it == 0x09.toByte() || it == 0x0A.toByte() || it == 0x0D.toByte() }
        val startsWithTag = head.firstOrNull() == 0x3C.toByte() || (head.size > 3 && head[0] == 0xEF.toByte() && head[3] == 0x3C.toByte())
        if (startsWithTag || text.take(5000).lowercase().contains("<table")) return htmlRows(text).map { r -> r.map(::collapse) }
        sniff(text.take(4000))?.let { d -> return csvRows(text, d).map { r -> r.map(::collapse) } }
        if (filename.lowercase().endsWith(".csv")) return csvRows(text, ',').map { r -> r.map(::collapse) }
        return lines(text).map { listOf(collapse(it)) }
    }

    /** UTF-8 (with or without a BOM), UTF-16 with a BOM, else Windows Arabic (cp1256). */
    fun decode(data: ByteArray): String {
        if (data.size >= 2 && ((data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte()) || (data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte()))) return String(data, Charsets.UTF_16)
        val decoder = Charsets.UTF_8.newDecoder()
        return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(data)).toString().removePrefix("﻿") }
            .getOrElse { String(data, Charset.forName("windows-1256")) }
    }

    fun lines(text: String) = text.split(Regex("\r\n|[\n\r\u000B\u000C\u001C\u001D\u001E\u0085  ]")).let { if (it.lastOrNull()?.isEmpty() == true) it.dropLast(1) else it }
    fun collapse(s: String) = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /** ٠-٩ and ۰-۹ -> 0-9. */
    fun asciiDigits(s: String) = buildString { for (c in s) append(when (c) { in '٠'..'٩' -> '0' + (c - '٠'); in '۰'..'۹' -> '0' + (c - '۰'); else -> c }) }

    /** <tr> rows of <td>/<th> cells, entities decoded. */
    fun htmlRows(html: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row: MutableList<String>? = null
        var cell: StringBuilder? = null
        val re = Regex("<!--.*?-->|<[!?][^>]*>|<(/?)([a-zA-Z][a-zA-Z0-9]*)[^>]*>|([^<]+)", RegexOption.DOT_MATCHES_ALL)
        var skipUntil: String? = null
        for (m in re.findAll(html)) {
            val closing = m.groupValues[1] == "/"; val tag = m.groupValues[2].lowercase(); val text = m.groupValues[3]
            if (skipUntil != null) { if (closing && tag == skipUntil) skipUntil = null; continue }
            if (text.isNotEmpty()) { cell?.append(decodeEntities(text)); continue }
            if (tag.isEmpty()) continue
            if (!closing) when {
                tag == "tr" -> row = ArrayList()
                (tag == "td" || tag == "th") && row != null -> cell = StringBuilder()
                tag == "script" || tag == "style" -> skipUntil = tag
            } else when {
                (tag == "td" || tag == "th") && cell != null && row != null -> { row!!.add(cell.toString()); cell = null }
                tag == "tr" && row != null -> { rows += row!!; row = null }
            }
        }
        return rows
    }

    fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
        return Regex("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);?").replace(s) { m ->
            val body = m.groupValues[1]
            if (body.startsWith("#")) {
                val code = if (body.length > 1 && (body[1] == 'x' || body[1] == 'X')) body.drop(2).toIntOrNull(16) else body.drop(1).toIntOrNull()
                code?.let { String(Character.toChars(it)) } ?: m.value
            } else named[body.lowercase()] ?: m.value
        }
    }

    fun sniff(sample: String): Char? {
        val sampleLines = lines(sample).filter { it.isNotBlank() }.take(30)
        var best: Char? = null; var bestWith = 0; var bestTotal = 0
        for (d in listOf(',', ';', '\t')) {
            var with = 0; var total = 0
            for (line in sampleLines) {
                var inQuotes = false; var n = 0
                for (ch in line) { if (ch == '"') inQuotes = !inQuotes else if (ch == d && !inQuotes) n++ }
                if (n > 0) with++; total += n
            }
            if ((with > bestWith || (with == bestWith && total > bestTotal)) && with > 0) { best = d; bestWith = with; bestTotal = total }
        }
        return best
    }

    fun csvRows(text: String, d: Char): List<List<String>> {
        val rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val field = StringBuilder()
        var inQuotes = false; var afterQuote = false; var any = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]; i++
            if (inQuotes) { if (ch == '"') { inQuotes = false; afterQuote = true } else field.append(ch); continue }
            if (ch == '"') { if (afterQuote) field.append('"'); inQuotes = true; afterQuote = false; any = true; continue }
            afterQuote = false
            when {
                ch == d -> { row.add(field.toString()); field.clear(); any = true }
                ch == '\n' || ch == '\r' -> {
                    if (ch == '\r' && i < text.length && text[i] == '\n') i++
                    row.add(field.toString()); rows += row; row = ArrayList(); field.clear(); any = false
                }
                else -> { field.append(ch); any = true }
            }
        }
        if (any || field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows += row }
        return rows
    }

    private fun isNameHeader(cell: String): Boolean {
        val t = collapse(cell.lowercase())
        if (t in nameWords) return true
        if (listOf("اسم ال", "الاسم ", "student name", "name ").any { t.startsWith(it) }) return true
        return t == "student name" || t == "full name"
    }

    private fun find(header: List<String>, words: List<String>): Int? {
        val low = header.map { it.lowercase() }
        for (w in words) low.forEachIndexed { i, h -> if (h == w || (w.length > 3 && h.contains(w))) return i }
        return null
    }

    fun looksLikeName(s: String): Boolean {
        var letter = false; var run = 0; var longRun = false
        for (c in s) {
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '؀'..'ۿ') letter = true
            if (Character.isDigit(c)) { run++; if (run >= 3) longRun = true } else run = 0
        }
        return letter && s.trim().split(Regex("\\s+")).size >= 2 && !longRun
    }

    fun isNationalId(s: String) = s.length in 6..12 && s.all { it in '0'..'9' }

    fun fromRows(input: List<List<String>>, className: String): List<ImportedClass> {
        val rows = input.filter { r -> r.any { it.isNotEmpty() } }
        var headerAt: Int? = null; var nameCol = 0; var classCol: Int? = null; var idCol: Int? = null
        for ((i, r) in rows.take(30).withIndex()) {
            val c = r.indexOfFirst(::isNameHeader)
            if (c >= 0) { headerAt = i; nameCol = c; classCol = find(r, classWords); idCol = find(r, idWords); if (idCol == nameCol) idCol = null; break }
        }
        if (headerAt == null) {
            val width = rows.maxOfOrNull { it.size } ?: 0
            val scores = (0 until width).map { c -> rows.count { c < it.size && looksLikeName(it[c]) } }
            val top = scores.maxOrNull() ?: 0
            if (top <= 0) throw StudentsImportError("لم أجد أسماء طلاب في الملف")
            nameCol = scores.indexOf(top); headerAt = -1
        }
        val order = ArrayList<String>(); val classes = HashMap<String, MutableList<ImportedStudent>>()
        for (r in rows.drop(headerAt + 1)) {
            val name = r.getOrElse(nameCol) { "" }
            if (!looksLikeName(name)) continue
            var cname = classCol?.let { r.getOrNull(it) } ?: ""
            if (cname.isEmpty()) cname = className
            cname = collapse(asciiDigits(cname))
            if (cname.isEmpty()) throw StudentsImportError("اكتب اسم الفصل، فالملف لا يذكره")
            val nid = idCol?.let { r.getOrNull(it) }?.let(::asciiDigits) ?: ""
            if (cname !in classes) { order += cname; classes[cname] = ArrayList() }
            classes.getValue(cname) += ImportedStudent(name, if (isNationalId(nid)) nid else "")
        }
        if (order.isEmpty()) throw StudentsImportError("لم أجد أسماء طلاب في الملف")
        return order.map { ImportedClass(it, classes.getValue(it)) }
    }
}

/** The first worksheet of an .xlsx as rows of text (shared strings, inline strings, numbers): ios/Gradal/Import/XLSXReader.swift. */
object XLSXReader {
    fun rows(data: ByteArray): List<List<String>> {
        val parts = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(data)).use { z -> while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory) parts[e.name.trimStart('/')] = z.readBytes() } }
        val rels = parts["xl/_rels/workbook.xml.rels"]?.let(::relations) ?: emptyMap()
        val shared = (parts["xl/sharedStrings.xml"] ?: rels.values.firstOrNull { it.second.endsWith("/sharedStrings") }?.let { parts[resolve(it.first)] })?.let(::sharedStrings) ?: emptyList()
        var sheet: String? = null
        parts["xl/workbook.xml"]?.let { wb -> firstSheetRel(wb)?.let { rid -> rels[rid]?.let { val p = resolve(it.first); if (p in parts) sheet = p } } }
        if (sheet == null) sheet = if ("xl/worksheets/sheet1.xml" in parts) "xl/worksheets/sheet1.xml" else parts.keys.filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }.minOrNull()
        val path = sheet ?: throw StudentsImportError("لا توجد ورقة في ملف Excel")
        return sheetRows(parts.getValue(path), shared)
    }

    fun resolve(target: String, base: String = "xl"): String {
        val parts = if (target.startsWith("/")) ArrayList() else base.split("/").filter { it.isNotEmpty() }.toMutableList()
        for (piece in target.split("/")) { when (piece) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts += piece } }
        return parts.joinToString("/")
    }

    private fun parser(data: ByteArray): XmlPullParser = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false); setInput(ByteArrayInputStream(data), null) }
    private fun local(name: String) = name.substringAfterLast(':')
    private fun attr(p: XmlPullParser, name: String): String? = (0 until p.attributeCount).firstOrNull { p.getAttributeName(it) == name || local(p.getAttributeName(it)) == name && name == "id" }?.let { p.getAttributeValue(it) }

    private fun relations(data: ByteArray): Map<String, Pair<String, String>> {
        val out = HashMap<String, Pair<String, String>>(); val p = parser(data)
        while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && local(p.name) == "Relationship") {
            val id = p.getAttributeValue(null, "Id"); val target = p.getAttributeValue(null, "Target")
            if (id != null && target != null) out[id] = target to (p.getAttributeValue(null, "Type") ?: "")
        }
        return out
    }

    private fun firstSheetRel(data: ByteArray): String? {
        val p = parser(data)
        while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && local(p.name) == "sheet") {
            for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == "id" || p.getAttributeName(i).endsWith(":id")) return p.getAttributeValue(i)
        }
        return null
    }

    private fun sharedStrings(data: ByteArray): List<String> {
        val out = ArrayList<String>(); val p = parser(data)
        var current: StringBuilder? = null; var inText = false; var phonetic = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
            XmlPullParser.START_TAG -> when (local(p.name)) { "si" -> current = StringBuilder(); "rPh" -> phonetic++; "t" -> inText = current != null && phonetic == 0 }
            XmlPullParser.END_TAG -> when (local(p.name)) { "si" -> { out += current?.toString() ?: ""; current = null }; "rPh" -> phonetic = maxOf(0, phonetic - 1); "t" -> inText = false }
            XmlPullParser.TEXT -> if (inText) current?.append(p.text)
        }
        return out
    }

    /** "C12" -> (2, 12). */
    fun reference(ref: String): Pair<Int, Int?>? {
        var column = 0; val digits = StringBuilder()
        for (c in ref) when (c) { in 'A'..'Z' -> column = column * 26 + (c - 'A' + 1); in 'a'..'z' -> column = column * 26 + (c - 'a' + 1); in '0'..'9' -> digits.append(c); '$' -> {}; else -> return null }
        if (column <= 0) return null
        return (column - 1) to digits.toString().toIntOrNull()
    }

    fun number(raw: String): String {
        val t = raw.trim(); val v = t.toDoubleOrNull() ?: return t
        return if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else t
    }

    private fun sheetRows(data: ByteArray, shared: List<String>): List<List<String>> {
        val rows = ArrayList<MutableList<String>>()
        fun ensure(i: Int) { while (rows.size <= i && rows.size < 1_048_576) rows.add(ArrayList()) }
        val p = parser(data)
        var rowIndex = -1; var nextColumn = 0; var cellColumn = 0; var cellType = ""; var inCell = false
        val value = StringBuilder(); val inline = StringBuilder(); var inValue = false; var inInline = false; var phonetic = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
            XmlPullParser.START_TAG -> when (local(p.name)) {
                "row" -> { val r = p.getAttributeValue(null, "r")?.toIntOrNull(); rowIndex = if (r != null && r >= 1) maxOf(r - 1, rowIndex + 1) else rowIndex + 1; nextColumn = 0; ensure(rowIndex) }
                "c" -> {
                    inCell = true; cellType = p.getAttributeValue(null, "t") ?: ""; value.clear(); inline.clear(); cellColumn = nextColumn
                    p.getAttributeValue(null, "r")?.let(::reference)?.let { ref -> cellColumn = ref.first; if (rowIndex < 0 && ref.second != null && ref.second!! >= 1) { rowIndex = ref.second!! - 1; ensure(rowIndex) } }
                }
                "v" -> if (inCell) inValue = true
                "rPh" -> phonetic++
                "t" -> if (inCell && phonetic == 0) inInline = true
            }
            XmlPullParser.END_TAG -> when (local(p.name)) {
                "v" -> inValue = false
                "t" -> inInline = false
                "rPh" -> phonetic = maxOf(0, phonetic - 1)
                "c" -> {
                    inCell = false
                    val text = when (cellType) {
                        "s" -> value.toString().trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                        "inlineStr" -> inline.toString()
                        "str", "e" -> value.toString()
                        "b" -> value.toString().trim().let { if (it.isEmpty()) "" else if (it == "1") "TRUE" else "FALSE" }
                        else -> if (value.isEmpty()) inline.toString() else number(value.toString())
                    }
                    nextColumn = cellColumn + 1
                    if (rowIndex >= 0 && text.isNotEmpty() && cellColumn < 16_384) {
                        ensure(rowIndex)
                        val row = rows[rowIndex]
                        while (row.size <= cellColumn) row += ""
                        row[cellColumn] = text
                    }
                }
            }
            XmlPullParser.TEXT -> if (inValue) value.append(p.text) else if (inInline) inline.append(p.text)
        }
        return rows
    }
}

/** Class lists read from text (a PDF printed by Noor) or from the JSON an AI provider returns: ios/Gradal/Import/StudentsText.swift. */
object StudentsText {
    private val notName = listOf("الفصل", "الصف", "المدرسة", "وزارة", "التعليم", "تقرير", "الطلاب", "الطالب", "اسم", "رقم", "الهوية", "المملكة", "إدارة", "ادارة",
        "مكتب", "الصفحة", "صفحة", "العام", "الدراسي", "الشعبة", "المقرر", "المادة", "المعلم", "التاريخ", "الجنسية", "المرحلة", "سعودي", "سعودية")

    fun classLine(line: String): String? {
        for (label in listOf("الفصل", "الشعبة", "الصف")) {
            val i = line.indexOf(label); if (i < 0) continue
            val rest = StudentsImport.collapse(StudentsImport.asciiDigits(line.substring(i + label.length).trim(' ', ':', '：', '-', '–', '/', '\t')))
            if (rest.isNotEmpty() && rest.length <= 40) return rest
        }
        return null
    }

    fun name(line: String): Pair<String, String>? {
        val digits = StudentsImport.asciiDigits(line)
        val nid = digits.split(Regex("[^0-9]+")).firstOrNull { it.length == 10 && (it.startsWith("1") || it.startsWith("2")) } ?: ""
        val words = ArrayList<String>()
        for (w in line.split(Regex("[\\s|،,.:\\-–()]+")).filter { it.isNotEmpty() }) {
            if (w.all { it in 'ء'..'ي' || it == 'ـ' || it in 'ً'..'ْ' }) words += w
            else if (w.any { it in 'A'..'Z' || it in 'a'..'z' }) return null
        }
        if (words.size !in 3..6) return null
        if (words.any { w -> notName.any { w.contains(it) } }) return null
        return Roster.cleanName(words.joinToString(" ")) to nid
    }

    fun fromText(text: String, className: String): List<ImportedClass> {
        val order = ArrayList<String>(); val classes = HashMap<String, MutableList<ImportedStudent>>()
        var current = StudentsImport.collapse(className); val seen = HashSet<String>()
        for (raw in text.split(Regex("\\R"))) {
            val line = StudentsImport.collapse(raw)
            if (line.isEmpty()) continue
            val cls = classLine(line)
            if (cls != null) { current = cls; continue }
            val person = name(line) ?: continue
            if (current.isEmpty()) throw StudentsImportError("اكتب اسم الفصل، فالملف لا يذكره")
            if (!seen.add(current + "|" + Roster.normalise(person.first))) continue
            if (current !in classes) { order += current; classes[current] = ArrayList() }
            classes.getValue(current) += ImportedStudent(person.first, person.second)
        }
        if (order.isEmpty()) throw StudentsImportError("لم أجد أسماء طلاب في الملف")
        return order.map { ImportedClass(it, classes.getValue(it)) }
    }

    const val PROMPT = "This is a list of school students exported from Noor (the Saudi school system), possibly several classes. " +
        "Return JSON only: {\"classes\":[{\"name\":\"<class as written, e.g. أول متوسط 1>\",\"students\":[{\"name\":\"<full name in Arabic " +
        "exactly as written>\",\"nationalId\":\"<10-digit ID if shown, else empty>\"}]}]} in the list's order. Do not invent or " +
        "translate names; skip headers, teachers and totals."

    fun fromJSON(o: JSONObject, className: String): List<ImportedClass> {
        val out = ArrayList<ImportedClass>()
        for (entry in o.optJSONArray("classes")?.objects() ?: emptyList()) {
            var name = StudentsImport.collapse(StudentsImport.asciiDigits(entry.optString("name")))
            if (name.isEmpty()) name = StudentsImport.collapse(className)
            if (name.isEmpty()) throw StudentsImportError("اكتب اسم الفصل، فالملف لا يذكره")
            val students = (entry.optJSONArray("students")?.objects() ?: emptyList()).mapNotNull { s ->
                val n = Roster.cleanName(s.optString("name")); val nid = StudentsImport.asciiDigits(s.optString("nationalId"))
                if (n.isEmpty()) null else ImportedStudent(n, if (StudentsImport.isNationalId(nid)) nid else "")
            }
            if (students.isNotEmpty()) out += ImportedClass(name, students)
        }
        if (out.isEmpty()) throw StudentsImportError("لم أجد أسماء طلاب في الملف")
        return out
    }

    /** A class list printed to PDF: Gemini reads the PDF itself when linked, else another provider reads its text, else Gradal reads it. */
    suspend fun fromPdf(data: ByteArray, className: String, ai: Ai): List<ImportedClass> {
        val text = runCatching { BookRules.fixArabic(BookText.allText(data)) }.getOrElse { throw StudentsImportError("تعذّر فتح ملف PDF") }
        val hint = if (className.isEmpty()) "" else "\nIf the list does not name its class, use: $className"
        if (ai.linked.any { it.id == "gemini" }) {
            runCatching { fromJSON(ExamMaker.parseJSON(ai.gemini(listOf(data), "application/pdf", PROMPT + hint, "")), className) }.getOrNull()?.let { return it }
        }
        if (ai.linked.isNotEmpty() && text.length > 40) {
            runCatching { fromJSON(ExamMaker.parseJSON(ai.chat(listOf("system" to PROMPT + hint, "user" to text.take(60000)), true, emptySet(), 0.1).first), className) }.getOrNull()?.let { return it }
        }
        return fromText(text, className)
    }
}

data class RosterSummary(val name: String, val prefix: Int, val count: Int, val added: Int, val inactive: Int)
class RosterError(message: String) : Exception(message)

/** Class lists merged into the classes and students (ios/Gradal/Import/Roster.swift): 3-digit IDs, prefix = the class's digit. */
object Roster {
    fun normalise(name: String) = buildString {
        for (c in name) {
            if (c in 'ً'..'ْ' || c == 'ٰ' || c == 'ـ' || c.isWhitespace()) continue
            append(when (c) { 'أ', 'إ', 'آ', 'ٱ' -> 'ا'; 'ة' -> 'ه'; 'ى' -> 'ي'; else -> c })
        }
    }

    fun cleanName(name: String) = name.replace("ـ", "").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    private fun current(c: SchoolClass) = !c.deleted && c.archived == null
    private fun current(s: Student) = !s.deleted && s.archived == null

    fun merge(imported: List<ImportedClass>, classes: MutableList<SchoolClass>, students: MutableList<Student>): List<RosterSummary> {
        val summary = ArrayList<RosterSummary>()
        for (entry in imported) {
            val cname = cleanName(entry.name)
            val people = entry.students.map { cleanName(it.name) to it.nationalId.trim() }.filter { it.first.isNotEmpty() }
            if (cname.isEmpty()) continue
            val key = normalise(cname)
            var ci = classes.indexOfFirst { current(it) && normalise(it.name) == key }
            if (ci < 0) {
                val used = classes.filter { it.archived == null }.map { it.prefix }.toSet()
                val prefix = (1..9).firstOrNull { it !in used } ?: throw RosterError("لا رقم متاح لفصل جديد: الفصول تسعة على الأكثر")
                classes += SchoolClass(name = cname, prefix = prefix); ci = classes.size - 1
            }
            val cls = classes[ci]; val digit = cls.prefix.toString()
            val serials = students.filter { it.archived == null && it.gradalId.length == 3 && it.gradalId.all(Char::isDigit) && it.gradalId.startsWith(digit) }
                .mapNotNull { it.gradalId.drop(1).toIntOrNull() }.toMutableSet()
            val unmatched = students.indices.filter { current(students[it]) && cls.id in students[it].classIds }.toMutableList()
            var added = 0
            people.forEachIndexed { offset, (name, nid) ->
                val order = offset + 1; val nameKey = normalise(name)
                var hit = if (nid.isNotEmpty()) unmatched.indexOfFirst { students[it].nationalId == nid } else -1
                if (hit < 0) hit = unmatched.indexOfFirst { normalise(students[it].name) == nameKey }
                if (hit >= 0) {
                    val i = unmatched.removeAt(hit)
                    students[i] = students[i].copy(order = order, active = true, nationalId = if (nid.isNotEmpty()) nid else students[i].nationalId, name = name)
                } else {
                    val serial = (1..99).firstOrNull { it !in serials } ?: throw RosterError("الفصل $cname تجاوز 99 طالبًا")
                    serials += serial
                    students += Student(classIds = listOf(cls.id), name = name, gradalId = digit + (if (serial < 10) "0" else "") + serial, nationalId = nid.ifEmpty { null }, order = order)
                    added++
                }
            }
            var gone = 0
            for (i in unmatched) if (students[i].active) { students[i] = students[i].copy(active = false); gone++ }
            summary += RosterSummary(cname, cls.prefix, people.size, added, gone)
        }
        return summary
    }

    fun addStudent(rawName: String, rawClass: String, classes: MutableList<SchoolClass>, students: MutableList<Student>): Student {
        val name = cleanName(rawName); val cname = cleanName(rawClass)
        if (name.isEmpty()) throw RosterError("اكتب اسم الطالب")
        if (cname.isEmpty()) throw RosterError("اختر الفصل أو اكتب اسمه")
        val key = normalise(cname)
        if (classes.none { current(it) && normalise(it.name) == key }) merge(listOf(ImportedClass(cname, emptyList())), classes, students)
        val cls = classes.firstOrNull { current(it) && normalise(it.name) == key } ?: throw RosterError("الفصل غير موجود")
        val mine = students.filter { current(it) && cls.id in it.classIds }
        mine.firstOrNull { normalise(it.name) == normalise(name) }?.let { throw RosterError("${it.name} موجود في الفصل برقم ${it.gradalId}") }
        val digit = cls.prefix.toString()
        val used = students.filter { it.archived == null && it.gradalId.length == 3 && it.gradalId.startsWith(digit) }.mapNotNull { it.gradalId.drop(1).toIntOrNull() }.toSet()
        val serial = (1..99).firstOrNull { it !in used } ?: throw RosterError("الفصل ${cls.name} تجاوز 99 طالبًا")
        val s = Student(classIds = listOf(cls.id), name = name, gradalId = digit + (if (serial < 10) "0" else "") + serial, order = (mine.maxOfOrNull { it.order } ?: 0) + 1)
        students += s
        return s
    }

    fun yearLabel(date: LocalDate = LocalDate.now()): String {
        val start = if (date.monthValue <= 9) date.year - 1 else date.year
        return "$start-${start + 1} — $date"
    }

    private fun archive(indices: List<Int>, label: String, classes: MutableList<SchoolClass>, students: MutableList<Student>) {
        val ids = HashSet<String>()
        for (i in indices) { classes[i] = classes[i].copy(archived = label); ids += classes[i].id }
        classes.filter { !it.deleted && it.archived != null }.forEach { ids += it.id }
        for (i in students.indices) {
            val s = students[i]
            if (current(s) && s.classIds.isNotEmpty() && ids.containsAll(s.classIds)) students[i] = s.copy(archivedActive = s.active, archived = label, active = false)
        }
    }

    fun archiveAll(classes: MutableList<SchoolClass>, students: MutableList<Student>) = archive(classes.indices.filter { current(classes[it]) }, yearLabel(), classes, students)

    fun archiveClass(id: String, classes: MutableList<SchoolClass>, students: MutableList<Student>) {
        val i = classes.indexOfFirst { current(it) && it.id == id }
        if (i < 0) throw RosterError("الفصل غير موجود")
        archive(listOf(i), yearLabel(), classes, students)
    }
}

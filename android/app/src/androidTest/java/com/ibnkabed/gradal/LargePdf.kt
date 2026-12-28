package com.ibnkabed.gradal

import java.io.File
import java.io.OutputStream
import java.util.Random

/** A large PDF like a school book's: every page carries a heavy picture; a page whose number divides by 3 has real
 *  text, and the others have shapes only, as when a publisher turns the letters into drawings. */
object LargePdf {
    fun write(file: File, pages: Int, imageBytes: Int) = file.outputStream().buffered(1 shl 20).use { raw ->
        var at = 0L
        val offsets = ArrayList<Long>()
        val out = object : OutputStream() {
            override fun write(b: Int) { raw.write(b); at++ }
            override fun write(b: ByteArray, off: Int, len: Int) { raw.write(b, off, len); at += len }
        }
        fun put(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        fun obj(body: () -> Unit) { offsets += at; put("${offsets.size} 0 obj\n"); body(); put("\nendobj\n") }
        fun stream(dict: String, data: ByteArray) { put("<<$dict/Length ${data.size}>>\nstream\n"); out.write(data); put("\nendstream") }
        val width = 500
        val height = imageBytes / 3 / width
        val pixels = ByteArray(width * height * 3)
        val random = Random(7)
        put("%PDF-1.4\n")
        obj { put("<</Type/Catalog/Pages 2 0 R>>") }
        obj { put("<</Type/Pages/Count $pages/Kids[${(0 until pages).joinToString(" ") { "${4 + it * 3} 0 R" }}]>>") }
        obj { put("<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>") }
        for (p in 1..pages) {
            val id = 4 + (p - 1) * 3
            obj { put("<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents ${id + 1} 0 R/Resources<</Font<</F1 3 0 R>>/XObject<</Im1 ${id + 2} 0 R>>>>>>") }
            val drawn = if (p % 3 == 0) (0 until 20).joinToString("") { "BT /F1 12 Tf 40 ${800 - it * 18} Td (Page $p line $it: roots take in water and leaves make food from light.) Tj ET\n" }
                else (0 until 20).joinToString("") { "40 ${800 - it * 18} ${200 + it * 9} 8 re f\n" }
            obj { stream("", ("q 400 0 0 300 90 60 cm /Im1 Do Q\n$drawn").toByteArray(Charsets.ISO_8859_1)) }
            random.nextBytes(pixels)
            obj { stream("/Type/XObject/Subtype/Image/Width $width/Height $height/ColorSpace/DeviceRGB/BitsPerComponent 8", pixels) }
        }
        val xref = at
        put("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { put("%010d 00000 n \n".format(java.util.Locale.ROOT, it)) }
        put("trailer\n<</Size ${offsets.size + 1}/Root 1 0 R>>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }
}

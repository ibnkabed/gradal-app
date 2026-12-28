package com.ibnkabed.gradal

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** shared/sheet-layouts.json, decoded. Units are millimetres on an A4 portrait page. */
class SheetLayouts(o: JSONObject) {
    class Print(val headerBox: List<Double>, val nameBox: List<Double>, val infoAt: List<Double>, val idLabelAt: List<Double>, val idBoxesY: List<Double>)
    class Barcode(val bits: Int, val cells: List<List<Double>>, val cellMm: List<Double>, val codeBits: Int, val versionBits: Int, val crcBits: Int, val crcPoly: Int)

    val version = o.getInt("version")
    val pageWidthMm = o.getJSONObject("page").getDouble("widthMm")
    val pageHeightMm = o.getJSONObject("page").getDouble("heightMm")
    val markerSizeMm = o.getJSONObject("markers").getDouble("sizeMm")
    val markerCenters = points2(o.getJSONObject("markers").getJSONArray("centers"))
    val orientCenter = nums(o.getJSONObject("orientationMark").getJSONArray("center"))
    val orientSizeMm = o.getJSONObject("orientationMark").getDouble("sizeMm")
    val whiteProbes = points2(o.getJSONArray("whiteProbes"))
    val barcode = o.getJSONObject("barcode").let { b ->
        Barcode(b.getInt("bits"), points2(b.getJSONArray("cells")), nums(b.getJSONArray("cellMm")), b.getInt("codeBits"), b.getInt("versionBits"), b.getInt("crcBits"), b.getInt("crcPoly"))
    }
    val bubbleDiameterMm = o.getDouble("bubbleDiameterMm")
    val choices = o.getJSONArray("choices").let { a -> (0 until a.length()).map { a.getString(it) } }
    // the question paper (paper-layout.json) has no ID block and no grid of its own
    val idDigits = o.optInt("idDigits")
    val idBubbles = o.optJSONArray("idBubbles")?.let { points3(it) } ?: emptyList()
    val questionBubbles = o.optJSONArray("questionBubbles")?.let { points3(it) } ?: emptyList()
    val print = o.getJSONObject("print").let { p ->
        fun at(key: String) = p.optJSONArray(key)?.let { nums(it) } ?: emptyList()
        Print(at("headerBox"), at("nameBox"), at("infoAt"), at("idLabelAt"), at("idBoxesY"))
    }

    companion object {
        private fun nums(a: JSONArray) = (0 until a.length()).map { a.getDouble(it) }
        private fun points2(a: JSONArray) = (0 until a.length()).map { nums(a.getJSONArray(it)) }
    }
}

/** 8-bit grayscale image, row-major (0 black .. 255 white). */
class GrayImage(val width: Int, val height: Int, val pixels: ByteArray) {
    fun at(i: Int) = pixels[i].toInt() and 0xFF
}

data class Pt(val x: Double, val y: Double) {
    constructor(pair: List<Double>) : this(pair.getOrElse(0) { 0.0 }, pair.getOrElse(1) { 0.0 })
    companion object { fun dist(a: Pt, b: Pt) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y)) }
}

/** 3x3 projective map, row-major, m[8] == 1. Maps page mm -> image px in the reader. */
class Homography(val m: DoubleArray) {
    fun apply(x: Double, y: Double): Pt {
        val w = m[6] * x + m[7] * y + m[8]
        return Pt((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }
    fun apply(p: Pt) = apply(p.x, p.y)

    companion object {
        /** dst ~ H * src for four point pairs (direct linear solve, h33 = 1), like omr.homography. */
        fun make(src: List<Pt>, dst: List<Pt>): Homography? {
            if (src.size != 4 || dst.size != 4) return null
            val a = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val x = src[i].x; val y = src[i].y; val u = dst[i].x; val v = dst[i].y
                a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            for (col in 0 until 8) {
                var pivot = col
                for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
                if (abs(a[pivot][col]) < 1e-12) return null
                if (pivot != col) { val t = a[pivot]; a[pivot] = a[col]; a[col] = t }
                val p = a[col][col]
                for (r in 0 until 8) {
                    if (r == col) continue
                    val f = a[r][col] / p
                    if (f != 0.0) for (c in col until 9) a[r][c] -= f * a[col][c]
                }
            }
            val h = DoubleArray(9)
            for (i in 0 until 8) h[i] = a[i][8] / a[i][i]
            h[8] = 1.0
            return Homography(h)
        }
    }
}

/** One read of a Gradal answer sheet. */
class SheetRead(val corners: List<Pt>, val homography: Homography, val quizCode: Int, val version: Int, val studentId: String,
                val answers: List<String>, val darkness: List<List<Double>>)

/** Port of ios/Gradal/OMR/SheetReader.swift (itself a port of pc/omr.py): same constants, same steps, same decisions. */
object SheetReader {
    const val WORK_LONG_SIDE = 800
    const val THRESH_RATIO = 0.72
    const val MIN_MARKER_FRAC = 0.008
    const val MAX_MARKER_FRAC = 0.07
    const val MIN_FILL = 0.60
    const val MAX_AREA_SPREAD = 3.5
    const val MAX_CANDIDATES = 24
    const val INNER_RADIUS = 0.55
    const val MARK_DARKNESS = 0.35
    const val MARK_RELATIVE = 0.60
    const val ORIENT_DARKNESS = 0.45
    const val BAR_DARKNESS = 0.40
    const val MAX_QUADS_TRIED = 40
    const val MARGIN_LIGHT = 0.25
    const val MARGIN_SHARE = 0.85

    fun polygonArea(pts: List<Pt>): Double {
        var s = 0.0
        for (i in pts.indices) { val a = pts[i]; val b = pts[(i + 1) % pts.size]; s += a.x * b.y - b.x * a.y }
        return s / 2.0
    }

    fun isConvex(pts: List<Pt>): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val p1 = pts[i]; val p2 = pts[(i + 1) % 4]; val p3 = pts[(i + 2) % 4]
            val cross = (p2.x - p1.x) * (p3.y - p2.y) - (p2.y - p1.y) * (p3.x - p2.x)
            if (cross == 0.0) return false
            val s = if (cross > 0) 1 else -1
            if (sign != 0 && s != sign) return false
            sign = s
        }
        return true
    }

    class Small(val width: Int, val height: Int, val pixels: FloatArray, val factor: Double)

    /** Integer box average so the long side is at most longSide. */
    fun downscale(gray: GrayImage, longSide: Int): Small {
        val f = max(1, ceil(max(gray.width, gray.height).toDouble() / longSide).toInt())
        if (f == 1) return Small(gray.width, gray.height, FloatArray(gray.pixels.size) { gray.at(it).toFloat() }, 1.0)
        val ww = gray.width / f; val hh = gray.height / f
        val out = FloatArray(ww * hh)
        val div = (f * f).toFloat()
        for (y in 0 until hh) for (x in 0 until ww) {
            var s = 0
            for (dy in 0 until f) { val row = (y * f + dy) * gray.width + x * f; for (dx in 0 until f) s += gray.at(row + dx) }
            out[y * ww + x] = s / div
        }
        return Small(ww, hh, out, f.toDouble())
    }

    /** Adaptive threshold via an integral image: dark if pixel < local mean * threshRatio. */
    fun darkMask(img: FloatArray, w: Int, h: Int): BooleanArray {
        val win = max(15, (max(h, w) / 12) or 1)
        val half = win / 2
        val stride = w + 1
        val ii = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0.0
            for (x in 0 until w) { rowSum += img[y * w + x]; ii[(y + 1) * stride + x + 1] = ii[y * stride + x + 1] + rowSum }
        }
        val mask = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(y - half, 0); val y1 = min(y + half + 1, h)
            for (x in 0 until w) {
                val x0 = max(x - half, 0); val x1 = min(x + half + 1, w)
                val total = ii[y1 * stride + x1] - ii[y0 * stride + x1] - ii[y1 * stride + x0] + ii[y0 * stride + x0]
                val count = ((y1 - y0) * (x1 - x0)).toDouble()
                mask[y * w + x] = img[y * w + x] < (total / count) * THRESH_RATIO
            }
        }
        return mask
    }

    class Blob(var area: Int, var sx: Double, var sy: Double, var x0: Int, var x1: Int, var y0: Int, var y1: Int)

    /** 8-connected blobs, two-pass union-find. */
    fun components(mask: BooleanArray, w: Int, h: Int): List<Blob> {
        val labels = IntArray(w * h)
        var parent = IntArray(1024); parent[0] = 0
        var next = 1
        fun find(start: Int): Int {
            var a = start
            while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }
            return a
        }
        val ndy = intArrayOf(-1, -1, -1, 0); val ndx = intArrayOf(-1, 0, 1, -1)
        for (y in 0 until h) for (x in 0 until w) {
            if (!mask[y * w + x]) continue
            var best = 0
            for (k in 0 until 4) {
                val yy = y + ndy[k]; val xx = x + ndx[k]
                if (yy >= 0 && xx >= 0 && xx < w) {
                    var l = labels[yy * w + xx]
                    if (l != 0) {
                        l = find(l)
                        if (best == 0) best = l
                        else if (l != best) { val lo = min(l, best); val hi = max(l, best); parent[hi] = lo; best = lo }
                    }
                }
            }
            if (best == 0) {
                if (next >= parent.size) parent = parent.copyOf(parent.size * 2)
                parent[next] = next; best = next; next++
            }
            labels[y * w + x] = best
        }
        val slot = IntArray(next) { -1 }
        val blobs = ArrayList<Blob>()
        for (y in 0 until h) for (x in 0 until w) {
            val l = labels[y * w + x]
            if (l == 0) continue
            val r = find(l)
            if (slot[r] < 0) { slot[r] = blobs.size; blobs += Blob(0, 0.0, 0.0, x, x, y, y) }
            val b = blobs[slot[r]]
            b.area++; b.sx += x; b.sy += y
            if (x < b.x0) b.x0 = x; if (x > b.x1) b.x1 = x; if (y < b.y0) b.y0 = y; if (y > b.y1) b.y1 = y
        }
        return blobs
    }

    /** Nearest pixel with round-half-to-even, clamped to the image. */
    fun pixelIndex(g: GrayImage, p: Pt): Int {
        var xi = 0; var yi = 0
        if (!p.x.isNaN()) xi = Math.rint(p.x).coerceIn(0.0, (g.width - 1).toDouble()).toInt()
        if (!p.y.isNaN()) yi = Math.rint(p.y).coerceIn(0.0, (g.height - 1).toDouble()).toInt()
        return yi * g.width + xi
    }

    fun sample(g: GrayImage, p: Pt) = g.at(pixelIndex(g, p)).toDouble()

    /** Paper brightness around a point: the 90th percentile of a 9x9 grid of samples. */
    fun localWhite(g: GrayImage, h: Homography, c: Pt, halfMm: Double): Double {
        val steps = 9
        val vals = DoubleArray(steps * steps)
        var k = 0
        for (i in 0 until steps) for (j in 0 until steps) {
            val px = c.x - halfMm + 2 * halfMm * i / (steps - 1)
            val py = c.y - halfMm + 2 * halfMm * j / (steps - 1)
            vals[k++] = sample(g, h.apply(px, py))
        }
        vals.sort()
        return max(vals[(vals.size * 0.9).toInt()], 1.0)
    }

    fun discPoints(radiusMm: Double, rings: Int = 3, perRing: Int = 8): List<Pt> {
        val pts = mutableListOf(Pt(0.0, 0.0))
        for (i in 1..rings) {
            val rr = radiusMm * i / rings
            val n = perRing * i
            for (j in 0 until n) { val a = 2 * PI * j / n; pts += Pt(rr * cos(a), rr * sin(a)) }
        }
        return pts
    }

    fun darkness(g: GrayImage, h: Homography, c: Pt, disc: List<Pt>, white: Double): Double {
        var sum = 0.0
        for (d in disc) sum += sample(g, h.apply(c.x + d.x, c.y + d.y))
        return (1.0 - (sum / disc.size) / white).coerceIn(0.0, 1.0)
    }

    fun marked(values: List<Double>): List<Int> {
        val top = values.maxOrNull() ?: 0.0
        return values.indices.filter { values[it] >= MARK_DARKNESS && values[it] >= MARK_RELATIVE * top }
    }

    class Found(val corners: List<Pt>, val h: Homography)

    fun findMarkers(gray: GrayImage, layout: SheetLayouts): Found? {
        val small = downscale(gray, WORK_LONG_SIDE)
        val mask = darkMask(small.pixels, small.width, small.height)
        val longSide = max(small.width, small.height).toDouble()
        val lo = MIN_MARKER_FRAC * longSide; val hi = MAX_MARKER_FRAC * longSide

        class Cand(val area: Int, val x: Double, val y: Double)
        var cands = ArrayList<Cand>()
        for (b in components(mask, small.width, small.height)) {
            val bw = (b.x1 - b.x0 + 1).toDouble(); val bh = (b.y1 - b.y0 + 1).toDouble()
            if (!(lo <= bw && bw <= hi && lo <= bh && bh <= hi)) continue
            val aspect = bw / bh
            if (!(0.55 <= aspect && aspect <= 1.8)) continue
            if (b.area / (bw * bh) < MIN_FILL) continue
            cands += Cand(b.area, b.sx / b.area, b.sy / b.area)
        }
        cands.sortWith(compareByDescending<Cand> { it.area }.thenByDescending { it.x }.thenByDescending { it.y })
        if (cands.size > MAX_CANDIDATES) cands = ArrayList(cands.take(MAX_CANDIDATES))
        if (cands.size < 4) return null

        val page = layout.markerCenters.map { Pt(it) }
        if (page.size != 4) return null
        val want = Pt.dist(page[0], page[1]) / Pt.dist(page[1], page[2])

        class Quad(val area: Double, val order: Int, val pts: List<Pt>)
        val quads = ArrayList<Quad>()
        val n = cands.size
        for (a in 0 until n) for (b in a + 1 until n) for (c in b + 1 until n) for (d in c + 1 until n) {
            val combo = listOf(cands[a], cands[b], cands[c], cands[d])
            val amax = combo.maxOf { it.area }; val amin = combo.minOf { it.area }
            if (amax.toDouble() / amin > MAX_AREA_SPREAD) continue
            val cx = combo.sumOf { it.x } / 4; val cy = combo.sumOf { it.y } / 4
            val pts = combo.map { Pt(it.x, it.y) }.sortedBy { atan2(it.y - cy, it.x - cx) }
            if (!isConvex(pts)) continue
            val s = (0 until 4).map { Pt.dist(pts[it], pts[(it + 1) % 4]) }
            val p1 = s[0] + s[2]; val p2 = s[1] + s[3]
            val ratio = min(p1, p2) / max(p1, p2)
            if (!(want * 0.6 <= ratio && ratio <= min(1.0, want * 1.45))) continue
            quads += Quad(abs(polygonArea(pts)), quads.size, pts)
        }
        quads.sortWith(compareByDescending<Quad> { it.area }.thenBy { it.order })

        val f = small.factor
        val oc = Pt(layout.orientCenter)
        val oDisc = discPoints(layout.orientSizeMm * 0.3)
        for (quad in quads.take(MAX_QUADS_TRIED)) {
            val full = quad.pts.map { Pt((it.x + 0.5) * f - 0.5, (it.y + 0.5) * f - 0.5) }
            var bestD = -1.0; var best: Found? = null
            for (k in 0 until 4) {
                val corners = full.drop(k) + full.take(k)
                val h = Homography.make(page, corners) ?: continue
                if (!verify(gray, h, layout) || readBarcode(gray, h, layout) == null) continue
                val d = darkness(gray, h, oc, oDisc, localWhite(gray, h, oc, 10.0))
                if (best == null || d > bestD) { bestD = d; best = Found(corners, h) }
            }
            if (best != null) return best
        }
        return null
    }

    /** True only if the page drawn through h looks like a Gradal sheet: solid markers, a dark orientation mark, blank margins. */
    fun verify(gray: GrayImage, h: Homography, layout: SheetLayouts): Boolean {
        val size = layout.markerSizeMm
        val offsets = listOf(-0.3, 0.0, 0.3)
        for (c in layout.markerCenters.map { Pt(it) }) {
            val white = localWhite(gray, h, c, size * 1.6)
            for (dx in offsets) for (dy in offsets) {
                if (1.0 - sample(gray, h.apply(c.x + dx * size, c.y + dy * size)) / white < 0.45) return false
            }
        }
        val oc = Pt(layout.orientCenter)
        if (darkness(gray, h, oc, discPoints(layout.orientSizeMm * 0.3), localWhite(gray, h, oc, 10.0)) < ORIENT_DARKNESS) return false
        val probes = layout.whiteProbes.map { Pt(it) }
        var light = 0
        for (p in probes) { val white = localWhite(gray, h, p, 5.0); if (1.0 - sample(gray, h.apply(p)) / white < MARGIN_LIGHT) light++ }
        return light >= MARGIN_SHARE * probes.size
    }

    fun crc6(value: Int, nbits: Int, poly: Int = 0x03): Int {
        var crc = 0
        var i = nbits - 1
        while (i >= 0) {
            val top = (crc shr 5) and 1
            crc = (crc shl 1) and 0x3F
            if ((top xor ((value shr i) and 1)) != 0) crc = crc xor poly
            i--
        }
        return crc
    }

    /** (quizCode, version) or null when the cells do not form a valid code. */
    fun readBarcode(gray: GrayImage, h: Homography, layout: SheetLayouts): Pair<Int, Int>? {
        val bc = layout.barcode
        val half = (bc.cellMm.minOrNull() ?: 3.0) / 2 * 0.6
        val disc = discPoints(half)
        var word = 0
        for (raw in bc.cells) {
            val c = Pt(raw)
            word = (word shl 1) or (if (darkness(gray, h, c, disc, localWhite(gray, h, c, 6.0)) >= BAR_DARKNESS) 1 else 0)
        }
        val payload = word shr bc.crcBits
        val crc = word and ((1 shl bc.crcBits) - 1)
        if (crc6(payload, bc.codeBits + bc.versionBits, bc.crcPoly) != crc) return null
        val code = payload shr bc.versionBits
        val version = payload and ((1 shl bc.versionBits) - 1)
        if (code !in 1..9999) return null
        return code to version
    }

    class Located(val corners: List<Pt>, val h: Homography, val code: Int, val version: Int)

    fun locate(gray: GrayImage, layouts: SheetLayouts): Located? {
        val found = findMarkers(gray, layouts) ?: return null
        val code = readBarcode(gray, found.h, layouts) ?: return null
        return Located(found.corners, found.h, code.first, code.second)
    }

    fun read(gray: GrayImage, layouts: SheetLayouts, questionCount: Int? = null, questionBubbles: List<List<List<Double>>>? = null): SheetRead? {
        val located = locate(gray, layouts) ?: return null
        return readBubbles(gray, layouts, located, questionCount, questionBubbles)
    }

    /** Step 5 on a located sheet, at the quiz's own positions (or the layout's fixed grid). */
    fun readBubbles(gray: GrayImage, layouts: SheetLayouts, located: Located, questionCount: Int?, questionBubbles: List<List<List<Double>>>?): SheetRead {
        val h = located.h
        val disc = discPoints(layouts.bubbleDiameterMm / 2 * INNER_RADIUS)
        fun group(raw: List<List<Double>>): List<Double> {
            val points = raw.map { Pt(it) }
            if (points.isEmpty()) return emptyList()
            val cx = points.sumOf { it.x } / points.size; val cy = points.sumOf { it.y } / points.size
            val span = (points.maxOfOrNull { abs(it.x - cx) } ?: 0.0) + 4.0
            val white = localWhite(gray, h, Pt(cx, cy), max(span, 6.0))
            return points.map { darkness(gray, h, it, disc, white) }
        }
        val digits = StringBuilder()
        for (column in layouts.idBubbles) { val m = marked(group(column)); digits.append(if (m.size == 1) m[0].toString() else "?") }
        var grid = layouts.questionBubbles
        if (!questionBubbles.isNullOrEmpty()) grid = questionBubbles
        var n = grid.size
        if (questionCount != null && questionCount > 0) n = questionCount
        n = min(n, grid.size)
        val answers = ArrayList<String>(); val darknessList = ArrayList<List<Double>>()
        for (q in grid.take(n)) {
            val vals = group(q)
            darknessList.add(vals.map { Math.rint(it * 1000) / 1000 })
            answers += marked(vals).joinToString("") { if (it < layouts.choices.size) layouts.choices[it] else "?" }
        }
        return SheetRead(located.corners, h, located.code, located.version, digits.toString(), answers, darknessList)
    }
}

/** The quiz code in the barcode cells (the same bits as SheetReader.readBarcode reads). */
object SheetBarcode {
    fun encode(code: Int, version: Int, layout: SheetLayouts): List<Int>? {
        val b = layout.barcode
        if (code < 0 || code >= (1 shl b.codeBits) || version < 0 || version >= (1 shl b.versionBits)) return null
        val payload = (code shl b.versionBits) or version
        val word = (payload shl b.crcBits) or SheetReader.crc6(payload, b.codeBits + b.versionBits, b.crcPoly)
        return (0 until b.bits).map { i -> (word shr (b.bits - 1 - i)) and 1 }
    }
}

/** Why a quiz's questions cannot be laid out on the answer sheet. */
class SheetGeometryError(message: String) : Exception(message)

/** Where a quiz's questions go on the answer sheet: the same constants, steps and numbers as ios/Gradal/Sheet/SheetGeometry.swift. */
object SheetGeometry {
    const val VERSION = 6
    const val MIN_QUESTIONS = 5
    const val MAX_QUESTIONS = 60
    private const val AREA_LEFT = 22.0; private const val AREA_RIGHT = 156.0
    private const val AREA_TOP = 65.0; private const val AREA_BOTTOM = 268.5
    private const val BOX_W = 31.0; private const val TITLE_H = 6.5
    private const val BOX_PAD_TOP = 1.5; private const val BOX_PAD_BOTTOM = 1.0; private const val BOX_GAP = 4.0
    private const val NUMBER_RIGHT = 6.5; private const val FIRST_BUBBLE = 9.6; private const val CHOICE_PITCH = 5.4
    private const val MAX_PITCH = 9.5; private const val MIN_PITCH = 5.6; private const val MAX_COLUMNS = 4

    fun r3(x: Double) = Math.round(x * 1000) / 1000.0

    private class Planned(val title: String, val from: Int, val to: Int)

    fun columnRanges(n: Int): List<Pair<Int, Int>> {
        for (cols in 1..MAX_COLUMNS) {
            val per = (n + cols - 1) / cols
            if ((AREA_BOTTOM - AREA_TOP - TITLE_H - BOX_PAD_TOP - BOX_PAD_BOTTOM) / per >= 7.0 || cols == MAX_COLUMNS) {
                val out = ArrayList<Pair<Int, Int>>()
                var start = 1
                for (c in 0 until cols) {
                    val size = if (c < n % cols || n % cols == 0) per else per - 1
                    out += start to start + size - 1
                    start += size
                }
                return out.filter { it.first <= it.second }
            }
        }
        return emptyList()
    }

    private fun boxes(range: Pair<Int, Int>, sections: List<QuizSection>, rtl: Boolean): List<Planned> {
        val (a, b) = range
        var boxes = ArrayList<Planned>()
        for (s in sections.withIndex().sortedWith(compareBy({ it.value.from }, { it.index })).map { it.value }) {
            val lo = max(a, s.from); val hi = min(b, s.to)
            if (lo > hi) continue
            boxes += Planned(s.name.trim() + (if (lo > s.from) (if (rtl) " (تابع)" else " (cont.)") else ""), lo, hi)
        }
        val covered = HashSet<Int>()
        for (bx in boxes) for (q in bx.from..bx.to) covered += q
        if (boxes.isEmpty() || covered.size < b - a + 1) {
            val rest = ArrayList<List<Int>>(); var run = ArrayList<Int>()
            for (q in a..b) { if (q in covered) { if (run.isNotEmpty()) { rest += run; run = ArrayList() } } else run += q }
            if (run.isNotEmpty()) rest += run
            for (r in rest) boxes += Planned(if (rtl) "الأسئلة ${r.first()}–${r.last()}" else "Questions ${r.first()}–${r.last()}", r.first(), r.last())
            boxes = ArrayList(boxes.withIndex().sortedWith(compareBy({ it.value.from }, { it.index })).map { it.value })
        }
        return boxes
    }

    fun compute(questionCount: Int, sections: List<QuizSection>, rtl: Boolean, layout: SheetLayouts): QuizSheet {
        val n = questionCount
        if (n < MIN_QUESTIONS || n > MAX_QUESTIONS) throw SheetGeometryError("عدد الأسئلة من 5 إلى 60")
        val valid = sections.filter { it.from >= 1 && it.to >= it.from }
        val ranges = columnRanges(n)
        if (ranges.isEmpty() || ranges.size > MAX_COLUMNS) throw SheetGeometryError("الأسئلة أكثر مما تتسع له الورقة")
        var columns = ranges.map { it to boxes(it, valid, rtl) }
        if (rtl) columns = columns.reversed()
        val top = AREA_TOP
        val avail = AREA_BOTTOM - top
        var pitch = MAX_PITCH
        for ((range, bx) in columns) {
            val rows = range.second - range.first + 1
            val fixed = bx.size * (TITLE_H + BOX_PAD_TOP + BOX_PAD_BOTTOM) + (bx.size - 1) * BOX_GAP
            pitch = min(pitch, (avail - fixed) / rows)
        }
        if (pitch < MIN_PITCH) throw SheetGeometryError("الأسئلة أكثر مما تتسع له الورقة")
        val choiceCount = layout.choices.size
        val gap = (AREA_RIGHT - AREA_LEFT - BOX_W * columns.size) / (columns.size + 1)
        val bubbles = MutableList<List<List<Double>>>(n) { emptyList() }
        val outColumns = ArrayList<SheetColumn>()
        for ((i, col) in columns.withIndex()) {
            val x0 = AREA_LEFT + gap + i * (BOX_W + gap)
            var y = top
            val outBoxes = ArrayList<SheetBox>()
            for (bx in col.second) {
                val rows = bx.to - bx.from + 1
                val y1 = y + TITLE_H + BOX_PAD_TOP + rows * pitch + BOX_PAD_BOTTOM
                for (k in 0 until rows) {
                    val cy = y + TITLE_H + BOX_PAD_TOP + pitch * (k + 0.5)
                    bubbles[bx.from + k - 1] = (0 until choiceCount).map { c ->
                        listOf(r3(if (rtl) x0 + BOX_W - FIRST_BUBBLE - c * CHOICE_PITCH else x0 + FIRST_BUBBLE + c * CHOICE_PITCH), r3(cy))
                    }
                }
                outBoxes += SheetBox(bx.title, bx.from, bx.to, r3(x0), r3(y), r3(x0 + BOX_W), r3(y1), r3(y + TITLE_H),
                    r3(if (rtl) x0 + BOX_W - NUMBER_RIGHT else x0 + NUMBER_RIGHT), rtl)
                y = y1 + BOX_GAP
            }
            outColumns += SheetColumn(r3(x0), r3(x0 + BOX_W), outBoxes)
        }
        return QuizSheet(VERSION, r3(pitch), rtl, bubbles, outColumns)
    }
}

/** The review copy of a scanned paper: the page straightened at 8 px/mm with bilinear sampling, its levels stretched. */
object ReviewImage {
    const val PX_PER_MM = 8.0

    fun warp(gray: GrayImage, h: Homography, widthMm: Double, heightMm: Double, pxPerMm: Double = PX_PER_MM): GrayImage {
        val W = (widthMm * pxPerMm).toInt(); val H = (heightMm * pxPerMm).toInt()
        val out = ByteArray(W * H) { -1 }
        val sw = gray.width; val sh = gray.height
        val maxX = (sw - 1).toDouble(); val maxY = (sh - 1).toDouble()
        for (y in 0 until H) {
            val my = (y + 0.5) / pxPerMm
            for (x in 0 until W) {
                val p = h.apply((x + 0.5) / pxPerMm, my)
                if (!p.x.isFinite() || !p.y.isFinite() || p.x < 0 || p.y < 0 || p.x >= maxX || p.y >= maxY) continue
                val x0 = p.x.toInt(); val y0 = p.y.toInt()
                val ax = p.x - x0; val ay = p.y - y0
                val i = y0 * sw + x0
                val top = gray.at(i) * (1 - ax) + gray.at(i + 1) * ax
                val bottom = gray.at(i + sw) * (1 - ax) + gray.at(i + sw + 1) * ax
                out[y * W + x] = Math.rint(top * (1 - ay) + bottom * ay).coerceIn(0.0, 255.0).toInt().toByte()
            }
        }
        return stretched(GrayImage(W, H, out))
    }

    /** The pages of a question paper as one tall image, page 1 on top. */
    fun column(pages: List<GrayImage>): GrayImage {
        val out = ByteArray(pages.sumOf { it.pixels.size }); var at = 0
        for (p in pages) { p.pixels.copyInto(out, at); at += p.pixels.size }
        return GrayImage(pages[0].width, pages.sumOf { it.height }, out)
    }

    /** Levels: the darkest 0.5% go to black and the paper (the median) to white. */
    fun stretched(image: GrayImage): GrayImage {
        val hist = IntArray(256)
        for (b in image.pixels) hist[b.toInt() and 0xFF]++
        fun level(share: Double): Int {
            val target = (image.pixels.size * share).toInt(); var sum = 0
            for (v in 0 until 256) { sum += hist[v]; if (sum > target) return v }
            return 255
        }
        val lo = level(0.005).toDouble(); val hi = level(0.5).toDouble()
        if (hi - lo < 24) return image
        val table = ByteArray(256) { v -> Math.rint(((v - lo) / (hi - lo)) * 245 + 5).coerceIn(0.0, 255.0).toInt().toByte() }
        return GrayImage(image.width, image.height, ByteArray(image.pixels.size) { table[image.pixels[it].toInt() and 0xFF] })
    }
}

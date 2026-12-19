package com.example.docscanner

import com.example.docscanner.ui.theme.Pal
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Xml
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

// ============================================================ model
class Border(val w: Float, val color: Int, val dash: Boolean)

class CStyle(
    val fontName: String, val szPx: Float, val bold: Boolean, val italic: Boolean, val under: Boolean, val strike: Boolean,
    val color: Int, val fill: Int?, val h: Int, val v: Int, val wrap: Boolean,
    val bl: Border?, val br: Border?, val bt: Border?, val bb: Border?, val numCode: String?, val kind: Int
)

class SCell(val t: String, val xf: Int, val num: Boolean)
class SRow(val ht: Float, val cells: Array<SCell?>)
class Merge(val r0: Int, val c0: Int, val r1: Int, val c1: Int)

private const val BLACK = 0xFF000000.toInt()
private val DEF = CStyle("Calibri", 14.67f, false, false, false, false, BLACK, null, 0, 2, false, null, null, null, null, null, 0)

class SheetData(
    val rows: List<SRow>, val colW: FloatArray, val merges: List<Merge>, val grid: Boolean, val styles: List<CStyle>
) {
    val rowTop = FloatArray(rows.size + 1).also { for (i in rows.indices) it[i + 1] = it[i] + rows[i].ht }
    val colX = FloatArray(colW.size + 1).also { for (i in colW.indices) it[i + 1] = it[i] + colW[i] }
    val rowMerges: Array<MutableList<Merge>?> = arrayOfNulls<MutableList<Merge>>(rows.size).also { arr ->
        for (m in merges) for (r in m.r0..min(m.r1, rows.size - 1)) {
            val l = arr[r] ?: ArrayList<Merge>().also { arr[r] = it }
            l.add(m)
        }
    }
    fun style(c: SCell?) = styles.getOrElse(c?.xf ?: 0) { DEF }
}

private const val MAX_ROWS = 20000
private const val MAX_COLS = 200

private fun looksNum(s: String) = s.isNotEmpty() && s.toDoubleOrNull() != null

// ============================================================ csv
fun loadCsv(file: File): SheetData {
    val n = minOf(file.length(), 30L * 1024 * 1024).toInt()
    val bytes = ByteArray(n)
    file.inputStream().use { ins ->
        var off = 0
        while (off < n) { val r = ins.read(bytes, off, n - off); if (r < 0) break; off += r }
    }
    var s = String(bytes, Charsets.UTF_8)
    if (s.startsWith("\uFEFF")) s = s.substring(1)
    val first = s.substringBefore('\n')
    val delim = listOf(',', ';', '\t', '|').maxByOrNull { d -> first.count { it == d } }!!
    val raw = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val sb = StringBuilder()
    var q = false
    var i = 0
    fun endCell() { row.add(sb.toString()); sb.setLength(0) }
    fun endRow() { endCell(); raw.add(row); row = ArrayList() }
    while (i < s.length && raw.size < MAX_ROWS) {
        val ch = s[i]
        if (q) {
            if (ch == '"') { if (i + 1 < s.length && s[i + 1] == '"') { sb.append('"'); i++ } else q = false }
            else sb.append(ch)
        } else when (ch) {
            '"' -> if (sb.isEmpty()) q = true else sb.append(ch)
            delim -> endCell()
            '\r' -> {}
            '\n' -> endRow()
            else -> sb.append(ch)
        }
        i++
    }
    if (sb.isNotEmpty() || row.isNotEmpty()) endRow()
    val nc = (raw.maxOfOrNull { it.size } ?: 0).coerceAtMost(MAX_COLS)
    val w = FloatArray(nc) { 56f }
    for (r in raw.take(300)) for (c in 0 until min(nc, r.size)) w[c] = max(w[c], min(r[c].length * 8f + 16f, 300f))
    val rows = raw.map { r -> SRow(22f, Array(nc) { c -> r.getOrNull(c)?.let { SCell(it, 0, looksNum(it)) } }) }
    return SheetData(rows, w, emptyList(), true, listOf(DEF))
}

// ============================================================ xlsx
private fun fmtNum(d: Double): String {
    if (d.isNaN() || d.isInfinite()) return d.toString()
    if (d == round(d) && abs(d) < 1e15) return d.toLong().toString()
    return BigDecimal(d).round(MathContext(12)).stripTrailingZeros().toPlainString()
}

private fun fmtCode(code: String, d0: Double): String? {
    val secs = code.split(';')
    val neg = d0 < 0
    val use = if (neg && secs.size > 1) secs[1] else secs[0]
    val s = use.replace(Regex("\\[\\$([^\\]\\-]*)[^\\]]*\\]")) { it.groupValues[1] }.replace(Regex("\\[[^\\]]*\\]"), "")
    var inq = false; var first = -1; var last = -1
    for ((i, ch) in s.withIndex()) {
        if (ch == '"') inq = !inq else if (!inq && (ch == '#' || ch == '0' || ch == '?')) { if (first < 0) first = i; last = i }
    }
    if (first < 0) return null
    if (Regex("[0#]E[+-]", RegexOption.IGNORE_CASE).containsMatchIn(s)) return null
    fun clean(x: String) = x.replace(Regex("_."), "").replace(Regex("\\*."), "").replace("\"", "").replace("\\", "")
    val pre = clean(s.substring(0, first))
    val suf = clean(s.substring(last + 1))
    val num = s.substring(first, last + 1)
    var d = abs(d0)
    if ((pre + suf).contains('%')) d *= 100
    val intPart = num.substringBefore('.')
    val dec = num.substringAfter('.', "")
    val forced = dec.count { it == '0' || it == '?' }
    val maxDec = dec.count { it == '0' || it == '#' || it == '?' }
    var str = String.format(Locale.US, if (intPart.contains(',')) "%,.${maxDec}f" else "%.${maxDec}f", d)
    if (maxDec > forced && str.contains('.')) {
        var keep = maxDec
        while (keep > forced && str.endsWith("0")) { str = str.dropLast(1); keep-- }
        if (str.endsWith(".")) str = str.dropLast(1)
    }
    return (if (neg && secs.size < 2) "-" else "") + pre + str + suf
}

private val INDEXED = intArrayOf(
    0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
    0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
    0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
    0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
    0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
    0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
    0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
    0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333
)

private fun parseHex(s: String?): Int? {
    if (s == null) return null
    val h = if (s.length == 8) s.substring(2) else s
    if (h.length != 6) return null
    return (h.toIntOrNull(16) ?: return null) or BLACK
}

private fun tint(c: Int, t: Double?): Int {
    if (t == null || t == 0.0) return c
    val r = ((c shr 16) and 255) / 255.0; val g = ((c shr 8) and 255) / 255.0; val b = (c and 255) / 255.0
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
    var l = (mx + mn) / 2
    var h = 0.0; var s = 0.0
    if (mx != mn) {
        val dd = mx - mn
        s = if (l > 0.5) dd / (2 - mx - mn) else dd / (mx + mn)
        h = when (mx) { r -> (g - b) / dd + (if (g < b) 6 else 0); g -> (b - r) / dd + 2; else -> (r - g) / dd + 4 } / 6
    }
    l = if (t < 0) l * (1 + t) else l * (1 - t) + t
    fun f(p: Double, q: Double, t0: Double): Double {
        var x = t0; if (x < 0) x += 1; if (x > 1) x -= 1
        return when { x < 1.0 / 6 -> p + (q - p) * 6 * x; x < 0.5 -> q; x < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - x) * 6; else -> p }
    }
    val rr: Double; val gg: Double; val bb: Double
    if (s == 0.0) { rr = l; gg = l; bb = l } else {
        val q = if (l < 0.5) l * (1 + s) else l + s - l * s
        val p = 2 * l - q
        rr = f(p, q, h + 1.0 / 3); gg = f(p, q, h); bb = f(p, q, h - 1.0 / 3)
    }
    return BLACK or ((rr * 255 + 0.5).toInt().coerceIn(0, 255) shl 16) or ((gg * 255 + 0.5).toInt().coerceIn(0, 255) shl 8) or (bb * 255 + 0.5).toInt().coerceIn(0, 255)
}

private class FontInfo(val name: String, val sz: Float, val b: Boolean, val i: Boolean, val u: Boolean, val s: Boolean, val color: Int?)

class XlsxBook(file: File) : Closeable {
    private val pkg = Pkg(file)
    val names = ArrayList<String>()
    private val paths = ArrayList<String>()
    private val xfs = ArrayList<CStyle>()
    private val theme = IntArray(12) { BLACK }

    private fun colorOf(n: XN?): Int? {
        if (n == null) return null
        val base = parseHex(n.a("rgb"))
            ?: n.a("theme")?.toIntOrNull()?.let { theme.getOrElse(it) { BLACK } }
            ?: n.a("indexed")?.toIntOrNull()?.let { if (it in INDEXED.indices) INDEXED[it] or BLACK else if (it == 65) -1 else BLACK }
            ?: return null
        return tint(base, n.d("tint"))
    }

    private fun on(n: XN?): Boolean = n != null && n.a("val").let { it == null || (it != "0" && it != "false") }

    private fun border(n: XN?): Border? {
        val st = n?.a("style") ?: return null
        if (st == "none") return null
        val w = when { st == "thin" || st == "hair" -> 1f; st == "thick" || st == "double" -> 3f; else -> 2f }
        return Border(w, colorOf(n.c("color")) ?: BLACK, st.contains("dash", true) || st.contains("dot", true) || st == "hair")
    }

    init {
        val wb = pkg.xml("xl/workbook.xml") ?: throw IllegalStateException("bad xlsx")
        val rels = pkg.rels("xl/workbook.xml")
        for (s in wb.c("sheets")?.cs("sheet") ?: emptyList()) {
            val t = rels[s.a("r:id")]?.target ?: continue
            names.add(s.a("name") ?: "Sheet ${names.size + 1}"); paths.add(t)
        }
        pkg.xml("xl/theme/theme1.xml")?.desc("clrScheme")?.let { cs ->
            val order = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
            order.forEachIndexed { i, n ->
                val e = cs.c(n)?.kids?.firstOrNull()
                parseHex(e?.a("lastClr") ?: e?.a("val"))?.let { theme[i] = it }
            }
        }
        val st = pkg.xml("xl/styles.xml")
        if (st != null) {
            val custom = HashMap<Int, String>()
            for (f in st.c("numFmts")?.cs("numFmt") ?: emptyList()) {
                val id = f.d("numFmtId")?.toInt() ?: continue
                custom[id] = f.a("formatCode") ?: ""
            }
            val builtin = mapOf(1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 37 to "#,##0", 38 to "#,##0", 39 to "#,##0.00", 40 to "#,##0.00")
            val fonts = (st.c("fonts")?.cs("font") ?: emptyList()).map { f ->
                FontInfo(
                    f.c("name")?.a("val") ?: "Calibri", f.c("sz")?.d("val")?.toFloat() ?: 11f,
                    on(f.c("b")), on(f.c("i")), f.c("u") != null && f.c("u")?.a("val") != "none", on(f.c("strike")), colorOf(f.c("color"))
                )
            }
            val fills = (st.c("fills")?.cs("fill") ?: emptyList()).map { f ->
                val pf = f.c("patternFill")
                if (pf?.a("patternType") == "solid") (colorOf(pf.c("fgColor")) ?: 0xFFFFFFFF.toInt()) else null
            }
            val borders = (st.c("borders")?.cs("border") ?: emptyList()).map { b ->
                arrayOf(border(b.c("left") ?: b.c("start")), border(b.c("right") ?: b.c("end")), border(b.c("top")), border(b.c("bottom")))
            }
            for (x in st.c("cellXfs")?.cs("xf") ?: emptyList()) {
                val nid = x.d("numFmtId")?.toInt() ?: 0
                val code = custom[nid] ?: builtin[nid]
                val fo = fonts.getOrNull(x.d("fontId")?.toInt() ?: 0)
                val fi = fills.getOrNull(x.d("fillId")?.toInt() ?: 0)
                val bo = borders.getOrNull(x.d("borderId")?.toInt() ?: 0)
                val al = x.c("alignment")
                val kind = when {
                    nid in 14..22 || nid in 45..47 -> 1
                    custom[nid] != null -> kindOf(custom[nid]!!)
                    else -> 0
                }
                xfs.add(
                    CStyle(
                        fo?.name ?: "Calibri", (fo?.sz ?: 11f) * 4f / 3f, fo?.b == true, fo?.i == true, fo?.u == true, fo?.s == true,
                        fo?.color ?: BLACK, fi,
                        when (al?.a("horizontal")) { "center", "centerContinuous" -> 2; "right" -> 3; "left", "fill", "justify", "distributed" -> 1; else -> 0 },
                        when (al?.a("vertical")) { "top" -> 0; "center" -> 1; else -> 2 },
                        al?.a("wrapText").let { it == "1" || it == "true" },
                        bo?.get(0), bo?.get(1), bo?.get(2), bo?.get(3), if (kind == 1) null else code, kind
                    )
                )
            }
        }
        if (xfs.isEmpty()) xfs.add(DEF)
    }

    private fun kindOf(code: String): Int {
        val c = code.replace(Regex("\"[^\"]*\"|\\[[^\\]]*\\]|\\\\."), "").lowercase()
        return if (c.contains('%')) 0 else if (c.any { it == 'y' || it == 'd' || it == 'h' || it == 's' || it == 'm' }) 1 else 0
    }

    private val sst: List<String> by lazy {
        val out = ArrayList<String>()
        val b = pkg.bytes("xl/sharedStrings.xml") ?: return@lazy out
        val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(b), null)
        var inSi = false; var inT = false; var skip = 0
        val sb = StringBuilder()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "si" -> { inSi = true; sb.setLength(0) }
                    "rPh" -> skip++
                    "t" -> inT = true
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "si" -> { inSi = false; out.add(sb.toString()) }
                    "rPh" -> skip--
                    "t" -> inT = false
                }
                XmlPullParser.TEXT -> if (inSi && inT && skip == 0) sb.append(p.text)
            }
            ev = p.next()
        }
        out
    }

    private fun fmtDate(v: Double): String {
        val f = SimpleDateFormat(if (v < 1) "HH:mm:ss" else if (v == round(v)) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(((v - 25569.0) * 86400000.0).toLong()))
    }

    private fun colIdx(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break }
        return n - 1
    }

    private fun rowIdx(ref: String): Int = ref.dropWhile { it in 'A'..'Z' }.toIntOrNull()?.minus(1) ?: -1

    private class ColDef(val a: Int, val b: Int, val w: Float, val hidden: Boolean)

    fun load(i: Int): SheetData? {
        val b = pkg.bytes(paths.getOrNull(i) ?: return null) ?: return null
        val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(b), null)
        val rows = ArrayList<SRow>()
        val merges = ArrayList<Merge>()
        val colDefs = ArrayList<ColDef>()
        var defColW = 64f; var defRowH = 20f; var grid = true
        var cur = ArrayList<SCell?>()
        var rowNo = 0; var rowH = 20f; var inRow = false
        var col = -1; var t = ""; var style = 0
        var inV = false; var inIs = false; var inT = false
        var maxCol = 0
        val v = StringBuilder()
        fun truth(s: String?) = s == "1" || s == "true"
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT && rows.size < MAX_ROWS) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "sheetFormatPr" -> {
                        defRowH = (p.getAttributeValue(null, "defaultRowHeight")?.toFloatOrNull() ?: 15f) * 4f / 3f
                        p.getAttributeValue(null, "defaultColWidth")?.toFloatOrNull()?.let { defColW = it * 7f }
                    }
                    "sheetView" -> if (p.getAttributeValue(null, "showGridLines").let { it == "0" || it == "false" }) grid = false
                    "col" -> {
                        val mn = p.getAttributeValue(null, "min")?.toIntOrNull() ?: 1
                        val mx = p.getAttributeValue(null, "max")?.toIntOrNull() ?: mn
                        val w = p.getAttributeValue(null, "width")?.toFloatOrNull() ?: (defColW / 7f)
                        colDefs.add(ColDef(mn - 1, mx - 1, w * 7f, truth(p.getAttributeValue(null, "hidden"))))
                    }
                    "mergeCell" -> p.getAttributeValue(null, "ref")?.let { ref ->
                        val a = ref.substringBefore(':'); val z = ref.substringAfter(':', a)
                        val m = Merge(rowIdx(a), colIdx(a), rowIdx(z), colIdx(z))
                        if (m.r0 >= 0 && m.c0 >= 0 && m.r1 < MAX_ROWS && m.c1 < MAX_COLS && (m.r1 > m.r0 || m.c1 > m.c0)) merges.add(m)
                    }
                    "row" -> {
                        inRow = true; cur = ArrayList()
                        rowNo = p.getAttributeValue(null, "r")?.toIntOrNull() ?: (rows.size + 1)
                        val ht = p.getAttributeValue(null, "ht")?.toFloatOrNull()
                        rowH = if (truth(p.getAttributeValue(null, "hidden"))) 0f else (ht?.times(4f / 3f) ?: defRowH)
                        col = -1
                    }
                    "c" -> if (inRow) {
                        val r = p.getAttributeValue(null, "r")
                        col = if (r != null) colIdx(r) else col + 1
                        t = p.getAttributeValue(null, "t") ?: ""
                        style = p.getAttributeValue(null, "s")?.toIntOrNull() ?: 0
                        v.setLength(0)
                    }
                    "v" -> inV = true
                    "is" -> inIs = true
                    "t" -> if (inIs) inT = true
                }
                XmlPullParser.TEXT -> if (inV || (inIs && inT)) v.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "v" -> inV = false
                    "is" -> inIs = false
                    "t" -> inT = false
                    "c" -> if (inRow && col in 0 until MAX_COLS && (v.isNotEmpty() || style != 0)) {
                        val raw = v.toString()
                        var isNum = false
                        val xs = xfs.getOrElse(style) { DEF }
                        val txt = when (t) {
                            "s" -> raw.trim().toIntOrNull()?.let { sst.getOrNull(it) } ?: ""
                            "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                            "str", "inlineStr", "e", "d" -> raw
                            else -> {
                                val d = raw.trim().toDoubleOrNull()
                                if (d == null) raw else {
                                    isNum = true
                                    if (xs.kind == 1) fmtDate(d)
                                    else xs.numCode?.let { fmtCode(it, d) } ?: fmtNum(d)
                                }
                            }
                        }
                        while (cur.size <= col) cur.add(null)
                        cur[col] = SCell(txt, style, isNum)
                        if (col > maxCol) maxCol = col
                    }
                    "row" -> {
                        inRow = false
                        while (rows.size < rowNo - 1 && rows.size < MAX_ROWS) rows.add(SRow(defRowH, emptyArray()))
                        if (rows.size < MAX_ROWS) rows.add(SRow(rowH, cur.toTypedArray()))
                    }
                }
            }
            ev = p.next()
        }
        val mr = merges.maxOfOrNull { it.r1 } ?: -1
        while (rows.size <= mr && rows.size < MAX_ROWS) rows.add(SRow(defRowH, emptyArray()))
        val nc = max(maxCol + 1, (merges.maxOfOrNull { it.c1 } ?: 0) + 1).coerceIn(1, MAX_COLS)
        val colW = FloatArray(nc) { defColW }
        for (cd in colDefs) for (k in max(cd.a, 0)..min(cd.b, nc - 1)) colW[k] = if (cd.hidden) 0f else min(cd.w, 500f)
        return SheetData(rows, colW, merges.filter { it.r1 < rows.size }, grid, xfs)
    }

    override fun close() = pkg.close()
}

// ============================================================ drawing
private val SPaper = Color(0xFFFAFAFA)
private val SGrid = Color(0xFFD0D0D0)
private val SHead = Color(0xFFEDEDED)
private const val GRID_C = 0xFFD4D4D4.toInt()
private const val SEL_C = 0xFF1A73E8.toInt()

private class Pens {
    val fill = Paint()
    val line = Paint().apply { style = Paint.Style.STROKE }
    val text = HashMap<Int, TextPaint>()
}

private fun colName(i: Int): String {
    var n = i + 1
    val sb = StringBuilder()
    while (n > 0) { n--; sb.insert(0, 'A' + n % 26); n /= 26 }
    return sb.toString()
}

private fun paintFor(pens: Pens, xf: Int, st: CStyle, u: Float): TextPaint = pens.text.getOrPut(xf) {
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = st.color; textSize = st.szPx * u
        typeface = Fonts.get(st.fontName, st.bold, st.italic)
            ?: Typeface.create(Typeface.DEFAULT, if (st.bold && st.italic) Typeface.BOLD_ITALIC else if (st.bold) Typeface.BOLD else if (st.italic) Typeface.ITALIC else Typeface.NORMAL)
        isUnderlineText = st.under; isStrikeThruText = st.strike
    }
}

private fun drawRegion(
    nc: android.graphics.Canvas, pens: Pens, d: SheetData, cell: SCell?, st: CStyle,
    x: Float, y: Float, w: Float, h: Float, availW: Float, u: Float,
    bl: Border?, br: Border?, bt: Border?, bb: Border?, selected: Boolean
) {
    if (st.fill != null) {
        pens.fill.color = st.fill; nc.drawRect(x, y, x + w, y + h, pens.fill)
    } else if (d.grid) {
        pens.line.pathEffect = null; pens.line.strokeWidth = 1f; pens.line.color = GRID_C
        nc.drawLine(x + w, y, x + w, y + h, pens.line); nc.drawLine(x, y + h, x + w, y + h, pens.line)
    }
    fun edge(b: Border?, x1: Float, y1: Float, x2: Float, y2: Float) {
        if (b == null) return
        pens.line.color = b.color; pens.line.strokeWidth = max(1f, b.w * u * 0.8f)
        pens.line.pathEffect = if (b.dash) DashPathEffect(floatArrayOf(4f * u, 3f * u), 0f) else null
        nc.drawLine(x1, y1, x2, y2, pens.line)
    }
    edge(bl, x, y, x, y + h); edge(br, x + w, y, x + w, y + h); edge(bt, x, y, x + w, y); edge(bb, x, y + h, x + w, y + h)

    val text = cell?.t
    if (cell != null && !text.isNullOrEmpty()) {
        val tp = paintFor(pens, cell.xf, st, u)
        val pad = 3f * u
        val hz = if (st.h == 0) (if (cell.num) 3 else 1) else st.h
        if (st.wrap) {
            val tw = (w - 2 * pad).toInt().coerceAtLeast(1)
            val al = when (hz) { 2 -> android.text.Layout.Alignment.ALIGN_CENTER; 3 -> android.text.Layout.Alignment.ALIGN_OPPOSITE; else -> android.text.Layout.Alignment.ALIGN_NORMAL }
            val sl = StaticLayout.Builder.obtain(text, 0, text.length, tp, tw).setAlignment(al).build()
            val th = sl.height.toFloat()
            val ty = when (st.v) { 0 -> y + pad; 1 -> y + (h - th) / 2f; else -> y + h - th - pad }
            nc.save(); nc.clipRect(x, y, x + w, y + h); nc.translate(x + pad, ty); sl.draw(nc); nc.restore()
        } else {
            val line = text.replace('\n', ' ')
            val tw = tp.measureText(line)
            val fm = tp.fontMetrics
            val th = fm.descent - fm.ascent
            val base = when (st.v) { 0 -> y + pad - fm.ascent; 1 -> y + (h - th) / 2f - fm.ascent; else -> y + h - pad - fm.descent }
            val tx = when (hz) { 2 -> x + (w - tw) / 2f; 3 -> x + w - pad - tw; else -> x + pad }
            nc.save(); nc.clipRect(x, y, x + (if (hz == 1) availW else w), y + h); nc.drawText(line, tx, base, tp); nc.restore()
        }
    }
    if (selected) {
        pens.line.pathEffect = null; pens.line.color = SEL_C; pens.line.strokeWidth = max(3f, 2f * u)
        nc.drawRect(x, y, x + w, y + h, pens.line)
    }
}

private fun drawRow(
    nc: android.graphics.Canvas, pens: Pens, d: SheetData, r: Int, u: Float, x0: Float, x1: Float, sel: IntArray?
) {
    val row = d.rows[r]
    val rh = row.ht * u
    if (rh <= 0f) return
    nc.save()
    nc.clipRect(0f, 0f, d.colX.last() * u, rh)
    pens.fill.color = -1; nc.drawRect(x0, 0f, x1, rh, pens.fill)
    val merges = d.rowMerges[r]
    for (c in 0 until d.colW.size) {
        val cx = d.colX[c] * u; val cw = d.colW[c] * u
        if (cw <= 0f || cx + cw < x0 || cx > x1) continue
        if (merges != null && merges.any { c in it.c0..it.c1 }) continue
        val cell = row.cells.getOrNull(c)
        val st = d.style(cell)
        var avail = cw
        if (cell != null && cell.t.isNotEmpty() && !st.wrap && (st.h == 1 || (st.h == 0 && !cell.num))) {
            var k = c + 1
            while (k < d.colW.size && k < c + 40 && avail < x1 - cx) {
                val nx = row.cells.getOrNull(k)
                if (nx != null && nx.t.isNotEmpty()) break
                if (merges != null && merges.any { k in it.c0..it.c1 }) break
                avail += d.colW[k] * u; k++
            }
        }
        drawRegion(nc, pens, d, cell, st, cx, 0f, cw, rh, avail, u, st.bl, st.br, st.bt, st.bb, sel != null && sel[0] == r && sel[1] == c)
    }
    if (merges != null) for (m in merges) {
        val cx = d.colX[m.c0] * u; val cw = (d.colX[m.c1 + 1] - d.colX[m.c0]) * u
        if (cx + cw < x0 || cx > x1) continue
        val cell = d.rows.getOrNull(m.r0)?.cells?.getOrNull(m.c0)
        val st = d.style(cell)
        val y = (d.rowTop[m.r0] - d.rowTop[r]) * u
        val h = (d.rowTop[min(m.r1 + 1, d.rows.size)] - d.rowTop[m.r0]) * u
        val rCell = d.rows.getOrNull(m.r0)?.cells?.getOrNull(m.c1)
        val bCell = d.rows.getOrNull(m.r1)?.cells?.getOrNull(m.c0)
        drawRegion(
            nc, pens, d, cell, st, cx, y, cw, h, cw, u,
            st.bl, d.style(rCell).br ?: st.br, st.bt, d.style(bCell).bb ?: st.bb, sel != null && sel[0] == m.r0 && sel[1] == m.c0
        )
    }
    nc.restore()
}

// ============================================================ viewer
@Composable
fun SheetViewer(names: List<String>, load: (Int) -> SheetData?) {
    var sel by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<SheetData?>(null) }
    var failed by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var cell by remember { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(sel) {
        data = null; failed = false; cell = null
        val d = withContext(Dispatchers.IO) { try { load(sel) } catch (e: Throwable) { null } }
        data = d; failed = d == null
    }
    Column(Modifier.fillMaxSize()) {
        val d = data
        if (d != null && d.rows.isNotEmpty()) {
            val cc = cell
            Row(
                Modifier.fillMaxWidth().background(Pal.surf).border(0.5.dp, Pal.outline).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (cc != null) colName(cc[1]) + (cc[0] + 1) else "", color = Pal.text, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 44.dp)
                )
                Text(
                    if (cc != null) d.rows.getOrNull(cc[0])?.cells?.getOrNull(cc[1])?.t ?: "" else "Tap a cell to read it",
                    color = if (cc != null) Pal.text else Pal.textLo, fontSize = 13.sp,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(SPaper)) {
            when {
                failed -> Text("Couldn't read this sheet.", color = Color(0xFF666666), modifier = Modifier.align(Alignment.Center))
                d == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Pal.accent)
                d.rows.isEmpty() -> Text("This sheet is empty.", color = Color(0xFF666666), modifier = Modifier.align(Alignment.Center))
                else -> Grid(d, scale, cell, { cell = it }) { scale = it }
            }
        }
        if (names.size > 1) {
            Row(
                Modifier.fillMaxWidth().background(Pal.surfHi).horizontalScroll(rememberScrollState())
                    .navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                names.forEachIndexed { i, n ->
                    Text(
                        n, maxLines = 1, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = if (i == sel) Pal.onAccent else Pal.text,
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(if (i == sel) Pal.accent else Pal.bg)
                            .clickable { sel = i }.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun Grid(d: SheetData, scale0: Float, sel: IntArray?, onSel: (IntArray) -> Unit, onScale: (Float) -> Unit) {
    val density = LocalDensity.current.density
    val maxScale = (250000f / (d.colX.last().coerceAtLeast(1f) * 0.9f * density)).coerceAtLeast(0.4f)
    val scale = scale0.coerceAtMost(maxScale)
    val u = 0.9f * scale * density            // pixels per spreadsheet pixel
    val hs = rememberScrollState()
    val listState = rememberLazyListState()
    val gutState = rememberLazyListState()
    val pens = remember(u) { Pens() }
    var viewW by remember { mutableIntStateOf(2000) }
    val k = 0.9f * scale                       // dp per spreadsheet pixel
    val totalDp = (d.colX.last() * u / density).dp
    val hdrH = 24f * k
    val gutW = 40f * k

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (i, o) -> gutState.scrollToItem(i, o) }
    }
    Box(Modifier.fillMaxSize().pinch(Unit, { false }) { z, _, _, multi ->
        if (multi && z != 1f) onScale((scale * z).coerceIn(0.5f, maxScale.coerceAtMost(3f)))
    }) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(gutW.dp)) {
                Box(Modifier.fillMaxWidth().height(hdrH.dp).background(SHead).border(0.5.dp, SGrid))
                LazyColumn(state = gutState, userScrollEnabled = false, modifier = Modifier.weight(1f)) {
                    items(d.rows.size) { r ->
                        val h = d.rows[r].ht * k
                        if (h > 0f) Box(
                            Modifier.fillMaxWidth().height(h.dp).background(SHead).border(0.5.dp, SGrid),
                            contentAlignment = Alignment.Center
                        ) { Text("${r + 1}", color = Color(0xFF555555), fontSize = (11 * scale).sp, maxLines = 1) }
                        else Spacer(Modifier.height(0.dp))
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().onSizeChanged { viewW = it.width }.horizontalScroll(hs)) {
                Canvas(Modifier.width(totalDp).height(hdrH.dp)) {
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        pens.fill.color = 0xFFEDEDED.toInt(); nc.drawRect(0f, 0f, size.width, size.height, pens.fill)
                        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF555555.toInt(); textSize = 12f * u }
                        pens.line.pathEffect = null; pens.line.strokeWidth = 1f; pens.line.color = 0xFFD0D0D0.toInt()
                        for (c in 0 until d.colW.size) {
                            val x = d.colX[c] * u; val w = d.colW[c] * u
                            if (w <= 0f) continue
                            nc.drawLine(x + w, 0f, x + w, size.height, pens.line)
                            val nm = colName(c)
                            nc.drawText(nm, x + (w - tp.measureText(nm)) / 2f, size.height / 2f - (tp.ascent() + tp.descent()) / 2f, tp)
                        }
                        nc.drawLine(0f, size.height - 1f, size.width, size.height - 1f, pens.line)
                    }
                }
                LazyColumn(state = listState, modifier = Modifier.width(totalDp).weight(1f)) {
                    items(d.rows.size) { r ->
                        val h = d.rows[r].ht * k
                        if (h > 0f) Canvas(
                            Modifier.width(totalDp).height(h.dp).pointerInput(d, u) {
                                detectTapGestures { o ->
                                    val xs = o.x / u
                                    val c = d.colX.indexOfLast { it <= xs }.coerceIn(0, d.colW.size - 1)
                                    val m = d.rowMerges[r]?.firstOrNull { c in it.c0..it.c1 }
                                    onSel(if (m != null) intArrayOf(m.r0, m.c0) else intArrayOf(r, c))
                                }
                            }
                        ) {
                            drawIntoCanvas { cv ->
                                val x0 = hs.value.toFloat()
                                drawRow(cv.nativeCanvas, pens, d, r, u, x0, x0 + viewW, sel)
                            }
                        } else Spacer(Modifier.height(0.dp))
                    }
                }
            }
        }
    }
}

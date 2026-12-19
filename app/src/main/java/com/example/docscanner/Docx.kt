package com.example.docscanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

// ============================================================ model
class DRun(
    val text: String, val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean,
    val color: Int?, val sizePt: Float?, val bg: Int?, val mono: Boolean, val sup: Int, val link: Boolean
)

class DCell(val blocks: List<DBlock>, val fill: Int?, val weight: Float)

sealed class DBlock {
    class Para(val runs: List<DRun>, val align: Int, val indentDp: Float, val before: Float, val after: Float, val bullet: String?) : DBlock()
    class Img(val bmp: Bitmap, val widthDp: Float) : DBlock()
    class Table(val rows: List<List<DCell>>) : DBlock()
}

fun decodeSampled(b: ByteArray, targetW: Int): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(b, 0, b.size, o)
    if (o.outWidth <= 0) return null
    var s = 1
    while (o.outWidth / (s * 2) >= targetW && o.outHeight / (s * 2) >= 1) s *= 2
    val o2 = BitmapFactory.Options().apply { inSampleSize = s }
    return try { BitmapFactory.decodeByteArray(b, 0, b.size, o2) } catch (e: OutOfMemoryError) { null }
}

// ============================================================ text files
fun loadText(file: File): List<DBlock> {
    val max = 30L * 1024 * 1024
    val n = minOf(file.length(), max).toInt()
    val bytes = ByteArray(n)
    file.inputStream().use { ins ->
        var off = 0
        while (off < n) { val r = ins.read(bytes, off, n - off); if (r < 0) break; off += r }
    }
    val s = String(bytes, Charsets.UTF_8)
    return s.split('\n').map { line ->
        val l = line.trimEnd('\r').replace("\t", "    ")
        DBlock.Para(
            if (l.isEmpty()) emptyList() else listOf(DRun(l, false, false, false, false, null, 11f, null, true, 0, false)),
            0, 0f, 0f, 0f, null
        )
    }
}

// ============================================================ docx parsing
private class Props {
    var b: Boolean? = null; var i: Boolean? = null; var u: Boolean? = null; var strike: Boolean? = null
    var color: Int? = null; var sz: Float? = null; var bg: Int? = null; var mono: Boolean? = null; var sup: Int? = null
    var jc: Int? = null; var before: Float? = null; var after: Float? = null; var left: Float? = null
    var numId: Int? = null; var ilvl: Int? = null

    fun over(o: Props) {
        o.b?.let { b = it }; o.i?.let { i = it }; o.u?.let { u = it }; o.strike?.let { strike = it }
        o.color?.let { color = it }; o.sz?.let { sz = it }; o.bg?.let { bg = it }; o.mono?.let { mono = it }
        o.sup?.let { sup = it }; o.jc?.let { jc = it }; o.before?.let { before = it }; o.after?.let { after = it }
        o.left?.let { left = it }; o.numId?.let { numId = it }; o.ilvl?.let { ilvl = it }
    }
}

private fun onoff(n: XN?): Boolean? {
    if (n == null) return null
    val v = n.a("val")
    return v == null || (v != "0" && v != "false" && v != "off")
}

private fun hex(s: String?): Int? {
    if (s == null || s.length != 6) return null
    val v = s.toIntOrNull(16) ?: return null
    return v or 0xFF000000.toInt()
}

private fun highlight(s: String?): Int? = when (s) {
    "yellow" -> 0xFFFFFF00.toInt(); "green" -> 0xFF00FF00.toInt(); "cyan" -> 0xFF00FFFF.toInt()
    "magenta" -> 0xFFFF00FF.toInt(); "blue" -> 0xFF8888FF.toInt(); "red" -> 0xFFFF8888.toInt()
    "lightGray" -> 0xFFD3D3D3.toInt(); else -> null
}

private fun readR(n: XN?, p: Props) {
    if (n == null) return
    onoff(n.c("b"))?.let { p.b = it }
    onoff(n.c("i"))?.let { p.i = it }
    n.c("u")?.let { p.u = it.a("val") != "none" }
    onoff(n.c("strike"))?.let { p.strike = it }
    n.c("color")?.let { c -> hex(c.a("val"))?.let { p.color = it } }
    n.c("sz")?.d("val")?.let { p.sz = (it / 2).toFloat() }
    n.c("highlight")?.let { highlight(it.a("val"))?.let { c -> p.bg = c } }
    n.c("shd")?.let { hex(it.a("fill"))?.let { c -> p.bg = c } }
    n.c("rFonts")?.a("ascii")?.let { f ->
        p.mono = f.contains("Courier", true) || f.contains("Consolas", true) || f.contains("Mono", true)
    }
    n.c("vertAlign")?.a("val")?.let { p.sup = if (it == "superscript") 1 else if (it == "subscript") -1 else 0 }
}

private fun readP(n: XN?, p: Props) {
    if (n == null) return
    n.c("jc")?.a("val")?.let {
        p.jc = when (it) { "center" -> 1; "right", "end" -> 2; else -> 0 }
    }
    n.c("spacing")?.let { s ->
        s.d("before")?.let { p.before = (it / 20).toFloat() }
        s.d("after")?.let { p.after = (it / 20).toFloat() }
    }
    n.c("ind")?.let { i -> (i.d("left") ?: i.d("start"))?.let { p.left = (it / 20 * 0.55).toFloat() } }
    n.c("numPr")?.let { np ->
        np.c("ilvl")?.d("val")?.let { p.ilvl = it.toInt() }
        np.c("numId")?.d("val")?.let { p.numId = it.toInt() }
    }
}

private class NumLvl(val fmt: String, val text: String, val start: Int)

private class DocCtx(val pkg: Pkg, val rels: Map<String, Rel>) {
    val styles = HashMap<String, XN>()
    val base = Props()
    var defaultPara: String? = null
    val abstracts = HashMap<Int, Map<Int, NumLvl>>()
    val nums = HashMap<Int, Int>()
    val counters = HashMap<Int, IntArray>()
    var inTable = false

    init {
        pkg.xml("word/styles.xml")?.let { root ->
            root.c("docDefaults")?.let { d ->
                readR(d.path("rPrDefault", "rPr"), base)
                readP(d.path("pPrDefault", "pPr"), base)
            }
            for (s in root.cs("style")) {
                val id = s.a("styleId") ?: continue
                styles[id] = s
                if (s.a("type") == "paragraph" && s.a("default") == "1") defaultPara = id
            }
        }
        pkg.xml("word/numbering.xml")?.let { root ->
            for (a in root.cs("abstractNum")) {
                val id = a.d("abstractNumId")?.toInt() ?: continue
                val m = HashMap<Int, NumLvl>()
                for (l in a.cs("lvl")) {
                    val il = l.d("ilvl")?.toInt() ?: continue
                    m[il] = NumLvl(
                        l.c("numFmt")?.a("val") ?: "decimal", l.c("lvlText")?.a("val") ?: "",
                        l.c("start")?.d("val")?.toInt() ?: 1
                    )
                }
                abstracts[id] = m
            }
            for (n in root.cs("num")) {
                val id = n.d("numId")?.toInt() ?: continue
                n.c("abstractNumId")?.d("val")?.toInt()?.let { nums[id] = it }
            }
        }
    }

    fun style(id: String?, depth: Int = 0): Props {
        val p = Props()
        if (id == null || depth > 8) return p
        val s = styles[id] ?: return p
        p.over(style(s.c("basedOn")?.a("val"), depth + 1))
        readP(s.c("pPr"), p)
        readR(s.c("rPr"), p)
        return p
    }

    fun label(numId: Int, lvl: Int): String {
        val abs = nums[numId]?.let { abstracts[it] } ?: return "•"
        val l = abs[lvl] ?: return "•"
        val cnt = counters.getOrPut(numId) { IntArray(9) }
        val lv = lvl.coerceIn(0, 8)
        cnt[lv] = if (cnt[lv] == 0) l.start else cnt[lv] + 1
        for (k in lv + 1..8) cnt[k] = 0
        if (l.fmt == "bullet") return when (lv) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
        if (l.fmt == "none") return ""
        var t = l.text
        for (k in 0..lv) {
            val f = abs[k]?.fmt ?: "decimal"
            val n = if (cnt[k] == 0) (abs[k]?.start ?: 1) else cnt[k]
            t = t.replace("%${k + 1}", fmtNum(f, n))
        }
        return t
    }

    private fun fmtNum(f: String, n: Int): String = when (f) {
        "lowerLetter" -> ('a' + (n - 1) % 26).toString()
        "upperLetter" -> ('A' + (n - 1) % 26).toString()
        "lowerRoman" -> roman(n).lowercase()
        "upperRoman" -> roman(n)
        "decimalZero" -> n.toString().padStart(2, '0')
        else -> n.toString()
    }

    private fun roman(x: Int): String {
        var n = x
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        for (i in v.indices) while (n >= v[i]) { sb.append(s[i]); n -= v[i] }
        return sb.toString()
    }

    fun blocks(parent: XN?, out: MutableList<DBlock>) {
        if (parent == null) return
        for (k in parent.kids) when (k.name) {
            "p" -> para(k, out)
            "tbl" -> table(k, out)
            "sdt" -> blocks(k.c("sdtContent"), out)
            "sdtContent" -> blocks(k, out)
        }
    }

    private fun table(t: XN, out: MutableList<DBlock>) {
        val grid = t.c("tblGrid")?.cs("gridCol")?.map { (it.d("w") ?: 1000.0).toFloat() } ?: emptyList()
        val rows = ArrayList<List<DCell>>()
        for (tr in t.cs("tr")) {
            val cells = ArrayList<DCell>()
            var col = 0
            for (tc in tr.cs("tc")) {
                val span = tc.path("tcPr", "gridSpan")?.d("val")?.toInt()?.coerceAtLeast(1) ?: 1
                var w = 0f
                for (k in col until col + span) w += grid.getOrNull(k) ?: 1000f
                col += span
                val inner = ArrayList<DBlock>()
                val was = inTable; inTable = true
                blocks(tc, inner)
                inTable = was
                cells.add(DCell(inner, hex(tc.path("tcPr", "shd")?.a("fill")), w))
            }
            if (cells.isNotEmpty()) rows.add(cells)
        }
        if (rows.isNotEmpty()) out.add(DBlock.Table(rows))
    }

    private fun para(p: XN, out: MutableList<DBlock>) {
        val pp = Props()
        pp.over(base)
        val sid = p.path("pPr", "pStyle")?.a("val") ?: defaultPara
        pp.over(style(sid))
        readP(p.c("pPr"), pp)

        val runs = ArrayList<DRun>()
        val imgs = ArrayList<DBlock.Img>()

        fun doRun(r: XN, link: Boolean) {
            val rp = Props()
            rp.over(pp)
            r.path("rPr", "rStyle")?.a("val")?.let { rp.over(style(it)) }
            readR(r.c("rPr"), rp)
            val sb = StringBuilder()
            for (k in r.kids) when (k.name) {
                "t" -> sb.append(k.text)
                "tab" -> sb.append("    ")
                "br", "cr" -> sb.append('\n')
                "noBreakHyphen" -> sb.append('-')
                "drawing", "pict" -> {
                    val blip = k.desc("blip")
                    val rid = blip?.a("r:embed")
                    val path = rid?.let { rels[it]?.target }
                    val bytes = path?.let { pkg.bytes(it) }
                    val bmp = bytes?.let { decodeSampled(it, 1400) }
                    if (bmp != null) {
                        val cx = k.desc("extent")?.d("cx") ?: (bmp.width * 9525.0)
                        imgs.add(DBlock.Img(bmp, (cx / 9525.0).toFloat().coerceAtLeast(24f)))
                    }
                }
            }
            if (sb.isNotEmpty()) runs.add(
                DRun(
                    sb.toString(), rp.b == true, rp.i == true, rp.u == true || link, rp.strike == true,
                    rp.color, rp.sz, rp.bg, rp.mono == true, rp.sup ?: 0, link
                )
            )
        }

        fun walk(n: XN, link: Boolean) {
            for (k in n.kids) when (k.name) {
                "r" -> doRun(k, link)
                "hyperlink" -> walk(k, true)
                "ins", "smartTag", "sdt", "sdtContent", "fldSimple" -> walk(k, link)
            }
        }
        walk(p, false)

        var bullet: String? = null
        var indent = (pp.left ?: 0f).coerceAtMost(60f)
        val nid = pp.numId
        if (nid != null && nid != 0 && (runs.isNotEmpty() || imgs.isEmpty())) {
            val lvl = pp.ilvl ?: 0
            bullet = label(nid, lvl)
            indent = 4f + 20f * lvl
        }
        if (runs.isNotEmpty() || imgs.isEmpty())
            out.add(DBlock.Para(
                runs, pp.jc ?: 0, indent,
                if (inTable) 0f else (pp.before ?: 0f).coerceAtMost(24f),
                if (inTable) (pp.after ?: 0f).coerceAtMost(2f) else (pp.after ?: 6f).coerceAtMost(18f), bullet
            ))
        out.addAll(imgs)
    }
}

fun loadDocx(file: File): List<DBlock> {
    Pkg(file).use { pkg ->
        val main = "word/document.xml"
        val root = pkg.xml(main) ?: throw IllegalStateException("no document")
        val ctx = DocCtx(pkg, pkg.rels(main))
        val out = ArrayList<DBlock>()
        ctx.blocks(root.c("body"), out)
        return out
    }
}

// ============================================================ rendering
private val Paper = Color(0xFFFAFAFA)
private val Ink = Color(0xFF1A1A1A)

@Composable
fun DocViewer(blocks: List<DBlock>, mono: Boolean) {
    var scale by remember { mutableFloatStateOf(1f) }
    LazyColumn(
        Modifier.fillMaxSize().pinch(Unit, { false }) { z, _, _, multi ->
            if (multi && z != 1f) scale = (scale * z).coerceIn(0.6f, 3f)
        },
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 40.dp)
    ) {
        item { Spacer(Modifier.fillMaxWidth().height(14.dp).background(Paper)) }
        items(blocks) { b ->
            Box(Modifier.fillMaxWidth().background(Paper).padding(horizontal = 16.dp)) { BlockView(b, scale) }
        }
        item { Spacer(Modifier.fillMaxWidth().height(14.dp).background(Paper)) }
    }
}

@Composable
private fun BlockView(b: DBlock, scale: Float) {
    when (b) {
        is DBlock.Para -> {
            if (b.runs.isEmpty()) {
                Spacer(Modifier.height((8 * scale + b.before + b.after).dp))
                return
            }
            val text = remember(b, scale) {
                buildAnnotatedString {
                    for (r in b.runs) {
                        val st = SpanStyle(
                            color = if (r.color != null) Color(r.color) else if (r.link) Color(0xFF1155CC) else Color.Unspecified,
                            fontSize = ((r.sizePt ?: 11f) * scale).sp,
                            fontWeight = if (r.bold) FontWeight.Bold else null,
                            fontStyle = if (r.italic) FontStyle.Italic else null,
                            textDecoration = when {
                                r.underline && r.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                r.underline -> TextDecoration.Underline
                                r.strike -> TextDecoration.LineThrough
                                else -> null
                            },
                            background = if (r.bg != null) Color(r.bg) else Color.Unspecified,
                            fontFamily = if (r.mono) FontFamily.Monospace else null,
                            baselineShift = when (r.sup) { 1 -> BaselineShift.Superscript; -1 -> BaselineShift.Subscript; else -> null }
                        )
                        withStyle(st) { append(r.text) }
                    }
                }
            }
            val ta = when (b.align) { 1 -> TextAlign.Center; 2 -> TextAlign.End; 3 -> TextAlign.Justify; else -> TextAlign.Start }
            Row(Modifier.fillMaxWidth().padding(start = b.indentDp.dp, top = b.before.dp, bottom = b.after.dp)) {
                if (b.bullet != null) {
                    Text(b.bullet, color = Ink, fontSize = (11 * scale).sp, modifier = Modifier.widthIn(min = 22.dp).padding(end = 6.dp))
                }
                Text(text, color = Ink, textAlign = ta, modifier = Modifier.weight(1f))
            }
        }
        is DBlock.Img -> {
            val img = remember(b) { b.bmp.asImageBitmap() }
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                Image(
                    img, null,
                    Modifier.widthIn(max = b.widthDp.dp).fillMaxWidth().aspectRatio(b.bmp.width.toFloat() / b.bmp.height),
                    contentScale = ContentScale.Fit
                )
            }
        }
        is DBlock.Table -> {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                for (row in b.rows) TableRowView(row, scale)
            }
        }
    }
}

/** Row: every cell gets its share of the width; row height = tallest cell; borders/fills drawn to full row height. */
@Composable
private fun TableRowView(cells: List<DCell>, scale: Float) {
    val rects = remember { ArrayList<FloatArray>() }
    Layout(
        content = {
            for (c in cells) Column(Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) { c.blocks.forEach { BlockView(it, scale) } }
        },
        modifier = Modifier.fillMaxWidth().drawBehind {
            val sw = 0.5.dp.toPx()
            for ((k, r) in rects.withIndex()) {
                val f = cells.getOrNull(k)?.fill
                if (f != null) drawRect(Color(f), Offset(r[0], 0f), Size(r[1], r[2]))
                drawRect(Color(0xFFB0B0B0), Offset(r[0], 0f), Size(r[1], r[2]), style = Stroke(sw))
            }
        }
    ) { ms, c ->
        val total = cells.sumOf { it.weight.coerceAtLeast(1f).toDouble() }.toFloat()
        val W = c.maxWidth
        var used = 0
        var acc = 0f
        val ws = IntArray(ms.size) { k ->
            acc += cells[k].weight.coerceAtLeast(1f)
            val end = if (k == ms.size - 1) W else (W * acc / total).toInt()
            (end - used).also { used = end }
        }
        val ps = ms.mapIndexed { k, m -> m.measure(Constraints(ws[k], ws[k], 0, Constraints.Infinity)) }
        val h = ps.maxOfOrNull { it.height } ?: 0
        rects.clear()
        var x = 0
        layout(W, h) {
            ps.forEachIndexed { k, p ->
                p.placeRelative(x, 0)
                rects.add(floatArrayOf(x.toFloat(), ws[k].toFloat(), h.toFloat()))
                x += ws[k]
            }
        }
    }
}

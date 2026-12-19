package com.example.docscanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StrikethroughSpan
import android.text.style.UnderlineSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native PPTX renderer: parses the OOXML and paints each slide onto a Bitmap.
 * Handles text (with master/layout inheritance + autofit), shapes, custom geometry, pictures, groups, tables,
 * gradients and backgrounds. Charts / SmartArt show as a labelled box.
 */
class PptxSource(file: File) : PageSource {
    private val pkg = Pkg(file)
    private val pres: XN = pkg.xml("ppt/presentation.xml") ?: throw IllegalStateException("bad pptx")
    private val slidePaths = ArrayList<String>()
    private val w: Double
    private val h: Double
    private val lock = Mutex()
    private val themes = HashMap<String, Theme>()

    init {
        val rels = pkg.rels("ppt/presentation.xml")
        pres.c("sldIdLst")?.cs("sldId")?.forEach { s -> rels[s.a("r:id")]?.target?.let { slidePaths.add(it) } }
        val sz = pres.c("sldSz")
        w = sz?.d("cx") ?: 9144000.0
        h = sz?.d("cy") ?: 6858000.0
    }

    override val count get() = slidePaths.size
    override fun aspect(i: Int) = (h / w).toFloat()
    override fun close() = pkg.close()

    override suspend fun render(i: Int, widthPx: Int): Bitmap? = lock.withLock {
        withContext(Dispatchers.Default) {
            val hPx = (widthPx * h / w).roundToInt().coerceAtLeast(1)
            val bm = Bitmap.createBitmap(widthPx, hPx, Bitmap.Config.ARGB_8888)
            val c = Canvas(bm)
            c.drawColor(Color.WHITE)
            try { drawSlide(c, slidePaths[i], i + 1, widthPx / w) } catch (e: Exception) {}
            bm
        }
    }

    private fun drawSlide(c: Canvas, path: String, no: Int, k: Double) {
        val slide = pkg.xml(path) ?: return
        val srels = pkg.rels(path)
        val layoutPath = srels.values.firstOrNull { it.type.endsWith("/slideLayout") }?.target
        val layout = layoutPath?.let { pkg.xml(it) }
        val lrels = layoutPath?.let { pkg.rels(it) } ?: emptyMap()
        val masterPath = lrels.values.firstOrNull { it.type.endsWith("/slideMaster") }?.target
        val master = masterPath?.let { pkg.xml(it) }
        val mrels = masterPath?.let { pkg.rels(it) } ?: emptyMap()
        val themePath = mrels.values.firstOrNull { it.type.endsWith("/theme") }?.target ?: ""
        val theme = themes.getOrPut(themePath) { parseTheme(pkg, themePath) }
        val clrMap = HashMap<String, String>()
        master?.c("clrMap")?.attrs?.let { clrMap.putAll(it) }
        val cx = Cx(
            c, k, theme, clrMap, no, pkg,
            layout?.path("cSld", "spTree"), master?.path("cSld", "spTree"),
            pres.c("defaultTextStyle"), master?.c("txStyles"), Tf(k, k, 0.0, 0.0)
        )
        val full = RectF(0f, 0f, c.width.toFloat(), c.height.toFloat())
        // background: slide, then layout, then master
        for ((root, rels) in listOf(slide to srels, layout to lrels, master to mrels)) {
            val bg = root?.path("cSld", "bg") ?: continue
            val pr = bg.c("bgPr")
            if (pr != null) {
                drawFill(cx, pr.kids.firstOrNull { it.name in FILLS }, full, rels, null)
                break
            }
            val ref = bg.c("bgRef")
            if (ref != null) {
                val col = colorOf(cx, ref.kids.firstOrNull(), null)
                if (col != null) c.drawRect(full, Paint().apply { color = col })
                break
            }
        }
        if (slide.a("showMasterSp") != "0") {
            if (layout?.a("showMasterSp") != "0") drawTree(cx, cx.masterTree, mrels, cx.root, false)
            drawTree(cx, cx.layoutTree, lrels, cx.root, false)
        }
        drawTree(cx, slide.path("cSld", "spTree"), srels, cx.root, true)
    }
}

// ============================================================ context + helpers
private val FILLS = setOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill")

private class Theme(val colors: Map<String, Int>, val major: String, val minor: String)

private class Tf(val sx: Double, val sy: Double, val tx: Double, val ty: Double)

private class Cx(
    val canvas: Canvas, val k: Double, val theme: Theme, val clrMap: Map<String, String>, val slideNo: Int,
    val pkg: Pkg, val layoutTree: XN?, val masterTree: XN?, val presDefault: XN?, val masterTx: XN?, val root: Tf
)

private class Xf(val x: Double, val y: Double, val w: Double, val h: Double, val rot: Double, val flipH: Boolean, val flipV: Boolean)

private fun xfrm(n: XN?): Xf? {
    if (n == null) return null
    val off = n.c("off") ?: return null
    val ext = n.c("ext") ?: return null
    return Xf(
        off.d("x") ?: 0.0, off.d("y") ?: 0.0, ext.d("cx") ?: 0.0, ext.d("cy") ?: 0.0,
        (n.d("rot") ?: 0.0) / 60000.0, n.a("flipH") == "1" || n.a("flipH") == "true",
        n.a("flipV") == "1" || n.a("flipV") == "true"
    )
}

private fun rectOf(x: Xf, tf: Tf) = RectF(
    (x.x * tf.sx + tf.tx).toFloat(), (x.y * tf.sy + tf.ty).toFloat(),
    ((x.x + x.w) * tf.sx + tf.tx).toFloat(), ((x.y + x.h) * tf.sy + tf.ty).toFloat()
)

private fun parseTheme(pkg: Pkg, path: String): Theme {
    val root = if (path.isEmpty()) null else pkg.xml(path)
    val m = HashMap<String, Int>()
    root?.path("themeElements", "clrScheme")?.kids?.forEach { k ->
        val c = k.kids.firstOrNull()
        val v = when (c?.name) { "srgbClr" -> hexc(c.a("val")); "sysClr" -> hexc(c.a("lastClr")); else -> null }
        if (v != null) m[k.name] = v
    }
    if ("dk1" !in m) m["dk1"] = Color.BLACK
    if ("lt1" !in m) m["lt1"] = Color.WHITE
    val fs = root?.path("themeElements", "fontScheme")
    return Theme(
        m, fs?.path("majorFont", "latin")?.a("typeface") ?: "Calibri",
        fs?.path("minorFont", "latin")?.a("typeface") ?: "Calibri"
    )
}

private fun hexc(s: String?): Int? {
    if (s == null || s.length != 6) return null
    val v = s.toIntOrNull(16) ?: return null
    return v or 0xFF000000.toInt()
}

// ------------------------------------------------------------ colors
private fun colorOf(cx: Cx, n: XN?, ph: Int?): Int? {
    if (n == null) return null
    var col: Int = when (n.name) {
        "srgbClr" -> hexc(n.a("val")) ?: Color.BLACK
        "sysClr" -> hexc(n.a("lastClr")) ?: (if (n.a("val") == "window") Color.WHITE else Color.BLACK)
        "prstClr" -> when (n.a("val")) {
            "white" -> Color.WHITE; "red" -> Color.RED; "green" -> Color.GREEN; "blue" -> Color.BLUE
            "yellow" -> Color.YELLOW; "gray", "grey" -> Color.GRAY; else -> Color.BLACK
        }
        "schemeClr" -> {
            val v = n.a("val") ?: ""
            if (v == "phClr") ph ?: Color.BLACK
            else {
                val mapped = cx.clrMap[v] ?: when (v) { "bg1" -> "lt1"; "tx1" -> "dk1"; "bg2" -> "lt2"; "tx2" -> "dk2"; else -> v }
                cx.theme.colors[mapped] ?: Color.BLACK
            }
        }
        else -> return null
    }
    var alpha = 255
    var lumMod = 1.0; var lumOff = 0.0; var satMod = 1.0
    var hsl = false
    for (m in n.kids) {
        val v = (m.d("val") ?: 100000.0) / 100000.0
        when (m.name) {
            "alpha" -> alpha = (v * 255).roundToInt().coerceIn(0, 255)
            "lumMod" -> { lumMod *= v; hsl = true }
            "lumOff" -> { lumOff += v; hsl = true }
            "satMod" -> { satMod *= v; hsl = true }
            "tint" -> col = Color.rgb(
                (255 - (255 - Color.red(col)) * v).roundToInt(), (255 - (255 - Color.green(col)) * v).roundToInt(),
                (255 - (255 - Color.blue(col)) * v).roundToInt()
            )
            "shade" -> col = Color.rgb(
                (Color.red(col) * v).roundToInt(), (Color.green(col) * v).roundToInt(), (Color.blue(col) * v).roundToInt()
            )
        }
    }
    if (hsl) col = hslAdjust(col, lumMod, lumOff, satMod)
    return Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col))
}

private fun hslAdjust(c: Int, lumMod: Double, lumOff: Double, satMod: Double): Int {
    val r = Color.red(c) / 255.0; val g = Color.green(c) / 255.0; val b = Color.blue(c) / 255.0
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
    var l = (mx + mn) / 2
    var s = 0.0; var h = 0.0
    val d = mx - mn
    if (d > 1e-9) {
        s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
        h = when (mx) {
            r -> (g - b) / d + (if (g < b) 6 else 0)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        } / 6
    }
    l = (l * lumMod + lumOff).coerceIn(0.0, 1.0)
    s = (s * satMod).coerceIn(0.0, 1.0)
    fun f(p: Double, q: Double, t0: Double): Double {
        var t = t0
        if (t < 0) t += 1; if (t > 1) t -= 1
        return when {
            t < 1.0 / 6 -> p + (q - p) * 6 * t
            t < 0.5 -> q
            t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
            else -> p
        }
    }
    if (s == 0.0) { val v = (l * 255).roundToInt(); return Color.rgb(v, v, v) }
    val q = if (l < 0.5) l * (1 + s) else l + s - l * s
    val p = 2 * l - q
    return Color.rgb(
        (f(p, q, h + 1.0 / 3) * 255).roundToInt(), (f(p, q, h) * 255).roundToInt(), (f(p, q, h - 1.0 / 3) * 255).roundToInt()
    )
}

// ------------------------------------------------------------ fills + lines
private fun gradShader(cx: Cx, g: XN, r: RectF): Shader? {
    val stops = g.c("gsLst")?.cs("gs") ?: return null
    if (stops.size < 2) return null
    val colors = IntArray(stops.size) { colorOf(cx, stops[it].kids.firstOrNull(), null) ?: Color.WHITE }
    val pos = FloatArray(stops.size)
    var last = 0f
    for (i in stops.indices) {
        last = max(last, ((stops[i].d("pos") ?: 0.0) / 100000.0).toFloat())
        pos[i] = last.coerceIn(0f, 1f)
    }
    if (g.c("path") != null) {
        return RadialGradient(r.centerX(), r.centerY(), max(r.width(), r.height()) / 2f, colors, pos, Shader.TileMode.CLAMP)
    }
    val ang = Math.toRadians((g.c("lin")?.d("ang") ?: 0.0) / 60000.0)
    val dx = cos(ang).toFloat(); val dy = sin(ang).toFloat()
    val half = (abs(r.width() * dx) + abs(r.height() * dy)) / 2f
    return LinearGradient(
        r.centerX() - dx * half, r.centerY() - dy * half, r.centerX() + dx * half, r.centerY() + dy * half,
        colors, pos, Shader.TileMode.CLAMP
    )
}

/** Paints a fill node (solid/grad/blip/patt) into rect r (or along path). */
private fun drawFill(cx: Cx, f: XN?, r: RectF, rels: Map<String, Rel>, path: Path?, ph: Int? = null) {
    if (f == null) return
    val c = cx.canvas
    fun paintShape(p: Paint) { if (path != null) c.drawPath(path, p) else c.drawRect(r, p) }
    when (f.name) {
        "solidFill" -> colorOf(cx, f.kids.firstOrNull(), ph)?.let { paintShape(Paint(Paint.ANTI_ALIAS_FLAG).apply { color = it }) }
        "pattFill" -> colorOf(cx, f.c("fgClr")?.kids?.firstOrNull(), ph)?.let { paintShape(Paint(Paint.ANTI_ALIAS_FLAG).apply { color = it }) }
        "gradFill" -> gradShader(cx, f, r)?.let { paintShape(Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = it }) }
        "blipFill" -> {
            val bytes = rels[f.c("blip")?.a("r:embed")]?.target?.let { cx.pkg.bytes(it) } ?: return
            val bmp = decodeSampled(bytes, max(1, r.width().toInt())) ?: return
            c.save()
            if (path != null) c.clipPath(path) else c.clipRect(r)
            c.drawBitmap(bmp, srcRect(bmp, f.c("srcRect")), r, Paint(Paint.FILTER_BITMAP_FLAG))
            c.restore()
        }
    }
}

private fun srcRect(b: Bitmap, s: XN?): Rect {
    fun p(n: String) = ((s?.d(n) ?: 0.0) / 100000.0)
    return Rect(
        (b.width * p("l")).toInt(), (b.height * p("t")).toInt(),
        (b.width * (1 - p("r"))).toInt().coerceAtLeast(1), (b.height * (1 - p("b"))).toInt().coerceAtLeast(1)
    )
}

private fun lineOf(cx: Cx, spPr: XN?, style: XN?): Paint? {
    val ln = spPr?.c("ln")
    if (ln?.c("noFill") != null) return null
    var col = colorOf(cx, ln?.c("solidFill")?.kids?.firstOrNull(), null)
        ?: ln?.c("gradFill")?.c("gsLst")?.cs("gs")?.firstOrNull()?.let { colorOf(cx, it.kids.firstOrNull(), null) }
    var wEmu = ln?.d("w")
    val lr = style?.c("lnRef")
    if (col == null && lr != null && (lr.a("idx")?.toIntOrNull() ?: 0) > 0) {
        col = colorOf(cx, lr.kids.firstOrNull(), null)
        if (wEmu == null) wEmu = 12700.0
    }
    if (col == null) return null
    val sw = max(1f, ((wEmu ?: 12700.0) * cx.k).toFloat())
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.style = Paint.Style.STROKE
    p.color = col
    p.strokeWidth = sw
    p.strokeJoin = Paint.Join.ROUND
    when (ln?.c("prstDash")?.a("val")) {
        null, "solid" -> {}
        "dot", "sysDot" -> p.pathEffect = DashPathEffect(floatArrayOf(sw, sw * 1.5f), 0f)
        "sysDash" -> p.pathEffect = DashPathEffect(floatArrayOf(sw * 3, sw), 0f)
        "lgDash" -> p.pathEffect = DashPathEffect(floatArrayOf(sw * 8, sw * 3), 0f)
        else -> p.pathEffect = DashPathEffect(floatArrayOf(sw * 4, sw * 3), 0f)
    }
    return p
}

// ------------------------------------------------------------ geometry
private fun geom(spPr: XN?, r: RectF): Path {
    val cg = spPr?.c("custGeom")
    if (cg != null) return custPath(cg, r)
    val pg = spPr?.c("prstGeom")
    val prst = pg?.a("prst") ?: "rect"
    fun adj(name: String, def: Double): Float =
        ((pg?.c("avLst")?.cs("gd")?.firstOrNull { it.a("name") == name }?.a("fmla")?.removePrefix("val ")?.trim()
            ?.toDoubleOrNull() ?: def) / 100000.0).toFloat()
    val p = Path()
    val w = r.width(); val h = r.height(); val m = min(w, h)
    fun poly(vararg pts: Float) {
        p.moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) { p.lineTo(pts[i], pts[i + 1]); i += 2 }
        p.close()
    }
    when (prst) {
        "roundRect" -> { val rad = m * adj("adj", 16667.0); p.addRoundRect(r, rad, rad, Path.Direction.CW) }
        "ellipse" -> p.addOval(r, Path.Direction.CW)
        "line", "straightConnector1" -> { p.moveTo(r.left, r.top); p.lineTo(r.right, r.bottom) }
        "triangle" -> poly(r.left + w * adj("adj", 50000.0), r.top, r.right, r.bottom, r.left, r.bottom)
        "rtTriangle" -> poly(r.left, r.top, r.right, r.bottom, r.left, r.bottom)
        "diamond" -> poly(r.centerX(), r.top, r.right, r.centerY(), r.centerX(), r.bottom, r.left, r.centerY())
        "parallelogram" -> { val o = m * adj("adj", 25000.0); poly(r.left + o, r.top, r.right, r.top, r.right - o, r.bottom, r.left, r.bottom) }
        "homePlate" -> { val o = m * adj("adj", 50000.0); poly(r.left, r.top, r.right - o, r.top, r.right, r.centerY(), r.right - o, r.bottom, r.left, r.bottom) }
        "chevron" -> { val o = m * adj("adj", 50000.0); poly(r.left, r.top, r.right - o, r.top, r.right, r.centerY(), r.right - o, r.bottom, r.left, r.bottom, r.left + o, r.centerY()) }
        "hexagon" -> { val o = m * adj("adj", 25000.0); poly(r.left + o, r.top, r.right - o, r.top, r.right, r.centerY(), r.right - o, r.bottom, r.left + o, r.bottom, r.left, r.centerY()) }
        "rightArrow" -> {
            val t = h * adj("adj1", 50000.0) / 2f
            val hl = m * adj("adj2", 50000.0)
            val cy = r.centerY()
            poly(r.left, cy - t, r.right - hl, cy - t, r.right - hl, r.top, r.right, cy, r.right - hl, r.bottom, r.right - hl, cy + t, r.left, cy + t)
        }
        else -> p.addRect(r, Path.Direction.CW)
    }
    return p
}

private fun custPath(cg: XN, r: RectF): Path {
    val out = Path()
    for (pe in cg.c("pathLst")?.cs("path") ?: emptyList()) {
        val pw = (pe.d("w") ?: r.width().toDouble()).takeIf { it > 0 } ?: r.width().toDouble()
        val ph = (pe.d("h") ?: r.height().toDouble()).takeIf { it > 0 } ?: r.height().toDouble()
        val sx = r.width() / pw; val sy = r.height() / ph
        fun X(n: XN) = (r.left + (n.a("x")?.toDoubleOrNull() ?: 0.0) * sx).toFloat()
        fun Y(n: XN) = (r.top + (n.a("y")?.toDoubleOrNull() ?: 0.0) * sy).toFloat()
        var cxp = 0f; var cyp = 0f
        for (s in pe.kids) when (s.name) {
            "moveTo" -> s.c("pt")?.let { out.moveTo(X(it), Y(it)); cxp = X(it); cyp = Y(it) }
            "lnTo" -> s.c("pt")?.let { out.lineTo(X(it), Y(it)); cxp = X(it); cyp = Y(it) }
            "cubicBezTo" -> { val q = s.cs("pt"); if (q.size == 3) { out.cubicTo(X(q[0]), Y(q[0]), X(q[1]), Y(q[1]), X(q[2]), Y(q[2])); cxp = X(q[2]); cyp = Y(q[2]) } }
            "quadBezTo" -> { val q = s.cs("pt"); if (q.size == 2) { out.quadTo(X(q[0]), Y(q[0]), X(q[1]), Y(q[1])); cxp = X(q[1]); cyp = Y(q[1]) } }
            "arcTo" -> {
                val wr = ((s.d("wR") ?: 0.0) * sx).toFloat(); val hr = ((s.d("hR") ?: 0.0) * sy).toFloat()
                val st = (s.d("stAng") ?: 0.0) / 60000.0; val sw = (s.d("swAng") ?: 0.0) / 60000.0
                val a0 = Math.toRadians(st)
                val ccx = cxp - wr * cos(a0).toFloat(); val ccy = cyp - hr * sin(a0).toFloat()
                out.arcTo(RectF(ccx - wr, ccy - hr, ccx + wr, ccy + hr), st.toFloat(), sw.toFloat())
                val a1 = Math.toRadians(st + sw)
                cxp = ccx + wr * cos(a1).toFloat(); cyp = ccy + hr * sin(a1).toFloat()
            }
            "close" -> out.close()
        }
    }
    return out
}

// ============================================================ shape tree
private fun phOf(n: XN): XN? = n.c("nvSpPr")?.c("nvPr")?.c("ph")

private fun normPh(t: String?): String = when (t) { "ctrTitle", "title" -> "title"; null, "body", "subTitle", "obj" -> "body"; else -> t }

private fun findPh(tree: XN?, ph: XN): XN? {
    val sps = tree?.cs("sp") ?: return null
    val idx = ph.a("idx")
    if (idx != null) sps.firstOrNull { phOf(it)?.a("idx") == idx }?.let { return it }
    val t = normPh(ph.a("type"))
    return sps.firstOrNull { val p = phOf(it); p != null && normPh(p.a("type")) == t }
}

private fun drawTree(cx: Cx, tree: XN?, rels: Map<String, Rel>, tf: Tf, onSlide: Boolean) {
    if (tree == null) return
    for (n in tree.kids) {
        try {
            when (n.name) {
                "sp", "cxnSp" -> drawSp(cx, n, rels, tf, onSlide)
                "pic" -> drawPic(cx, n, rels, tf)
                "graphicFrame" -> drawFrame(cx, n, rels, tf)
                "grpSp" -> {
                    val g = n.c("grpSpPr")?.c("xfrm")
                    val off = g?.c("off"); val ext = g?.c("ext"); val cho = g?.c("chOff"); val che = g?.c("chExt")
                    var t2 = tf
                    if (off != null && ext != null && cho != null && che != null) {
                        val cw = che.d("cx") ?: 0.0; val ch = che.d("cy") ?: 0.0
                        val kx = if (cw > 0) (ext.d("cx") ?: cw) / cw else 1.0
                        val ky = if (ch > 0) (ext.d("cy") ?: ch) / ch else 1.0
                        t2 = Tf(
                            tf.sx * kx, tf.sy * ky,
                            tf.sx * ((off.d("x") ?: 0.0) - (cho.d("x") ?: 0.0) * kx) + tf.tx,
                            tf.sy * ((off.d("y") ?: 0.0) - (cho.d("y") ?: 0.0) * ky) + tf.ty
                        )
                    }
                    drawTree(cx, n, rels, t2, onSlide)
                }
            }
        } catch (e: Exception) { /* skip broken shape */ }
    }
}

private fun drawSp(cx: Cx, sp: XN, rels: Map<String, Rel>, tf: Tf, onSlide: Boolean) {
    val spPr = sp.c("spPr")
    val style = sp.c("style")
    val ph = phOf(sp)
    if (ph != null && !onSlide) return
    val layPh = if (ph != null) findPh(cx.layoutTree, ph) else null
    val masPh = if (ph != null) findPh(cx.masterTree, ph) else null
    val own = xfrm(spPr?.c("xfrm"))
    val xf = own ?: xfrm(layPh?.path("spPr", "xfrm")) ?: xfrm(masPh?.path("spPr", "xfrm")) ?: return
    val r = rectOf(xf, if (own != null) tf else cx.root)
    val c = cx.canvas
    c.save()
    if (xf.rot != 0.0) c.rotate(xf.rot.toFloat(), r.centerX(), r.centerY())

    // geometry
    val geomSrc = if (spPr?.c("prstGeom") != null || spPr?.c("custGeom") != null) spPr else (layPh?.c("spPr") ?: masPh?.c("spPr") ?: spPr)
    c.save()
    if (xf.flipH || xf.flipV) c.scale(if (xf.flipH) -1f else 1f, if (xf.flipV) -1f else 1f, r.centerX(), r.centerY())
    val path = geom(geomSrc, r)
    var fillNode = spPr?.kids?.firstOrNull { it.name in FILLS }
    if (fillNode == null) {
        val fr = style?.c("fillRef")
        val fc = fr?.kids?.firstOrNull()
        if ((fr?.a("idx")?.toIntOrNull() ?: 0) > 0 && fc != null) {
            fillNode = XN("solidFill", emptyMap()).also { it.kids.add(fc) }
        }
    }
    drawFill(cx, fillNode, r, rels, path)
    lineOf(cx, spPr, style)?.let { c.drawPath(path, it) }
    c.restore()

    // text
    val tb = sp.c("txBody")
    if (tb != null) {
        val body = listOf(tb.c("bodyPr"), layPh?.path("txBody", "bodyPr"), masPh?.path("txBody", "bodyPr"))
        val kind = when {
            ph == null -> null
            normPh(ph.a("type")) == "title" -> "titleStyle"
            ph.a("type") in setOf("dt", "ftr", "sldNum") -> "otherStyle"
            else -> "bodyStyle"
        }
        val lst = listOf(
            tb.c("lstStyle"), layPh?.path("txBody", "lstStyle"), masPh?.path("txBody", "lstStyle"),
            kind?.let { cx.masterTx?.c(it) }, if (kind == null) cx.masterTx?.c("otherStyle") else null, cx.presDefault
        )
        drawTextBody(cx, tb, body, lst, r)
    }
    c.restore()
}

private fun drawPic(cx: Cx, pic: XN, rels: Map<String, Rel>, tf: Tf) {
    val spPr = pic.c("spPr")
    val xf = xfrm(spPr?.c("xfrm")) ?: return
    val r = rectOf(xf, tf)
    val target = rels[pic.path("blipFill", "blip")?.a("r:embed")]?.target ?: return
    val bytes = cx.pkg.bytes(target) ?: return
    val bmp = decodeSampled(bytes, max(1, r.width().toInt())) ?: return
    val c = cx.canvas
    c.save()
    if (xf.rot != 0.0) c.rotate(xf.rot.toFloat(), r.centerX(), r.centerY())
    val path = geom(spPr, r)
    if (spPr?.c("prstGeom")?.a("prst").let { it != null && it != "rect" } || spPr?.c("custGeom") != null) c.clipPath(path)
    if (xf.flipH || xf.flipV) c.scale(if (xf.flipH) -1f else 1f, if (xf.flipV) -1f else 1f, r.centerX(), r.centerY())
    c.drawBitmap(bmp, srcRect(bmp, pic.path("blipFill", "srcRect")), r, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    lineOf(cx, spPr, null)?.let { c.drawPath(path, it) }
    c.restore()
}

private fun drawFrame(cx: Cx, fr: XN, rels: Map<String, Rel>, tf: Tf) {
    val xf = xfrm(fr.c("xfrm")) ?: return
    val r = rectOf(xf, tf)
    val tbl = fr.path("graphic", "graphicData")?.c("tbl")
    if (tbl != null) { drawTable(cx, tbl, r); return }
    val c = cx.canvas
    c.drawRoundRect(r, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14000000 })
    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF777777.toInt(); textSize = min(r.height() / 6f, 36f); textAlign = Paint.Align.CENTER }
    val uri = fr.path("graphic", "graphicData")?.a("uri") ?: ""
    val label = if (uri.contains("chart")) "Chart" else if (uri.contains("diagram")) "Diagram" else "Object"
    c.drawText(label, r.centerX(), r.centerY() + tp.textSize / 3f, tp)
}

// ============================================================ tables
private fun drawTable(cx: Cx, tbl: XN, r: RectF) {
    val c = cx.canvas
    val k = cx.k
    val cols = tbl.c("tblGrid")?.cs("gridCol")?.map { ((it.d("w") ?: 914400.0) * k).toFloat() } ?: return
    val styled = tbl.path("tblPr", "tableStyleId") != null
    val firstRow = tbl.path("tblPr")?.a("firstRow") == "1"
    val band = tbl.path("tblPr")?.a("bandRow") == "1"
    val accent = cx.theme.colors["accent1"] ?: 0xFF4472C4.toInt()
    var y = r.top
    var rowIdx = 0
    for (tr in tbl.cs("tr")) {
        val minH = ((tr.d("h") ?: 370840.0) * k).toFloat()
        val header = styled && firstRow && rowIdx == 0
        // pass 1: lay out cell text to find the real row height
        class Cell(val x: Float, val w: Float, val layouts: List<TextBlock>, val tcPr: XN?, val textH: Float)
        val cells = ArrayList<Cell>()
        var x = r.left; var col = 0; var rowH = minH
        for (tc in tr.cs("tc")) {
            val span = tc.a("gridSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            var cw = 0f
            for (j in col until min(col + span, cols.size)) cw += cols[j]
            col += span
            if (tc.a("hMerge") == "1" || tc.a("vMerge") == "1") { x += cw; continue }
            val pr = tc.c("tcPr")
            val ml = ((pr?.d("marL") ?: 91440.0) * k).toFloat(); val mr = ((pr?.d("marR") ?: 91440.0) * k).toFloat()
            val mt = ((pr?.d("marT") ?: 45720.0) * k).toFloat(); val mb = ((pr?.d("marB") ?: 45720.0) * k).toFloat()
            val lst = listOf(tc.c("txBody")?.c("lstStyle"), cx.masterTx?.c("otherStyle"), cx.presDefault)
            val bl = buildParas(cx, tc.c("txBody"), lst, max(10f, cw - ml - mr), 1.0, 0.0, if (header) Color.WHITE else null, header)
            val th = bl.sumOf { (it.before + it.layout.height + it.after).toDouble() }.toFloat()
            rowH = max(rowH, th + mt + mb)
            cells.add(Cell(x + ml, cw, bl, pr, th))
            x += cw
        }
        // pass 2: draw
        for (cell in cells) {
            val left = cell.x - ((cell.tcPr?.d("marL") ?: 91440.0) * k).toFloat()
            val rect = RectF(left, y, left + cell.w, y + rowH)
            var fill = colorOf(cx, cell.tcPr?.c("solidFill")?.kids?.firstOrNull(), null)
            if (fill == null && styled) {
                fill = if (header) accent
                else if (band) Color.argb(if (rowIdx % 2 == 1) 64 else 32, Color.red(accent), Color.green(accent), Color.blue(accent))
                else null
            }
            if (fill != null) c.drawRect(rect, Paint().apply { color = fill })
            val mt = ((cell.tcPr?.d("marT") ?: 45720.0) * k).toFloat()
            val anchor = cell.tcPr?.a("anchor")
            var ty = rect.top + mt
            if (anchor == "ctr") ty = rect.top + (rowH - cell.textH) / 2f
            if (anchor == "b") ty = rect.bottom - mt - cell.textH
            paintBlocks(c, cell.layouts, cell.x, ty)
            for (side in listOf("lnL", "lnR", "lnT", "lnB")) {
                val ln = cell.tcPr?.c(side) ?: continue
                val lnNode = XN("ln", ln.attrs).also { it.kids.addAll(ln.kids) }
                lineOf(cx, XN("spPr", emptyMap()).also { it.kids.add(lnNode) }, null)?.let { p ->
                    when (side) {
                        "lnL" -> c.drawLine(rect.left, rect.top, rect.left, rect.bottom, p)
                        "lnR" -> c.drawLine(rect.right, rect.top, rect.right, rect.bottom, p)
                        "lnT" -> c.drawLine(rect.left, rect.top, rect.right, rect.top, p)
                        else -> c.drawLine(rect.left, rect.bottom, rect.right, rect.bottom, p)
                    }
                }
            }
        }
        y += rowH
        rowIdx++
    }
}

// ============================================================ text
private class TextBlock(
    val layout: StaticLayout, val x: Float, val before: Float, val after: Float,
    val bullet: String?, val bulletX: Float, val bpaint: TextPaint?
)

private class TfSpan(val tf: Typeface) : MetricAffectingSpan() {
    override fun updateDrawState(p: TextPaint) { p.typeface = tf }
    override fun updateMeasureState(p: TextPaint) { p.typeface = tf }
}

/** Bundled metric-compatible fonts (assets/fonts): Carlito=Calibri, Liberation=Arial/Times/Courier, Caladea=Cambria. */
object Fonts {
    private var am: android.content.res.AssetManager? = null
    private val cache = HashMap<String, Typeface?>()
    fun init(ctx: android.content.Context) { if (am == null) am = ctx.applicationContext.assets }

    private fun has(n: String, vararg k: String) = k.any { n.contains(it, true) }

    private fun baseOf(n: String): String = when {
        has(n, "Courier", "Consolas", "Mono", "Lucida Console", "Menlo") -> "LiberationMono"
        has(n, "Narrow", "Condensed") -> "LiberationSansNarrow"
        has(n, "Cambria", "Caladea") -> "Caladea"
        has(n, "Times", "Georgia", "Garamond", "Palatino", "Book", "Minion") ||
            (has(n, "Serif") && !has(n, "Sans")) -> "LiberationSerif"
        has(n, "Calibri", "Carlito", "Candara", "Corbel", "Aptos") -> "Carlito"
        else -> "LiberationSans"
    }

    fun get(name: String, bold: Boolean, italic: Boolean): Typeface? {
        val base = baseOf(name)
        val suf = if (base == "LiberationSansNarrow") { if (bold) "Bold" else "Regular" }
        else if (bold && italic) "BoldItalic" else if (bold) "Bold" else if (italic) "Italic" else "Regular"
        val f = "$base-$suf"
        return synchronized(cache) {
            if (!cache.containsKey(f)) {
                cache[f] = try { Typeface.createFromAsset(am, "fonts/$f.ttf") } catch (e: Throwable) { null }
            }
            cache[f]
        }
    }
}

private fun tfOf(cx: Cx, name0: String?, bold: Boolean, italic: Boolean): Typeface {
    var name = name0 ?: cx.theme.minor
    if (name == "+mj-lt") name = cx.theme.major
    if (name == "+mn-lt") name = cx.theme.minor
    Fonts.get(name, bold, italic)?.let { return it }
    val fam = when {
        name.contains("Courier", true) || name.contains("Consolas", true) || name.contains("Mono", true) -> "monospace"
        name.contains("Times", true) || name.contains("Georgia", true) || name.contains("Cambria", true) ||
            name.contains("Garamond", true) || name.contains("Palatino", true) || name.contains("Book", true) -> "serif"
        name.contains("Condensed", true) || name.contains("Narrow", true) -> "sans-serif-condensed"
        else -> "sans-serif"
    }
    val st = if (bold && italic) Typeface.BOLD_ITALIC else if (bold) Typeface.BOLD else if (italic) Typeface.ITALIC else Typeface.NORMAL
    return Typeface.create(fam, st)
}

private fun bulletGlyph(ch: String, font: String?): String {
    if (font != null && (font.contains("Wingdings", true) || font.contains("Symbol", true))) {
        return when (ch) { "§" -> "▪"; "Ø" -> "➢"; "ü" -> "✓"; "l", "n" -> "●"; "q" -> "❑"; "v" -> "❖"; else -> "•" }
    }
    return ch
}

private fun buildParas(
    cx: Cx, tb: XN?, chain: List<XN?>, widthPx: Float, fs: Double, lnRed: Double,
    forceColor: Int? = null, forceBold: Boolean = false
): List<TextBlock> {
    val out = ArrayList<TextBlock>()
    if (tb == null) return out
    val k = cx.k
    var autoN = 0; var lastAutoLvl = -1
    var first = true
    for (p in tb.cs("p")) {
        val pPr = p.c("pPr")
        val lvl = (pPr?.a("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
        val cp = ArrayList<XN>()
        pPr?.let { cp.add(it) }
        for (ch in chain) ch?.c("lvl${lvl + 1}pPr")?.let { cp.add(it) }
        fun pa(n: String): String? = cp.firstNotNullOfOrNull { it.a(n) }
        fun defA(n: String): String? = cp.firstNotNullOfOrNull { it.c("defRPr")?.a(n) }
        fun defC(n: String): XN? = cp.firstNotNullOfOrNull { it.c("defRPr")?.c(n) }

        var marL = ((pa("marL")?.toDoubleOrNull() ?: 0.0) * k).toFloat()
        var indent = ((pa("indent")?.toDoubleOrNull() ?: 0.0) * k).toFloat()
        val algn = pa("algn")

        // text runs
        val sb = SpannableStringBuilder()
        var baseSz: Double? = null
        var baseColor: Int? = null
        data class Span(val s: Int, val e: Int, val px: Float, val color: Int, val tf: Typeface, val u: Boolean, val st: Boolean)
        val spans = ArrayList<Span>()
        for (r in p.kids) {
            val text = when (r.name) {
                "r" -> r.c("t")?.text?.toString() ?: ""
                "fld" -> if (r.a("type") == "slidenum") cx.slideNo.toString() else (r.c("t")?.text?.toString() ?: "")
                "br" -> "\n"
                else -> continue
            }
            if (text.isEmpty()) continue
            val rPr = r.c("rPr")
            fun ra(n: String): String? = rPr?.a(n) ?: defA(n)
            val sz = (ra("sz")?.toDoubleOrNull() ?: 1800.0)
            val px = (sz / 100.0 * 12700.0 * k * fs).toFloat()
            val col = forceColor ?: colorOf(cx, (rPr?.c("solidFill") ?: defC("solidFill"))?.kids?.firstOrNull(), null) ?: Color.BLACK
            val bold = forceBold || ra("b") == "1"
            val italic = ra("i") == "1"
            val font = rPr?.c("latin")?.a("typeface") ?: defC("latin")?.a("typeface")
            val t = if (ra("cap") == "all") text.uppercase() else text
            val s0 = sb.length
            sb.append(t)
            if (baseSz == null) { baseSz = sz; baseColor = col }
            spans.add(Span(s0, sb.length, px, col, tfOf(cx, font, bold, italic), (ra("u") ?: "none") != "none", ra("strike")?.let { it != "noStrike" } == true))
        }
        if (baseSz == null) {
            baseSz = p.c("endParaRPr")?.d("sz") ?: defA("sz")?.toDoubleOrNull() ?: 1800.0
        }
        val basePx = (baseSz / 100.0 * 12700.0 * k * fs).toFloat()
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
        tp.textSize = max(1f, basePx)
        tp.color = baseColor ?: Color.BLACK
        for (s in spans) {
            sb.setSpan(AbsoluteSizeSpan(max(1, s.px.roundToInt()), false), s.s, s.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(s.color), s.s, s.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(TfSpan(s.tf), s.s, s.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.u) sb.setSpan(UnderlineSpan(), s.s, s.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.st) sb.setSpan(StrikethroughSpan(), s.s, s.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // bullet
        var bullet: String? = null
        val bu = cp.firstOrNull { it.c("buNone") != null || it.c("buChar") != null || it.c("buAutoNum") != null }
        val hasText = sb.isNotEmpty()
        if (bu != null && hasText) {
            val ch = bu.c("buChar")
            val an = bu.c("buAutoNum")
            val font = cp.firstNotNullOfOrNull { it.c("buFont")?.a("typeface") }
            if (ch != null) { bullet = bulletGlyph(ch.a("char") ?: "•", font); autoN = 0; lastAutoLvl = -1 }
            else if (an != null) {
                autoN = if (lastAutoLvl == lvl) autoN + 1 else 1
                lastAutoLvl = lvl
                val n = (an.a("startAt")?.toIntOrNull() ?: 1) + autoN - 1
                bullet = when (an.a("type")) {
                    "alphaLcPeriod" -> "${'a' + (n - 1) % 26}."
                    "alphaUcPeriod" -> "${'A' + (n - 1) % 26}."
                    "arabicParenR" -> "$n)"
                    else -> "$n."
                }
            }
        } else if (hasText) { autoN = 0; lastAutoLvl = -1 }
        if (bullet != null && marL <= 0f && indent >= 0f) { marL = basePx * 1.2f; indent = -marL }

        val avail = max(10, (widthPx - marL).roundToInt())
        val align = when (algn) {
            "ctr" -> Layout.Alignment.ALIGN_CENTER
            "r" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        // line spacing
        var mult = 1f
        cp.firstNotNullOfOrNull { it.c("lnSpc") }?.let { ls ->
            ls.c("spcPct")?.d("val")?.let { mult = (it / 100000.0).toFloat() }
            ls.c("spcPts")?.d("val")?.let { mult = ((it / 100.0 * 12700.0 * k) / (basePx * 1.2)).toFloat() }
        }
        mult = max(0.6f, mult - lnRed.toFloat())
        val b = StaticLayout.Builder.obtain(sb, 0, sb.length, tp, avail)
            .setAlignment(align).setLineSpacing(0f, mult).setIncludePad(false)
        if (algn == "just" && Build.VERSION.SDK_INT >= 26) b.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        val layout = b.build()

        fun spc(name: String): Float {
            val n = cp.firstNotNullOfOrNull { it.c(name) } ?: return 0f
            n.c("spcPts")?.d("val")?.let { return (it / 100.0 * 12700.0 * k).toFloat() }
            n.c("spcPct")?.d("val")?.let { return (it / 100000.0 * basePx * 1.2).toFloat() }
            return 0f
        }
        val before = if (first) 0f else spc("spcBef")
        val bp = if (bullet != null) TextPaint(tp) else null
        out.add(TextBlock(layout, marL, before, spc("spcAft"), bullet, marL + indent, bp))
        first = false
    }
    return out
}

private fun paintBlocks(c: Canvas, blocks: List<TextBlock>, x0: Float, y0: Float) {
    var y = y0
    for (b in blocks) {
        y += b.before
        c.save()
        c.translate(x0 + b.x, y)
        b.layout.draw(c)
        c.restore()
        if (b.bullet != null && b.bpaint != null) {
            c.drawText(b.bullet, x0 + b.bulletX, y + b.layout.getLineBaseline(0), b.bpaint)
        }
        y += b.layout.height + b.after
    }
}

private fun drawTextBody(cx: Cx, tb: XN, body: List<XN?>, lst: List<XN?>, r: RectF) {
    val hasText = tb.cs("p").any { p -> p.kids.any { it.name == "r" || it.name == "fld" || it.name == "br" } }
    if (!hasText) return
    fun ba(n: String): String? = body.firstNotNullOfOrNull { it?.a(n) }
    val k = cx.k
    val li = ((ba("lIns")?.toDoubleOrNull() ?: 91440.0) * k).toFloat()
    val ti = ((ba("tIns")?.toDoubleOrNull() ?: 45720.0) * k).toFloat()
    val ri = ((ba("rIns")?.toDoubleOrNull() ?: 91440.0) * k).toFloat()
    val bi = ((ba("bIns")?.toDoubleOrNull() ?: 45720.0) * k).toFloat()
    val c = cx.canvas
    val vert = ba("vert")
    var rr = r
    var deg = 0f
    if (vert == "vert270" || vert == "vert" || vert == "eaVert") {
        deg = if (vert == "vert270") -90f else 90f
        rr = RectF(r.centerX() - r.height() / 2, r.centerY() - r.width() / 2, r.centerX() + r.height() / 2, r.centerY() + r.width() / 2)
    }
    val width = rr.width() - li - ri
    val availH = rr.height() - ti - bi
    if (width < 4f) return
    val na = body.firstNotNullOfOrNull { it?.c("normAutofit") }
    var fs = (na?.d("fontScale") ?: 100000.0) / 100000.0
    val lr = (na?.d("lnSpcReduction") ?: 0.0) / 100000.0
    var blocks = buildParas(cx, tb, lst, width, fs, lr)
    fun total(b: List<TextBlock>) = b.sumOf { (it.before + it.layout.height + it.after).toDouble() }.toFloat()
    var th = total(blocks)
    if (na != null) {
        var n = 0
        while (th > availH && fs > 0.35 && n < 10) {
            fs *= 0.92; n++
            blocks = buildParas(cx, tb, lst, width, fs, lr)
            th = total(blocks)
        }
    }
    var y = rr.top + ti
    when (ba("anchor")) {
        "ctr" -> y = rr.top + ti + (availH - th) / 2f
        "b" -> y = rr.bottom - bi - th
    }
    c.save()
    if (deg != 0f) c.rotate(deg, r.centerX(), r.centerY())
    paintBlocks(c, blocks, rr.left + li, y)
    c.restore()
}

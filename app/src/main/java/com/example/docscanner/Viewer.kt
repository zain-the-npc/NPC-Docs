package com.example.docscanner

import com.example.docscanner.ui.theme.Pal
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.exifinterface.media.ExifInterface
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

// ============================================================ kinds + loading
enum class DocKind { PDF, PPTX, DOCX, TEXT, IMAGE, SHEET, CSV, LEGACY, UNKNOWN }

fun displayName(ctx: Context, uri: Uri): String {
    try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
    } catch (e: Exception) {}
    return uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
}

fun detectKind(ctx: Context, uri: Uri, name: String): DocKind {
    val mime = try { ctx.contentResolver.getType(uri) ?: "" } catch (e: Exception) { "" }
    val n = name.lowercase()
    val textExt = listOf(".txt", ".md", ".log", ".json", ".xml", ".ini", ".yaml", ".yml", ".srt")
    val imgExt = listOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".heif", ".bmp", ".gif")
    return when {
        n.endsWith(".pdf") || mime == "application/pdf" -> DocKind.PDF
        n.endsWith(".xlsx") || mime.contains("spreadsheetml") -> DocKind.SHEET
        n.endsWith(".csv") || n.endsWith(".tsv") || mime == "text/csv" || mime == "text/comma-separated-values" -> DocKind.CSV
        mime.startsWith("image/") || imgExt.any { n.endsWith(it) } -> DocKind.IMAGE
        n.endsWith(".pptx") || mime.contains("presentationml") -> DocKind.PPTX
        n.endsWith(".docx") || mime.contains("wordprocessingml") -> DocKind.DOCX
        n.endsWith(".doc") || n.endsWith(".ppt") || n.endsWith(".xls") || mime == "application/msword" ||
            mime == "application/vnd.ms-powerpoint" || mime == "application/vnd.ms-excel" -> DocKind.LEGACY
        textExt.any { n.endsWith(it) } || mime.startsWith("text/") -> DocKind.TEXT
        else -> DocKind.UNKNOWN
    }
}

fun copyToCache(ctx: Context, uri: Uri): File {
    val dir = File(ctx.cacheDir, "view").apply { mkdirs() }
    val f = File.createTempFile("doc", ".bin", dir)
    ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
    return f
}

fun clearViewCache(ctx: Context) {
    File(ctx.cacheDir, "view").listFiles()?.forEach { it.delete() }
}

// ============================================================ download
private fun mimeFor(n: String) = when {
    n.endsWith(".pdf", true) -> "application/pdf"
    n.endsWith(".pptx", true) -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    n.endsWith(".docx", true) -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    n.endsWith(".txt", true) -> "text/plain"
    n.endsWith(".xlsx", true) -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    n.endsWith(".csv", true) -> "text/csv"
    n.endsWith(".jpg", true) || n.endsWith(".jpeg", true) -> "image/jpeg"
    n.endsWith(".png", true) -> "image/png"
    n.endsWith(".webp", true) -> "image/webp"
    n.endsWith(".heic", true) -> "image/heic"
    else -> "application/octet-stream"
}

private suspend fun copyOut(ctx: Context, from: Uri, to: Uri) = withContext(Dispatchers.IO) {
    ctx.contentResolver.openInputStream(from)!!.use { i -> ctx.contentResolver.openOutputStream(to)!!.use { o -> i.copyTo(o) } }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private suspend fun saveToDownloads(ctx: Context, uri: Uri, name: String): Boolean {
    var dst: Uri? = null
    return try {
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeFor(name))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        dst = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return false
        copyOut(ctx, uri, dst)
        true
    } catch (e: Exception) {
        try { dst?.let { ctx.contentResolver.delete(it, null, null) } } catch (x: Exception) {}
        false
    }
}

// ============================================================ image (single page) + image -> PDF
class ImageSource(val file: File) : PageSource {
    override val count = 1
    private val bw: Int
    private val bh: Int
    private val swap: Boolean
    private val m = Matrix()

    init {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) throw IllegalStateException("bad image")
        bw = o.outWidth; bh = o.outHeight
        val ori = try { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (e: Exception) { 1 }
        swap = ori in 5..8
        when (ori) {
            2 -> m.postScale(-1f, 1f)
            3 -> m.postRotate(180f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.postRotate(90f)
            7 -> { m.postRotate(-90f); m.postScale(-1f, 1f) }
            8 -> m.postRotate(-90f)
        }
    }

    override fun aspect(i: Int) = if (swap) bw.toFloat() / bh else bh.toFloat() / bw

    override suspend fun render(i: Int, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val srcW = if (swap) bh else bw
        var s = 1
        while (srcW / (s * 2) >= widthPx) s *= 2
        val raw = try {
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })
        } catch (e: OutOfMemoryError) { null } ?: return@withContext null
        var out = raw
        if (!m.isIdentity) {
            out = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            if (out !== raw) raw.recycle()
        }
        if (out.width > widthPx) {
            val h = (out.height * widthPx.toFloat() / out.width).roundToInt().coerceAtLeast(1)
            val sc = Bitmap.createScaledBitmap(out, widthPx, h, true)
            if (sc !== out) out.recycle()
            out = sc
        }
        out
    }

    override fun close() {}
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private suspend fun imageToPdf(ctx: Context, src: ImageSource, name: String): Boolean {
    val doc = PdfDocument()
    var dst: Uri? = null
    return try {
        val a = src.aspect(0)
        val bmp = src.render(0, if (a >= 1f) 1240 else 1754) ?: return false
        val k = 842f / maxOf(bmp.width, bmp.height)
        val w = (bmp.width * k).toInt().coerceAtLeast(1)
        val h = (bmp.height * k).toInt().coerceAtLeast(1)
        val pg = doc.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
        pg.canvas.drawColor(AColor.WHITE)
        pg.canvas.drawBitmap(bmp, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(pg)
        bmp.recycle()
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name.substringBeforeLast('.') + ".pdf")
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NPC Docs")
        }
        dst = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return false
        withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(dst!!)?.use { doc.writeTo(it) } }
        true
    } catch (e: Exception) {
        try { dst?.let { ctx.contentResolver.delete(it, null, null) } } catch (x: Exception) {}
        false
    } finally {
        doc.close()
    }
}

// ============================================================ page sources (PDF, PPTX)
interface PageSource : Closeable {
    val count: Int
    /** height / width */
    fun aspect(i: Int): Float
    suspend fun render(i: Int, widthPx: Int): Bitmap?
}

class PdfSource(file: File) : PageSource {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val r = PdfRenderer(pfd)
    private val lock = Mutex()
    @Volatile private var closed = false
    override val count = r.pageCount
    private val asp = FloatArray(count)

    init {
        for (i in 0 until count) {
            val p = r.openPage(i)
            asp[i] = p.height.toFloat() / p.width.toFloat()
            p.close()
        }
    }

    override fun aspect(i: Int) = asp[i]

    override suspend fun render(i: Int, widthPx: Int): Bitmap? = lock.withLock {
        withContext(Dispatchers.IO) {
            if (closed) return@withContext null
            val pg = r.openPage(i)
            try {
                val h = (widthPx * pg.height.toFloat() / pg.width).roundToInt().coerceAtLeast(1)
                val bm = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                bm.eraseColor(AColor.WHITE)
                pg.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bm
            } finally {
                pg.close()
            }
        }
    }

    override fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                closed = true
                try { r.close() } catch (e: Exception) {}
                try { pfd.close() } catch (e: Exception) {}
            }
        }
    }
}

// ============================================================ gestures
/**
 * Watches touches on the way down (Initial pass). Single finger is left alone so lists scroll normally;
 * two fingers are consumed and reported as pinch + pan.
 */
fun Modifier.pinch(
    key: Any?,
    singlePan: () -> Boolean,
    onChange: (zoom: Float, centroid: Offset, pan: Offset, multi: Boolean) -> Unit
): Modifier = pointerInput(key) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val ev: PointerEvent = awaitPointerEvent(PointerEventPass.Initial)
            val down = ev.changes.count { it.pressed }
            if (down >= 2) {
                onChange(ev.calculateZoom(), ev.calculateCentroid(), ev.calculatePan(), true)
                ev.changes.forEach { if (it.positionChanged()) it.consume() }
            } else if (down == 1 && singlePan()) {
                onChange(1f, Offset.Zero, ev.calculatePan(), false)
            }
        } while (ev.changes.any { it.pressed })
    }
}

// ============================================================ paged viewer (PDF + PPTX)
@OptIn(FlowPreview::class)
@Composable
fun PagedViewer(src: PageSource, initial: Int = 0, onPage: (Int) -> Unit = {}, jump: Jump? = null, onNav: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val cache = remember {
        object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val wPx = constraints.maxWidth
        val listState = rememberLazyListState(initial.coerceIn(0, (src.count - 1).coerceAtLeast(0)))
        LaunchedEffect(listState) { snapshotFlow { listState.firstVisibleItemIndex }.collect { onPage(it) } }
        LaunchedEffect(jump) { jump?.let { listState.scrollToItem(it.page.coerceIn(0, src.count - 1)) } }
        var zoom by remember { mutableFloatStateOf(1f) }
        var offX by remember { mutableFloatStateOf(0f) }
        var renderZoom by remember { mutableFloatStateOf(1f) }
        LaunchedEffect(Unit) { snapshotFlow { zoom }.debounce(180).collect { renderZoom = it } }

        fun applyZoom(target: Float, cx: Float, cy: Float) {
            val z = target.coerceIn(1f, 5f)
            val f = z / zoom
            if (f == 1f) return
            val idx = listState.firstVisibleItemIndex
            val off = listState.firstVisibleItemScrollOffset
            offX = ((offX - cx) * f + cx).coerceIn(-(wPx * (z - 1f)), 0f)
            zoom = z
            listState.requestScrollToItem(idx, (off * f + cy * (f - 1f)).roundToInt().coerceAtLeast(0))
        }

        val renderW = (ceil(wPx * renderZoom / 256f).toInt().coerceAtLeast(1) * 256).coerceAtMost(2816)

        Box(
            Modifier.fillMaxSize()
                .pinch(wPx, { zoom > 1f }) { z, c, pan, multi ->
                    if (multi && z != 1f) applyZoom(zoom * z, c.x, c.y)
                    offX = (offX + pan.x).coerceIn(-(wPx * (zoom - 1f)), 0f)
                    if (multi) listState.dispatchRawDelta(-pan.y)
                }
                .pointerInput(wPx) {
                    detectTapGestures(onDoubleTap = { o ->
                        if (zoom > 1.05f) applyZoom(1f, o.x, o.y) else applyZoom(2.5f, o.x, o.y)
                    })
                }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.layout { m, c ->
                    val w = (wPx * zoom).roundToInt().coerceAtLeast(1)
                    val p = m.measure(Constraints.fixed(w, c.maxHeight))
                    layout(c.maxWidth, c.maxHeight) { p.place(offX.roundToInt(), 0) }
                },
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(src.count, key = { it }) { i -> PageItem(src, i, cache, renderW) }
            }

            val cur by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
            Text(
                "$cur / ${src.count}",
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 14.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(50))
                    .clickable { onNav() }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

// ============================================================ slide mode (one slide per screen, swipe)
@Composable
fun SlideViewer(src: PageSource, initial: Int, onPage: (Int) -> Unit, jump: Jump? = null, onNav: () -> Unit = {}) {
    val cache = remember {
        object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
    val pager = rememberPagerState(initialPage = initial.coerceIn(0, (src.count - 1).coerceAtLeast(0))) { src.count }
    var locked by remember { mutableStateOf(false) }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { onPage(it) } }
    LaunchedEffect(jump) { jump?.let { pager.scrollToPage(it.page.coerceIn(0, src.count - 1)) } }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            pager, Modifier.fillMaxSize(), userScrollEnabled = !locked,
            beyondViewportPageCount = 1, key = { it }
        ) { i -> SlidePage(src, i, cache, pager.currentPage == i) { locked = it } }
        if (src.count > 1) Text(
            "${pager.currentPage + 1} / ${src.count}",
            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 10.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(50))
                .clickable { onNav() }
                .padding(horizontal = 14.dp, vertical = 6.dp)
        )
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun SlidePage(src: PageSource, i: Int, cache: LruCache<String, Bitmap>, active: Boolean, onLock: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val bw = constraints.maxWidth.toFloat()
        val bh = constraints.maxHeight.toFloat()
        val asp = src.aspect(i)
        val fitW = minOf(bw, bh / asp)
        val fitH = fitW * asp
        var zoom by remember { mutableFloatStateOf(1f) }
        var tx by remember { mutableFloatStateOf(0f) }
        var ty by remember { mutableFloatStateOf(0f) }
        var renderZoom by remember { mutableFloatStateOf(1f) }
        LaunchedEffect(Unit) { snapshotFlow { zoom }.debounce(180).collect { renderZoom = it } }
        LaunchedEffect(active, bw, bh) { zoom = 1f; tx = 0f; ty = 0f }
        LaunchedEffect(zoom, active) { if (active) onLock(zoom > 1.01f) }

        fun clampT() {
            val mx = maxOf(0f, (fitW * zoom - bw) / 2f)
            val my = maxOf(0f, (fitH * zoom - bh) / 2f)
            tx = tx.coerceIn(-mx, mx); ty = ty.coerceIn(-my, my)
        }
        fun zoomTo(target: Float, cx: Float, cy: Float) {
            val z = target.coerceIn(1f, 5f)
            val f = z / zoom
            val sx = cx - bw / 2f
            val sy = cy - bh / 2f
            tx = sx - (sx - tx) * f; ty = sy - (sy - ty) * f
            zoom = z; clampT()
        }

        val rw = (ceil(fitW * renderZoom / 256f).toInt().coerceAtLeast(1) * 256).coerceAtMost(3072)
        var bmp by remember(i) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(i, rw) {
            val key = "$i@$rw"
            val hit = cache.get(key)
            if (hit != null) { bmp = hit; return@LaunchedEffect }
            val b = try { src.render(i, rw) } catch (e: Exception) { null } ?: return@LaunchedEffect
            cache.put(key, b)
            bmp = b
        }

        val d = LocalDensity.current
        Box(
            Modifier.fillMaxSize()
                .pinch(bw to bh, { zoom > 1f }) { z, c, pan, multi ->
                    if (multi && z != 1f) zoomTo(zoom * z, c.x, c.y)
                    tx += pan.x; ty += pan.y; clampT()
                }
                .pointerInput(bw to bh) {
                    detectTapGestures(onDoubleTap = { o -> if (zoom > 1.05f) zoomTo(1f, o.x, o.y) else zoomTo(2.5f, o.x, o.y) })
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(with(d) { fitW.toDp() }, with(d) { fitH.toDp() })
                    .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = tx; translationY = ty }
                    .background(Color.White)
            ) {
                val b = bmp
                if (b != null) {
                    val img = remember(b) { b.asImageBitmap() }
                    Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                }
            }
        }
    }
}

@Composable
private fun PageItem(src: PageSource, i: Int, cache: LruCache<String, Bitmap>, renderW: Int) {
    var bmp by remember(i) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(i, renderW) {
        val key = "$i@$renderW"
        val hit = cache.get(key)
        if (hit != null) { bmp = hit; return@LaunchedEffect }
        val b = try { src.render(i, renderW) } catch (e: Exception) { null } ?: return@LaunchedEffect
        cache.put(key, b)
        bmp = b
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f / src.aspect(i)).background(Color.White)) {
        val b = bmp
        if (b != null) {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
    }
}

// ============================================================ go to page + thumbnail strip
class Jump(val page: Int)

@Composable
private fun PageNavigator(src: PageSource, current: Int, onJump: (Int) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf("${current + 1}") }
    val strip = rememberLazyListState(maxOf(current - 1, 0).coerceIn(0, src.count - 1))
    val cache = remember {
        object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
            override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
        }
    }
    val none = remember { MutableInteractionSource() }
    fun go() { text.toIntOrNull()?.coerceIn(1, src.count)?.let { onJump(it - 1) } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).clickable(interactionSource = none, indication = null) { onClose() }) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding()
                .background(Pal.surf, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .clickable(interactionSource = none, indication = null) {}
                .navigationBarsPadding().padding(vertical = 14.dp)
        ) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Go to page", color = Pal.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(12.dp))
                BasicTextField(
                    value = text, onValueChange = { text = it.filter { c -> c.isDigit() }.take(5) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go() }),
                    textStyle = TextStyle(color = Pal.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(Pal.accent),
                    modifier = Modifier.width(76.dp).background(Pal.surfHi, RoundedCornerShape(10.dp)).padding(vertical = 9.dp)
                )
                Text("  / ${src.count}", color = Pal.textLo, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    "Go", color = Pal.onAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Pal.accent)
                        .clickable { go() }.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
            LazyRow(
                state = strip, modifier = Modifier.padding(top = 14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(src.count) { i -> Thumb(src, i, i == current, cache) { onJump(i) } }
            }
        }
    }
}

@Composable
private fun Thumb(src: PageSource, i: Int, selected: Boolean, cache: LruCache<Int, Bitmap>, onClick: () -> Unit) {
    val w = (120f / src.aspect(i)).coerceIn(60f, 220f)
    var bmp by remember(i) { mutableStateOf(cache.get(i)) }
    LaunchedEffect(i) {
        if (bmp == null) {
            val b = try { src.render(i, 320) } catch (e: Exception) { null }
            if (b != null) { cache.put(i, b); bmp = b }
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onClick() }) {
        Box(
            Modifier.size(w.dp, 120.dp).background(Color.White)
                .border(if (selected) 3.dp else 1.dp, if (selected) Pal.accent else Pal.outline)
        ) {
            val b = bmp
            if (b != null) {
                val img = remember(b) { b.asImageBitmap() }
                Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            }
        }
        Text("${i + 1}", color = if (selected) Pal.accent else Pal.textLo, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

// ============================================================ viewer screen
private sealed interface VState {
    object Loading : VState
    class Err(val msg: String) : VState
    class Pages(val src: PageSource) : VState
    class Sheets(val names: List<String>, val load: (Int) -> SheetData?) : VState
    class Doc(val blocks: List<DBlock>, val mono: Boolean) : VState
}

private fun loadDoc(ctx: Context, uri: Uri, name: String, kind: DocKind, held: Array<Closeable?>): VState {
    when (kind) {
        DocKind.LEGACY -> return VState.Err("Old .doc / .ppt / .xls files aren't supported.\nSave as .docx / .pptx / .xlsx and open again.")
        DocKind.UNKNOWN -> return VState.Err("Can't open this file type.")
        else -> {}
    }
    val file = copyToCache(ctx, uri)
    return try {
        when (kind) {
            DocKind.PDF -> try {
                val s = PdfSource(file); held[0] = s
                if (s.count == 0) VState.Err("This PDF has no pages.") else VState.Pages(s)
            } catch (e: SecurityException) {
                VState.Err("This PDF is password-protected.")
            }
            DocKind.PPTX -> {
                Fonts.init(ctx)
                val s = PptxSource(file); held[0] = s
                if (s.count == 0) VState.Err("No slides found.") else VState.Pages(s)
            }
            DocKind.SHEET -> { Fonts.init(ctx); val b = XlsxBook(file); held[0] = b; if (b.names.isEmpty()) VState.Err("No sheets found.") else VState.Sheets(b.names) { b.load(it) } }
            DocKind.CSV -> { val d = loadCsv(file); VState.Sheets(listOf("Sheet")) { d } }
            DocKind.IMAGE -> { val s = ImageSource(file); held[0] = s; VState.Pages(s) }
            DocKind.DOCX -> VState.Doc(loadDocx(file), false)
            else -> VState.Doc(loadText(file), true)
        }
    } catch (e: OutOfMemoryError) {
        VState.Err("File is too big to open.")
    } catch (e: Exception) {
        VState.Err("Couldn't open this file.\n(${e.javaClass.simpleName})")
    } finally {
        // PDF renderer holds the file open; the other formats are fully read/opened (zip keeps its own handle)
        // so the file is only removed on exit (see ViewerScreen).
    }
}

@Composable
fun ViewerScreen(uri: Uri, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val name = remember(uri) { displayName(ctx, uri) }
    var state by remember(uri) { mutableStateOf<VState>(VState.Loading) }
    val held = remember(uri) { arrayOfNulls<Closeable>(1) }
    var slides by remember(uri) { mutableStateOf(false) }
    var page by remember(uri) { mutableIntStateOf(0) }
    var nav by remember(uri) { mutableStateOf(false) }
    var jump by remember(uri) { mutableStateOf<Jump?>(null) }

    LaunchedEffect(uri) {
        state = withContext(Dispatchers.IO) {
            try { loadDoc(ctx, uri, name, detectKind(ctx, uri, name), held) }
            catch (e: Throwable) { VState.Err("Couldn't open this file.") }
        }
    }
    DisposableEffect(uri) {
        onDispose {
            try { held[0]?.close() } catch (e: Exception) {}
            CoroutineScope(Dispatchers.IO).launch { kotlinx.coroutines.delay(400); clearViewCache(ctx) }
        }
    }
    BackHandler(onBack = onBack)
    BackHandler(enabled = nav) { nav = false }
    val scope = rememberCoroutineScope()
    val legacySave = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { dst ->
        if (dst != null) scope.launch {
            val ok = try { copyOut(ctx, uri, dst); true } catch (e: Exception) { false }
            Toast.makeText(ctx, if (ok) "Saved" else "Couldn't save", Toast.LENGTH_SHORT).show()
        }
    }
    val share: () -> Unit = {
        try {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = mimeFor(name)
                val su = if (uri.scheme == "file")
                    androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", File(uri.path!!))
                else uri
                putExtra(Intent.EXTRA_STREAM, su)
                clipData = ClipData.newRawUri(name, su)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(i, "Share"))
        } catch (e: Exception) {
            Toast.makeText(ctx, "Couldn't share this file", Toast.LENGTH_SHORT).show()
        }
    }
    val download: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) scope.launch {
            val ok = saveToDownloads(ctx, uri, name)
            Toast.makeText(ctx, if (ok) "Saved to Downloads" else "Couldn't save", Toast.LENGTH_SHORT).show()
        } else legacySave.launch(name)
    }

    Column(Modifier.fillMaxSize().background(Pal.viewerBg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", onBack, bg = Color.Transparent)
            Spacer(Modifier.width(6.dp))
            Text(name, color = Pal.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val st = state
            if (st is VState.Pages || st is VState.Doc || st is VState.Sheets) { IconBtn("download", download, bg = Color.Transparent); IconBtn("share", share, bg = Color.Transparent) }
            if (st is VState.Pages && st.src is ImageSource && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Text(
                    "PDF",
                    color = Pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, Pal.outline, RoundedCornerShape(10.dp))
                        .clickable {
                            scope.launch {
                                val ok = imageToPdf(ctx, st.src, name)
                                Toast.makeText(ctx, if (ok) "PDF saved to Downloads/NPC Docs" else "Couldn't make PDF", Toast.LENGTH_LONG).show()
                            }
                        }.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            if (st is VState.Pages && st.src is PptxSource) {
                Text(
                    if (slides) "List" else "Slides",
                    color = Pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, Pal.outline, RoundedCornerShape(10.dp))
                        .clickable { slides = !slides }.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.outline))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val s = state) {
                is VState.Loading -> LoadingSkeleton(Modifier.align(Alignment.Center))
                is VState.Err -> Text(s.msg, color = Pal.textLo, modifier = Modifier.align(Alignment.Center).padding(32.dp))
                is VState.Pages -> {
                    val openNav = { if (s.src.count > 1) nav = true }
                    if (slides || s.src is ImageSource) SlideViewer(s.src, page, { page = it }, jump, openNav)
                    else PagedViewer(s.src, page, { page = it }, jump, openNav)
                    if (nav) PageNavigator(s.src, page, { jump = Jump(it); nav = false }) { nav = false }
                }
                is VState.Sheets -> SheetViewer(s.names, s.load)
                is VState.Doc -> DocViewer(s.blocks, s.mono)
            }
        }
    }
}


/** Grey page that gently pulses while a document loads. */
@Composable
private fun LoadingSkeleton(modifier: Modifier = Modifier) {
    val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "sk")
    val a by inf.animateFloat(
        0.35f, 0.9f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            androidx.compose.animation.core.RepeatMode.Reverse
        ), label = "a"
    )
    Column(
        modifier.fillMaxWidth(0.7f).graphicsLayer { alpha = a }
            .background(Pal.surfHi, RoundedCornerShape(6.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        for (w in listOf(0.5f, 1f, 1f, 0.9f, 1f, 0.6f, 1f, 0.8f))
            Box(Modifier.fillMaxWidth(w).height(8.dp).background(Pal.outline, RoundedCornerShape(4.dp)))
        Spacer(Modifier.height(90.dp))
    }
}

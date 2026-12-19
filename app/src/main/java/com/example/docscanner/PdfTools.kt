package com.example.docscanner

import com.example.docscanner.ui.theme.Pal
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private val Accent: Color get() = Pal.accent
private val Bg: Color get() = Pal.bg
private val Surf: Color get() = Pal.surf
private val SurfHi: Color get() = Pal.surfHi
private val TextHi: Color get() = Pal.text
private val TextLo: Color get() = Pal.textLo

private class TPage(val id: Long, val src: Int, val idx: Int, val rot: Int)
private var nextPageId = 1L

private class Quality(val label: String, val edge: Int, val mask: Int)

private val QUALITIES = listOf(
    Quality("High · best quality", 1754, 0xF8),
    Quality("Medium · smaller file", 1240, 0xF8),
    Quality("Small · smallest file", 900, 0xF0)
)

private fun toolSize(b: Long): String =
    if (b >= 1_048_576L) String.format(Locale.US, "%.1f MB", b / 1048576.0) else "${b / 1024} KB"

/** "1-3,5,8-10" -> [1,2,3,5,8,9,10]. Null if invalid. */
private fun parseRange(text: String, max: Int): List<Int>? {
    val out = ArrayList<Int>()
    for (part in text.split(',', ';')) {
        val t = part.replace(" ", "")
        if (t.isEmpty()) continue
        val m = t.split('-')
        val a = m[0].toIntOrNull() ?: return null
        val b = when (m.size) {
            1 -> a
            2 -> m[1].toIntOrNull() ?: return null
            else -> return null
        }
        if (a < 1 || b > max || a > b) return null
        for (i in a..b) out.add(i)
    }
    return if (out.isEmpty()) null else out
}

/** Renders every page again and builds a new PDF. Returns file size, or -1 on failure. */
private suspend fun exportTools(
    ctx: Context, srcs: List<PdfSource>, pages: List<TPage>,
    name: String, q: Quality, onProgress: (Int) -> Unit
): Long {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        Toast.makeText(ctx, "Saving needs Android 10+", Toast.LENGTH_LONG).show()
        return -1
    }
    val doc = PdfDocument()
    try {
        for ((n, p) in pages.withIndex()) {
            onProgress(n + 1)
            val bm = withContext(Dispatchers.Default) {
                val s = srcs[p.src]
                val asp = s.aspect(p.idx)
                val w = (if (asp >= 1f) q.edge / asp else q.edge.toFloat()).roundToInt().coerceAtLeast(1)
                var b = s.render(p.idx, w) ?: return@withContext null
                if (p.rot != 0) {
                    val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(p.rot.toFloat()) }, true)
                    b.recycle()
                    b = r
                }
                val sm = PdfMaker.shrinkForPdf(b, q.edge, q.mask)
                b.recycle()
                sm
            } ?: continue
            val k = 842f / max(bm.width, bm.height).toFloat()
            val wPt = (bm.width * k).toInt().coerceAtLeast(1)
            val hPt = (bm.height * k).toInt().coerceAtLeast(1)
            val page = doc.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, n + 1).create())
            page.canvas.drawBitmap(bm, null, RectF(0f, 0f, wPt.toFloat(), hPt.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            doc.finishPage(page)
            bm.recycle()
        }
        return PdfMaker.write(ctx, doc, name)
    } catch (e: Exception) {
        Toast.makeText(ctx, "PDF failed: ${e.message}", Toast.LENGTH_LONG).show()
        return -1
    } finally {
        doc.close()
    }
}

@Composable
private fun ToolCard(icon: String, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().pressable(onClick).clip(RoundedCornerShape(16.dp))
            .border(1.dp, Pal.outline, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).border(1.dp, Pal.outline, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) { Ico(icon, TextHi, Modifier.size(22.dp)) }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = TextHi, fontWeight = FontWeight.SemiBold)
            Text(sub, color = TextLo, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Thumb(
    p: TPage, n: Int, selected: Boolean, src: PdfSource,
    cache: LruCache<String, Bitmap>, onClick: () -> Unit
) {
    val key = "${p.src}:${p.idx}"
    val bmp by produceState<Bitmap?>(cache.get(key), key) {
        if (value == null) {
            val b = src.render(p.idx, 300)
            if (b != null) { cache.put(key, b); value = b }
        }
    }
    Box(
        Modifier.padding(4.dp).aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Surf)
            .then(if (selected) Modifier.border(2.dp, Accent, RoundedCornerShape(12.dp)) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        bmp?.let {
            Image(
                it.asImageBitmap(), null,
                Modifier.fillMaxSize().padding(6.dp).graphicsLayer { rotationZ = p.rot.toFloat() },
                contentScale = ContentScale.Fit
            )
        }
        Text(
            "$n", color = if (selected) Pal.onAccent else TextHi, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                .clip(RoundedCornerShape(50)).background(if (selected) Accent else SurfHi)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PdfToolsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val srcs = remember { mutableStateListOf<PdfSource>() }
    val files = remember { mutableListOf<File>() }
    val pages = remember { mutableStateListOf<TPage>() }
    val thumbs = remember { LruCache<String, Bitmap>(80) }
    var editing by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("") }
    var pendingMode by remember { mutableStateOf("") }
    var sel by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf("") }
    var showSave by remember { mutableStateOf(false) }
    var showRange by remember { mutableStateOf(false) }
    var rangeText by remember { mutableStateOf("") }
    var saveName by remember { mutableStateOf("") }
    var qIdx by remember { mutableStateOf(0) }

    fun reset() {
        srcs.forEach { try { it.close() } catch (e: Exception) {} }
        srcs.clear()
        files.forEach { it.delete() }
        files.clear()
        pages.clear()
        thumbs.evictAll()
        editing = false
        mode = ""
        sel = 0
    }

    DisposableEffect(Unit) {
        onDispose {
            srcs.forEach { try { it.close() } catch (e: Exception) {} }
            files.forEach { it.delete() }
        }
    }

    fun openSave() {
        val prefix = when (mode) { "merge" -> "Merged"; "split" -> "Split"; "compress" -> "Compressed"; else -> "Edited" }
        saveName = prefix + "_" + SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        showSave = true
    }

    fun load(uris: List<Uri>, newMode: String) {
        if (uris.isEmpty()) return
        scope.launch {
            busy = "Opening…"
            val made = withContext(Dispatchers.IO) {
                val res = ArrayList<Pair<File, PdfSource>>()
                var bad = 0
                for (u in uris) {
                    val f = File(ctx.cacheDir, "tools_${System.nanoTime()}.pdf")
                    try {
                        ctx.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                        res.add(f to PdfSource(f))
                    } catch (e: Exception) {
                        f.delete()
                        bad++
                    }
                }
                Pair(res, bad)
            }
            for ((f, s) in made.first) {
                files.add(f)
                srcs.add(s)
                val si = srcs.size - 1
                for (i in 0 until s.count) pages.add(TPage(nextPageId++, si, i, 0))
            }
            if (made.second > 0) {
                Toast.makeText(ctx, "Could not open ${made.second} file(s) (protected or damaged)", Toast.LENGTH_LONG).show()
            }
            busy = ""
            if (pages.isNotEmpty() && made.first.isNotEmpty()) {
                if (newMode.isNotEmpty()) mode = newMode
                if (!editing) {
                    editing = true
                    sel = 0
                    if (newMode == "compress") { qIdx = 2; openSave() }
                    else if (newMode == "split") { rangeText = ""; showRange = true }
                }
            }
        }
    }

    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { load(it, pendingMode) }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) load(listOf(u), pendingMode)
    }
    val pickAdd = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { load(it, "") }
    val pdfMime = arrayOf("application/pdf")

    BackHandler(enabled = editing && busy.isEmpty()) { reset() }

    Box(Modifier.fillMaxSize().background(Bg)) {
        if (!editing) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn("back", onBack)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("PDF tools", color = TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Saved to Downloads/NPC Docs", color = TextLo, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToolCard("copy", "Merge PDFs", "Combine several PDFs into one") {
                        pendingMode = "merge"; pickMany.launch(pdfMime)
                    }
                    ToolCard("doc", "Reorder & edit pages", "Move, rotate or delete pages") {
                        pendingMode = "organize"; pickOne.launch(pdfMime)
                    }
                    ToolCard("crop", "Split PDF", "Keep only the pages you pick, e.g. 1-3,5") {
                        pendingMode = "split"; pickOne.launch(pdfMime)
                    }
                    ToolCard("download", "Compress PDF", "Make the file smaller") {
                        pendingMode = "compress"; pickOne.launch(pdfMime)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconBtn("back", { reset() })
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("${pages.size} page${if (pages.size == 1) "" else "s"}", color = TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Tap a page, then move, rotate or delete it", color = TextLo, fontSize = 12.sp)
                    }
                    IconBtn("plus", { pickAdd.launch(pdfMime) })
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp)
                ) {
                    items(pages, key = { it.id }) { p ->
                        val pos = pages.indexOf(p)
                        Thumb(p, pos + 1, pos == sel, srcs[p.src], thumbs) { sel = pos }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ActionTile("back", "Left", {
                        if (sel in 1 until pages.size) {
                            val t = pages[sel]; pages[sel] = pages[sel - 1]; pages[sel - 1] = t
                            sel -= 1
                        }
                    }, pad = 8.dp)
                    ActionTile("next", "Right", {
                        if (sel in 0 until pages.size - 1) {
                            val t = pages[sel]; pages[sel] = pages[sel + 1]; pages[sel + 1] = t
                            sel += 1
                        }
                    }, pad = 8.dp)
                    ActionTile("rotate", "Rotate", {
                        if (sel in pages.indices) {
                            val o = pages[sel]
                            pages[sel] = TPage(o.id, o.src, o.idx, (o.rot + 90) % 360)
                        }
                    }, pad = 8.dp)
                    ActionTile("trash", "Delete", {
                        if (sel in pages.indices) {
                            pages.removeAt(sel)
                            if (pages.isEmpty()) reset() else sel = sel.coerceIn(0, pages.size - 1)
                        }
                    }, tint = Pal.danger, pad = 8.dp)
                    ActionTile("crop", "Keep range", { rangeText = ""; showRange = true }, pad = 8.dp)
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    NpcButton("Save PDF", { openSave() }, Modifier.fillMaxWidth(), icon = "doc")
                }
            }
        }

        if (busy.isNotEmpty()) {
            Box(
                Modifier.fillMaxSize().background(Bg.copy(alpha = 0.88f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(10.dp))
                    Text(busy, color = TextHi)
                }
            }
        }

        if (showRange) {
            AlertDialog(
                onDismissRequest = { showRange = false },
                shape = RoundedCornerShape(16.dp), containerColor = Surf, titleContentColor = TextHi, textContentColor = TextLo,
                title = { Text("Keep pages") },
                text = {
                    Column {
                        Text("Type the pages to keep (1 to ${pages.size}). Example: 1-3,5,8-10. They stay in the order you type.")
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = rangeText, onValueChange = { rangeText = it }, singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = TextHi, unfocusedTextColor = TextHi,
                                focusedBorderColor = Accent, unfocusedBorderColor = SurfHi, cursorColor = Accent
                            )
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val r = parseRange(rangeText, pages.size)
                        if (r == null) {
                            Toast.makeText(ctx, "Invalid pages. Use e.g. 1-3,5", Toast.LENGTH_SHORT).show()
                        } else {
                            val keep = r.map { pages[it - 1] }.map { TPage(nextPageId++, it.src, it.idx, it.rot) }
                            pages.clear()
                            pages.addAll(keep)
                            sel = 0
                            showRange = false
                        }
                    }) { Text("Keep", color = Accent) }
                },
                dismissButton = { TextButton(onClick = { showRange = false }) { Text("Cancel", color = TextLo) } }
            )
        }

        if (showSave) {
            AlertDialog(
                onDismissRequest = { showSave = false },
                shape = RoundedCornerShape(16.dp), containerColor = Surf, titleContentColor = TextHi, textContentColor = TextLo,
                title = { Text("Save PDF") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = saveName, onValueChange = { saveName = it }, singleLine = true,
                            label = { Text("File name") },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = TextHi, unfocusedTextColor = TextHi,
                                focusedBorderColor = Accent, unfocusedBorderColor = SurfHi, cursorColor = Accent,
                                focusedLabelColor = Accent, unfocusedLabelColor = TextLo
                            )
                        )
                        Spacer(Modifier.height(12.dp))
                        QUALITIES.forEachIndexed { i, q ->
                            Row(
                                Modifier.fillMaxWidth().clickable { qIdx = i },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = qIdx == i, onClick = { qIdx = i },
                                    colors = RadioButtonDefaults.colors(selectedColor = Accent, unselectedColor = TextLo)
                                )
                                Text(q.label, color = TextHi, fontSize = 14.sp)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showSave = false
                        val q = QUALITIES[qIdx]
                        val list = pages.toList()
                        val srcList = srcs.toList()
                        val name = saveName
                        val before = list.map { it.src }.toSet().sumOf { files[it].length() }
                        scope.launch {
                            busy = "Saving…"
                            val size = exportTools(ctx, srcList, list, name, q) { busy = "Page $it / ${list.size}…" }
                            busy = ""
                            if (size >= 0) {
                                Toast.makeText(
                                    ctx, "Saved · ${toolSize(size)} (original ${toolSize(before)}) · Downloads/NPC Docs",
                                    Toast.LENGTH_LONG
                                ).show()
                                reset()
                            }
                        }
                    }) { Text("Save", color = Accent) }
                },
                dismissButton = { TextButton(onClick = { showSave = false }) { Text("Cancel", color = TextLo) } }
            )
        }
    }
}

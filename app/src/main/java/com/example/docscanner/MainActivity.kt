package com.example.docscanner
import androidx.compose.ui.geometry.Size
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleOwner
import com.example.docscanner.ui.theme.NpcTheme
import com.example.docscanner.ui.theme.Pal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Uri?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming = viewUri(intent)
    }

    private fun viewUri(i: Intent?): Uri? = if (i?.action == Intent.ACTION_VIEW) i.data else null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        if (savedInstanceState == null) incoming = viewUri(intent)
        setContent {
            NpcTheme {
                SplashGate { ScannerApp(incoming) { incoming = null } }
            }
        }
    }
}

/**
 * One scanned page.
 * file    = original photo (kept so the user can re-crop / re-filter it)
 * corners = 4 page corners as 0..1 fractions (tl, tr, br, bl)
 * jpeg    = clean flattened page (goes into the PDF)
 * thumb   = tiny preview for the stack
 */
class Page(val file: File, val corners: List<PointF>, val jpeg: ByteArray, val thumb: Bitmap, val rot: Int = 0)

// ============================================================ palette + small parts
private val Accent: Color get() = Pal.accent
private val Bg: Color get() = Pal.bg
private val Surf: Color get() = Pal.surf
private val SurfHi: Color get() = Pal.surfHi
private val TextHi: Color get() = Pal.text
private val TextLo: Color get() = Pal.textLo
private val Danger: Color get() = Pal.danger
private val CamHi = Color(0xFFFFFFFF) // bright accent used only over the camera / photos

/** Press = little spring squish. */
fun Modifier.pressable(onClick: () -> Unit): Modifier = pressable(0.94f, onClick)

fun Modifier.pressable(to: Float, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(
        if (pressed) to else 1f,
        spring(dampingRatio = 0.75f, stiffness = 700f),
        label = "press"
    )
    this
        .graphicsLayer { scaleX = sc; scaleY = sc }
        .clickable(interactionSource = src, indication = null, onClick = onClick)
}

/** Icons drawn by hand, so no icon library is needed. */
@Composable
fun Ico(kind: String, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension / 24f
        val st = Stroke(width = 1.6f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        fun line(a: Offset, b: Offset) = drawLine(tint, a, b, strokeWidth = 1.6f * s, cap = StrokeCap.Round)
        fun poly(vararg pts: Pair<Float, Float>, close: Boolean = false, fill: Boolean = false) {
            val path = Path()
            pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * s, y * s) else path.lineTo(x * s, y * s) }
            if (close) path.close()
            drawPath(path, tint, style = if (fill) Fill else st)
        }
        when (kind) {
            "rotate" -> {
                drawArc(tint, 60f, 270f, false, topLeft = p(5f, 5f), size = Size(14f * s, 14f * s), style = st)
                poly(19.6f to 11.1f, 20.7f to 7.0f, 15.5f to 10.0f, close = true, fill = true)
            }
            "back" -> poly(15f to 5f, 8f to 12f, 15f to 19f)
            "next" -> poly(9f to 5f, 16f to 12f, 9f to 19f)
            "close" -> { line(p(6f, 6f), p(18f, 18f)); line(p(18f, 6f), p(6f, 18f)) }
            "download" -> { line(p(12f, 4f), p(12f, 15f)); line(p(7f, 10f), p(12f, 15f)); line(p(17f, 10f), p(12f, 15f)); line(p(5f, 20f), p(19f, 20f)) }
            "plus" -> { line(p(12f, 5f), p(12f, 19f)); line(p(5f, 12f), p(19f, 12f)) }
            "bolt" -> poly(13f to 2f, 5f to 13.5f, 11f to 13.5f, 10f to 22f, 19f to 10f, 13f to 10f, close = true, fill = true)
            "check" -> poly(5f to 12.5f, 10f to 17.5f, 19f to 7f)
            "trash" -> {
                line(p(4f, 6f), p(20f, 6f))
                poly(9f to 6f, 9f to 4f, 15f to 4f, 15f to 6f)
                poly(6f to 6f, 7f to 20f, 17f to 20f, 18f to 6f)
            }
            "crop" -> { poly(7f to 2f, 7f to 17f, 22f to 17f); poly(2f to 7f, 17f to 7f, 17f to 22f) }
            "share" -> {
                drawCircle(tint, 2.6f * s, p(18f, 5f), style = st)
                drawCircle(tint, 2.6f * s, p(6f, 12f), style = st)
                drawCircle(tint, 2.6f * s, p(18f, 19f), style = st)
                line(p(8.2f, 10.8f), p(15.8f, 6.2f)); line(p(8.2f, 13.2f), p(15.8f, 17.8f))
            }
            "doc" -> {
                poly(6f to 2f, 14f to 2f, 19f to 7f, 19f to 22f, 6f to 22f, close = true)
                poly(14f to 2f, 14f to 7f, 19f to 7f)
                line(p(9f, 12f), p(16f, 12f)); line(p(9f, 16f), p(16f, 16f))
            }
            "more" -> {
                drawCircle(tint, 1.9f * s, p(12f, 5f)); drawCircle(tint, 1.9f * s, p(12f, 12f))
                drawCircle(tint, 1.9f * s, p(12f, 19f))
            }
            "book" -> {
                poly(3f to 5f, 12f to 7f, 21f to 5f, 21f to 19f, 12f to 21f, 3f to 19f, close = true)
                line(p(12f, 7f), p(12f, 21f))
            }
            "image" -> {
                poly(3f to 4f, 21f to 4f, 21f to 20f, 3f to 20f, close = true)
                poly(3f to 16f, 9f to 10f, 14f to 15f, 17f to 12f, 21f to 16f)
                drawCircle(tint, 1.8f * s, p(16f, 8f))
            }
            "info" -> {
                drawCircle(tint, 9.5f * s, p(12f, 12f), style = st)
                drawCircle(tint, 1.2f * s, p(12f, 7.9f))
                line(p(12f, 11f), p(12f, 16.5f))
            }
            "copy" -> {
                poly(8f to 8f, 20f to 8f, 20f to 21f, 8f to 21f, close = true)
                poly(16f to 8f, 16f to 3f, 4f to 3f, 4f to 16f, 8f to 16f)
            }
        }
    }
}

@Composable
fun IconBtn(
    kind: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = TextHi,
    bg: Color = SurfHi,
    enabled: Boolean = true
) {
    Box(
        modifier
            .size(44.dp)
            .then(if (enabled) Modifier.pressable(onClick) else Modifier)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center
    ) { Ico(kind, if (enabled) tint else TextLo, Modifier.size(22.dp)) }
}

@Composable
fun NpcButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    enabled: Boolean = true,
    icon: String? = null
) {
    val bg = if (!enabled) SurfHi else if (filled) Accent else Color.Transparent
    val fg = if (!enabled) TextLo else if (filled) Pal.onAccent else TextHi
    Row(
        (if (enabled) modifier.pressable(onClick) else modifier)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .then(if (!filled && enabled) Modifier.border(1.dp, Pal.outline, RoundedCornerShape(14.dp)) else Modifier)
            .padding(horizontal = 20.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Ico(icon, fg, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun ActionTile(icon: String, label: String, onClick: () -> Unit, enabled: Boolean = true, tint: Color = TextHi, pad: androidx.compose.ui.unit.Dp = 14.dp) {
    Column(
        Modifier
            .then(if (enabled) Modifier.pressable(onClick) else Modifier)
            .padding(horizontal = pad, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Surf),
            contentAlignment = Alignment.Center
        ) { Ico(icon, if (enabled) tint else TextLo, Modifier.size(24.dp)) }
        Spacer(Modifier.height(4.dp))
        Text(label, color = TextLo, fontSize = 12.sp)
    }
}

/** Fade + slide up when it first shows, delayed by position so lists cascade in. */
@Composable
fun Appear(index: Int, content: @Composable () -> Unit) {
    val st = remember { MutableTransitionState(false).apply { targetState = true } }
    val d = index.coerceAtMost(8) * 70
    AnimatedVisibility(
        visibleState = st,
        enter = fadeIn(tween(380, delayMillis = d)) +
                slideInVertically(tween(420, delayMillis = d)) { it / 4 }
    ) { content() }
}

// ============================================================ saved-PDF helpers
class SavedPdf(val uri: Uri, val name: String, val size: Long, val date: Long)

fun loadSaved(context: Context): List<SavedPdf> {
    val out = ArrayList<SavedPdf>()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return out
    try {
        val proj = arrayOf(
            MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_ADDED
        )
        val sel = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.MIME_TYPE} = ?"
        val args = arrayOf("Download/NPC Docs%", "application/pdf")
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args,
            "${MediaStore.Downloads.DATE_ADDED} DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                out.add(
                    SavedPdf(
                        Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString()),
                        c.getString(1) ?: "", c.getLong(2), c.getLong(3)
                    )
                )
            }
        }
    } catch (e: Exception) {
        // return what we have
    }
    return out
}

fun openPdf(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: Exception) {
        Toast.makeText(context, "No PDF app found", Toast.LENGTH_SHORT).show()
    }
}

fun sharePdf(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share PDF"))
}

fun fmtSize(b: Long): String =
    if (b >= 1_048_576) String.format("%.1f MB", b / 1048576.0) else "${b / 1024} KB"

fun fmtDate(sec: Long): String =
    java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
        .format(java.util.Date(sec * 1000))

// ============================================================ document viewer helpers
val DOC_MIMES = arrayOf(
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "text/*",
    "image/*"
)

fun loadRecents(ctx: Context): List<Pair<Uri, String>> {
    val raw = ctx.getSharedPreferences("recents", Context.MODE_PRIVATE).getString("list", "") ?: ""
    return raw.split('\n').mapNotNull { l ->
        val i = l.indexOf('\t')
        if (i <= 0) null else Uri.parse(l.substring(0, i)) to l.substring(i + 1)
    }.filter { it.first.scheme != "file" || File(it.first.path ?: "").exists() }
}

/** Copies a just-opened document into app storage (with its real name) so it can be reopened later,
 *  even when the source (WhatsApp, Gmail...) only gave temporary access. */
fun importToRecents(ctx: Context, uri: Uri): Uri? {
    if (uri.scheme == "file" && uri.path?.startsWith(ctx.filesDir.path) == true) return uri
    var name = displayName(ctx, uri).replace(Regex("[\\\\/:*?\"<>|\\n\\t]"), "_")
    if (!name.contains('.')) {
        val ext = when (try { ctx.contentResolver.getType(uri) } catch (e: Exception) { null }) {
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "text/csv" -> "csv"; "text/plain" -> "txt"
            "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"; "image/heic" -> "heic"
            else -> null
        }
        if (ext != null) name += ".$ext"
    }
    val dir = File(File(ctx.filesDir, "recent"), System.currentTimeMillis().toString()).apply { mkdirs() }
    val f = File(dir, name)
    ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
    return Uri.fromFile(f)
}

fun pruneRecentFiles(ctx: Context) {
    val keep = loadRecents(ctx).mapNotNull { it.first.path }.toSet()
    File(ctx.filesDir, "recent").listFiles()?.forEach { d ->
        if (d.listFiles()?.any { it.path in keep } != true) d.deleteRecursively()
    }
}

fun addRecent(ctx: Context, uri: Uri) {
    val name = displayName(ctx, uri).replace('\n', ' ').replace('\t', ' ')
    val list = loadRecents(ctx).filter {
        it.first != uri && !(it.second == name && it.first.scheme == "file" && uri.scheme == "file" &&
            File(it.first.path ?: "").length() == File(uri.path ?: "").length())
    }.toMutableList()
    list.add(0, uri to name)
    val raw = list.take(8).joinToString("\n") { "${it.first}\t${it.second}" }
    ctx.getSharedPreferences("recents", Context.MODE_PRIVATE).edit().putString("list", raw).apply()
    pruneRecentFiles(ctx)
}

fun removeRecent(ctx: Context, uri: Uri) {
    val raw = loadRecents(ctx).filter { it.first != uri }.joinToString("\n") { "${it.first}\t${it.second}" }
    ctx.getSharedPreferences("recents", Context.MODE_PRIVATE).edit().putString("list", raw).apply()
    pruneRecentFiles(ctx)
}

// ============================================================ app + navigation
enum class Screen { HOME, CAMERA, REVIEW, SAVED, VIEWER, TOOLS }

@Composable
fun ScannerApp(incoming: Uri? = null, onIncomingHandled: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pages = remember { mutableStateListOf<Page>() }
    var screen by remember { mutableStateOf(Screen.HOME) }
    var savedJpegs by remember { mutableStateOf<List<ByteArray>>(emptyList()) }
    var askDiscard by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var viewUri by remember { mutableStateOf<Uri?>(null) }
    val act = context as? android.app.Activity
    SideEffect {
        act?.window?.let { w ->
            val c = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
            c.isAppearanceLightStatusBars = screen != Screen.CAMERA && !Pal.dark
            c.isAppearanceLightNavigationBars = screen != Screen.CAMERA && !Pal.dark
        }
    }

    fun openDoc(u: Uri) {
        scope.launch {
            importing = true
            val local = withContext(Dispatchers.IO) { try { importToRecents(context, u) } catch (e: Exception) { null } } ?: u
            importing = false
            addRecent(context, local)
            viewUri = local
            screen = Screen.VIEWER
        }
    }

    LaunchedEffect(incoming) {
        if (incoming != null) { openDoc(incoming); onIncomingHandled() }
    }

    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            try {
                context.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {}
            openDoc(u)
        }
    }

    fun discardAll() {
        pages.forEach { it.file.delete() }
        pages.clear()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            importing = true
            scope.launch {
                val made = withContext(Dispatchers.Default) {
                    uris.mapNotNull { u -> try { importPage(context, u) } catch (e: Exception) { null } }
                }
                pages.addAll(made)
                importing = false
                if (made.isEmpty()) Toast.makeText(context, "Could not read those images", Toast.LENGTH_SHORT).show()
                else screen = Screen.REVIEW
            }
        }
    }

    BackHandler(enabled = screen != Screen.HOME) {
        when (screen) {
            Screen.CAMERA -> if (pages.isEmpty()) screen = Screen.HOME else askDiscard = true
            Screen.REVIEW -> screen = Screen.CAMERA
            Screen.SAVED -> screen = Screen.HOME
            Screen.VIEWER -> screen = Screen.HOME
            Screen.TOOLS -> screen = Screen.HOME
            else -> {}
        }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val fwd = targetState.ordinal > initialState.ordinal
                (fadeIn(tween(220, delayMillis = 60)) + slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { if (fwd) it / 14 else -it / 14 }) togetherWith
                        (fadeOut(tween(140)) + slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { if (fwd) -it / 14 else it / 14 })
            },
            label = "screens"
        ) { s ->
            when (s) {
                Screen.HOME -> HomeScreen(
                    onScan = { screen = Screen.CAMERA },
                    onImport = { picker.launch("image/*") },
                    importing = importing,
                    onOpenFile = { docPicker.launch(DOC_MIMES) },
                    onOpenRecent = { openDoc(it) },
                    onTools = { screen = Screen.TOOLS }
                )
                Screen.CAMERA -> CameraPermissionGate(
                    onBack = { if (pages.isEmpty()) screen = Screen.HOME else askDiscard = true }
                ) {
                    CameraScreen(
                        pages = pages,
                        onAdd = { pages.add(it) },
                        onNext = { screen = Screen.REVIEW },
                        onBack = { if (pages.isEmpty()) screen = Screen.HOME else askDiscard = true }
                    )
                }
                Screen.REVIEW -> ReviewScreen(
                    pages = pages,
                    onBack = { screen = Screen.CAMERA },
                    onSaved = { jp ->
                        savedJpegs = jp
                        screen = Screen.SAVED
                    }
                )
                Screen.TOOLS -> PdfToolsScreen(onBack = { screen = Screen.HOME })
                Screen.VIEWER -> {
                    val u = viewUri
                    if (u != null) ViewerScreen(u) { screen = Screen.HOME }
                }
                Screen.SAVED -> SavedScreen(
                    jpegs = savedJpegs,
                    onHome = { screen = Screen.HOME },
                    onAnother = { screen = Screen.CAMERA }
                )
            }
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            shape = RoundedCornerShape(16.dp), containerColor = Surf, titleContentColor = TextHi, textContentColor = TextLo,
            title = { Text("Discard scans?") },
            text = { Text("${pages.size} unsaved page(s) will be lost.") },
            confirmButton = {
                TextButton(onClick = { askDiscard = false; discardAll(); screen = Screen.HOME }) {
                    Text("Discard", color = Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { askDiscard = false }) { Text("Keep", color = Accent) }
            }
        )
    }
}

@Composable
fun CameraPermissionGate(onBack: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (granted) {
        content()
    } else {
        Column(
            Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier.size(84.dp).clip(CircleShape).background(Surf),
                contentAlignment = Alignment.Center
            ) { Ico("doc", Accent, Modifier.size(38.dp)) }
            Spacer(Modifier.height(20.dp))
            Text("Camera access needed", color = TextHi, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "NPC Docs uses the camera to scan pages. Photos never leave your phone.",
                color = TextLo, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
            NpcButton("Allow camera", { launcher.launch(Manifest.permission.CAMERA) })
            Spacer(Modifier.height(10.dp))
            NpcButton("Back", onBack, filled = false)
        }
    }
}

// ============================================================ HOME
private enum class RFilter(val label: String) { ALL("All"), DOCS("Documents"), SCANS("Scans") }

private class RItem(
    val key: String, val name: String, val sub: String, val tag: String,
    val uri: Uri, val scan: SavedPdf?
)

@Composable
fun HomeScreen(
    onScan: () -> Unit, onImport: () -> Unit, importing: Boolean,
    onOpenFile: () -> Unit, onOpenRecent: (Uri) -> Unit, onTools: () -> Unit
) {
    val context = LocalContext.current
    var list by remember { mutableStateOf<List<SavedPdf>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf<SavedPdf?>(null) }
    val recents = remember { loadRecents(context).toMutableStateList() }
    var filter by remember { mutableStateOf(RFilter.ALL) }
    var showAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var showAbout by remember { mutableStateOf(false) }
    BackHandler(enabled = showAbout) { showAbout = false }

    LaunchedEffect(Unit) {
        list = withContext(Dispatchers.IO) { loadSaved(context) }
        loaded = true
    }

    val docs = remember(recents.size) {
        recents.distinctBy { it.first }.map {
            RItem("d" + it.first, it.second, "Opened file", it.second.substringAfterLast('.', "DOC").uppercase().take(4), it.first, null)
        }
    }
    val scans = remember(list) { list.distinctBy { it.uri }.map { RItem("s" + it.uri, "Scan · ${fmtDate(it.date)}", fmtSize(it.size), "PDF", it.uri, it) } }
    val pool = when (filter) {
        RFilter.ALL -> docs + scans
        RFilter.DOCS -> docs
        RFilter.SCANS -> scans
    }
    val shown = if (showAll) pool
    else if (filter == RFilter.ALL) docs.take(3) + scans.take(3)
    else pool.take(6)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().systemBarsPadding(),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Appear(0) {
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(Accent),
                                contentAlignment = Alignment.Center
                            ) { Ico("doc", Pal.onAccent, Modifier.size(17.dp)) }
                            Spacer(Modifier.width(10.dp))
                            Text("NPC DOCS", color = TextHi, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                            Spacer(Modifier.weight(1f))
                            IconBtn("info", { showAbout = true }, bg = Color.Transparent)
                        }
                        Spacer(Modifier.height(20.dp))
                        Text(
                            androidx.compose.ui.text.buildAnnotatedString {
                                append("Scan it.\n")
                                withStyle(androidx.compose.ui.text.SpanStyle(color = TextLo)) { append("Read it.\nShare it.") }
                            },
                            color = TextHi, fontSize = 40.sp, lineHeight = 44.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("Free. Offline. Private.", color = TextLo, fontSize = 13.sp)
                    }
                }
            }
            item { Appear(1) { ScanCta(onScan) } }
            item {
                Appear(2) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for ((ic, label, act) in listOf(
                            Triple("image", "Import", onImport),
                            Triple("book", "Open", onOpenFile),
                            Triple("copy", "PDF tools", onTools)
                        )) {
                            Column(
                                Modifier.weight(1f).pressable(0.96f, act)
                                    .clip(RoundedCornerShape(16.dp))
                                    .border(1.dp, Pal.outline, RoundedCornerShape(16.dp))
                                    .padding(vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Ico(ic, TextHi, Modifier.size(22.dp))
                                Spacer(Modifier.height(8.dp))
                                Text(label, color = TextHi, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            item {
                Appear(3) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("RECENT", color = TextLo, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.8.sp, modifier = Modifier.weight(1f))
                        for (f in RFilter.values()) {
                            val sel = filter == f
                            val bg by animateColorAsState(if (sel) Accent else Color.Transparent, label = "chipBg")
                            val fg by animateColorAsState(if (sel) Pal.onAccent else TextLo, label = "chipFg")
                            Text(
                                f.label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 6.dp).pressable(0.95f) { filter = f; showAll = false }
                                    .clip(RoundedCornerShape(50))
                                    .border(1.dp, if (sel) Accent else Pal.outline, RoundedCornerShape(50))
                                    .background(bg)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
            if (loaded && pool.isEmpty()) item { EmptyState() }
            itemsIndexed(shown, key = { _, r -> r.key }) { i, r ->
                Appear(4 + i) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth()
                                .pressable(0.98f) { if (r.scan != null) openPdf(context, r.uri) else onOpenRecent(r.uri) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(44.dp).border(1.dp, Pal.outline, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) { Text(r.tag, color = TextHi, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp) }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    r.name, color = TextHi, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Text(r.sub, color = TextLo, fontSize = 12.sp)
                            }
                            if (r.scan != null) {
                                IconBtn("share", { sharePdf(context, r.uri) }, tint = TextLo, bg = Color.Transparent)
                                IconBtn("trash", { del = r.scan }, tint = TextLo, bg = Color.Transparent)
                            } else {
                                IconBtn("close", { removeRecent(context, r.uri); recents.removeAll { it.first == r.uri } }, tint = TextLo, bg = Color.Transparent)
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.outline))
                    }
                }
            }
            if (pool.size > shown.size || (showAll && pool.size > 6)) item {
                Text(
                    if (showAll) "Show less" else "Show all (${pool.size})",
                    color = TextHi, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.pressable(0.96f) { showAll = !showAll }.padding(vertical = 6.dp)
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }

        AboutPanel(showAbout) { showAbout = false }

        if (importing) {
            Box(
                Modifier.fillMaxSize().background(Bg.copy(alpha = 0.88f))
                    .pointerInput(Unit) {},
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("Importing…", color = TextHi)
                }
            }
        }
    }

    val d = del
    if (d != null) {
        AlertDialog(
            onDismissRequest = { del = null },
            shape = RoundedCornerShape(16.dp), containerColor = Surf, titleContentColor = TextHi, textContentColor = TextLo,
            title = { Text("Delete this PDF?") },
            text = { Text("It will be removed from Downloads/NPC Docs.") },
            confirmButton = {
                TextButton(onClick = {
                    del = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try { context.contentResolver.delete(d.uri, null, null); true } catch (e: Exception) { false }
                        }
                        if (!ok) Toast.makeText(context, "Could not delete", Toast.LENGTH_SHORT).show()
                        list = withContext(Dispatchers.IO) { loadSaved(context) }
                    }
                }) { Text("Delete", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { del = null }) { Text("Cancel", color = TextHi) } }
        )
    }
}

// ============================================================ ABOUT PANEL
@Composable
private fun AboutLabel(text: String) {
    Text(
        text.uppercase(), color = TextLo, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.8.sp, modifier = Modifier.padding(top = 28.dp, bottom = 10.dp)
    )
}

@Composable
private fun AboutText(text: String) {
    Text(text, color = TextHi, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
private fun AboutFeature(n: String, title: String, desc: String) {
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.outline))
        Row(Modifier.padding(vertical = 14.dp)) {
            Text(n, color = TextLo, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp, modifier = Modifier.width(34.dp).padding(top = 4.dp))
            Column {
                Text(title, color = TextHi, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
                Spacer(Modifier.height(2.dp))
                Text(desc, color = TextLo, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }
}

@Composable
private fun AboutPoint(bold: String, text: String) {
    Row(Modifier.padding(vertical = 5.dp)) {
        Box(Modifier.padding(top = 8.dp).size(4.dp).background(TextHi, CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
                append(text)
            },
            color = TextHi, fontSize = 14.sp, lineHeight = 21.sp
        )
    }
}

/** Slide-in "About" panel from the right edge, with a dimmed backdrop. */
@Composable
fun BoxScope.AboutPanel(visible: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val ver = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0" } catch (e: Exception) { "1.0" }
    }
    val w = minOf(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * 0.9f, 420f).dp
    val noRipple = remember { MutableInteractionSource() }

    AnimatedVisibility(visible = visible, enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
                .clickable(interactionSource = noRipple, indication = null, onClick = onClose)
        )
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.CenterEnd),
        enter = slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { it },
        exit = slideOutHorizontally(tween(280, easing = FastOutSlowInEasing)) { it }
    ) {
        Row(Modifier.fillMaxHeight().width(w).background(Bg).pointerInput(Unit) {}) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(Pal.outline))
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ABOUT", color = TextHi, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
                    IconBtn("close", onClose, bg = Color.Transparent)
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.outline))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 32.dp)
                ) {
                    Spacer(Modifier.height(26.dp))
                    Text("NPC Docs", color = TextHi, fontSize = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Scan it. Read it. Share it.", color = TextLo, fontSize = 14.sp)
                    Spacer(Modifier.height(2.dp))
                    Text("Version $ver", color = TextLo, fontSize = 12.sp)

                    AboutLabel("Why it was built")
                    Text(
                        androidx.compose.ui.text.buildAnnotatedString {
                            withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                append("I needed a scanner, and a document opener, and I could not find one app that did both well. ")
                            }
                            withStyle(androidx.compose.ui.text.SpanStyle(color = TextLo)) {
                                append("Every free option was cluttered, watermarked or locked behind a plan. So I built the one I wanted: simple, fast and honest.")
                            }
                        },
                        color = TextHi, fontSize = 17.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp
                    )

                    AboutLabel("Features")
                    AboutFeature("01", "Scan", "Automatic edge detection, crop, and Magic, Gray or B&W looks.")
                    AboutFeature("02", "Read", "PDF, Word, PowerPoint, Excel, CSV, text and images.")
                    AboutFeature("03", "Edit PDFs", "Merge, split, reorder and compress.")
                    AboutFeature("04", "Free", "No ads, no watermark, no subscription.")
                    AboutFeature("05", "No account", "Fully offline. Your files stay on your device.")

                    AboutLabel("Developer")
                    Text("zainthenpc", color = TextHi, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
                    Spacer(Modifier.height(4.dp))
                    Text("BS Artificial Intelligence\nPAF-IAST, Haripur, Pakistan", color = TextLo, fontSize = 13.sp, lineHeight = 19.sp)
                    Spacer(Modifier.height(16.dp))
                    NpcButton(
                        "GitHub",
                        {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/zain-the-npc")))
                            } catch (e: Exception) {
                                Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
                            }
                        },
                        Modifier.fillMaxWidth(), filled = false
                    )
                    Spacer(Modifier.height(10.dp))
                    NpcButton(
                        "zxn.npc@gmail.com",
                        {
                            try {
                                context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:zxn.npc@gmail.com")))
                            } catch (e: Exception) {
                                Toast.makeText(context, "No email app found", Toast.LENGTH_SHORT).show()
                            }
                        },
                        Modifier.fillMaxWidth(), filled = false
                    )
                    Spacer(Modifier.height(26.dp))
                    Text("© 2026 NPC Docs", color = TextLo, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun ScanCta(onClick: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "scan")
    val sweep = inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "sw"
    )
    val fg = Pal.onAccent
    Row(
        Modifier.fillMaxWidth().pressable(0.97f, onClick).clip(RoundedCornerShape(20.dp))
            .background(Accent).padding(horizontal = 22.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Scan document", color = fg, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp)
            Spacer(Modifier.height(3.dp))
            Text("Automatic edge detection", color = fg.copy(alpha = 0.6f), fontSize = 12.sp)
        }
        Canvas(Modifier.size(40.dp, 52.dp)) {
            drawRoundRect(
                fg.copy(alpha = 0.9f), cornerRadius = CornerRadius(8f, 8f),
                style = Stroke(width = 3f)
            )
            for (k in 1..3) {
                val yy = size.height * (0.2f + k * 0.18f)
                drawLine(
                    fg.copy(alpha = 0.3f), Offset(size.width * 0.2f, yy),
                    Offset(size.width * 0.8f, yy), strokeWidth = 3f, cap = StrokeCap.Round
                )
            }
            val y = size.height * (0.08f + 0.84f * sweep.value)
            drawLine(fg, Offset(-4f, y), Offset(size.width + 4f, y), strokeWidth = 4f, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun EmptyState() {
    val inf = rememberInfiniteTransition(label = "bob")
    val dy = inf.animateFloat(
        -8f, 8f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "dy"
    )
    Column(
        Modifier.fillMaxWidth().padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.graphicsLayer { translationY = dy.value * density }
                .size(84.dp).clip(CircleShape).background(Surf),
            contentAlignment = Alignment.Center
        ) { Ico("doc", Accent, Modifier.size(38.dp)) }
        Spacer(Modifier.height(16.dp))
        Text("No scans yet", color = TextHi, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Scan your first page and it shows up here.", color = TextLo, textAlign = TextAlign.Center)
    }
}

@Composable
fun SavedRow(pdf: SavedPdf, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().pressable(onOpen).clip(RoundedCornerShape(20.dp))
            .background(Surf).padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(SurfHi),
            contentAlignment = Alignment.Center
        ) { Ico("doc", Accent, Modifier.size(24.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Scan · ${fmtDate(pdf.date)}", color = TextHi, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(fmtSize(pdf.size), color = TextLo, fontSize = 12.sp)
        }
        IconBtn("share", onShare, bg = Color.Transparent)
        IconBtn("trash", onDelete, tint = Danger, bg = Color.Transparent)
    }
}

// ============================================================ CAMERA
private fun blendUnused() {}

@Composable
fun PageStack(pages: List<Page>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (pages.isEmpty()) return
    val pop = remember { Animatable(1f) }
    LaunchedEffect(pages.size) {
        pop.snapTo(1.25f)
        pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 400f))
    }
    Box(
        modifier.size(84.dp, 92.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
            .pressable(onClick)
    ) {
        pages.takeLast(3).forEachIndexed { i, p ->
            Image(
                bitmap = p.thumb.asImageBitmap(),
                contentDescription = "Scanned page",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = (i * 8).dp, y = (-i * 6).dp)
                    .size(56.dp, 72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(2.dp, Color.White, RoundedCornerShape(8.dp))
            )
        }
        Text(
            "${pages.size}", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopEnd).background(CamHi, CircleShape)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun Shutter(found: Boolean, busy: Boolean, onClick: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "pulse")
    val pulse = inf.animateFloat(
        1f, 1.1f, infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p"
    )
    val ring by animateColorAsState(if (found) CamHi else Color.White.copy(alpha = 0.45f), label = "ring")
    Box(
        Modifier.size(86.dp).pressable { if (!busy) onClick() },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(84.dp)
                .graphicsLayer { val s = if (found && !busy) pulse.value else 1f; scaleX = s; scaleY = s }
                .border(4.dp, ring, CircleShape)
        )
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(if (busy) SurfHi else ring),
            contentAlignment = Alignment.Center
        ) {
            if (busy) CircularProgressIndicator(color = CamHi, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
fun CameraScreen(pages: List<Page>, onAdd: (Page) -> Unit, onNext: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = context as LifecycleOwner
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var corners by remember { mutableStateOf<List<PointF>?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var busy by remember { mutableStateOf(false) }
    val flash = remember { Animatable(0f) }

    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
    }
    val tracker = remember { CvScanner.BoxTracker() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also { ia ->
                ia.setAnalyzer(executor) { proxy ->
                    try {
                        val bmp = proxy.toBitmap()
                        val rot = proxy.imageInfo.rotationDegrees
                        val upright = if (rot == 0) bmp else Bitmap.createBitmap(
                            bmp, 0, 0, bmp.width, bmp.height,
                            Matrix().apply { postRotate(rot.toFloat()) }, true
                        )
                        corners = tracker.update(CvScanner.live(upright))
                    } catch (e: Exception) {
                        // skip this frame
                    } finally {
                        proxy.close()
                    }
                }
            }
    }
    val found = corners != null

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).align(Alignment.Center)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx)
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener({
                        val provider = providerFuture.get()
                        val preview = Preview.Builder()
                            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                            .build()
                            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                        provider.unbindAll()
                        camera = provider.bindToLifecycle(
                            lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA,
                            preview, imageCapture, analysis
                        )
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
            Canvas(Modifier.fillMaxSize()) {
                val c = corners
                if (c != null && c.size == 4) {
                    val path = Path().apply {
                        moveTo(c[0].x * size.width, c[0].y * size.height)
                        for (i in 1..3) lineTo(c[i].x * size.width, c[i].y * size.height)
                        close()
                    }
                    drawPath(path, CamHi.copy(alpha = 0.14f))
                    drawPath(path, CamHi, style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    for (p in c) drawCircle(CamHi, 9f, Offset(p.x * size.width, p.y * size.height))
                }
            }
        }

        // top bar
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBtn("close", onBack, bg = Color.Black.copy(alpha = 0.5f))
            Spacer(Modifier.weight(1f))
            IconBtn(
                "bolt",
                { torchOn = !torchOn; camera?.cameraControl?.enableTorch(torchOn) },
                tint = if (torchOn) Color.Black else Color.White,
                bg = if (torchOn) CamHi else Color.Black.copy(alpha = 0.5f)
            )
        }

        // flashlight tip
        val tipA by animateFloatAsState(if (torchOn) 0f else 1f, tween(300), label = "tip")
        if (tipA > 0.01f) {
            Row(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp)
                    .graphicsLayer { alpha = tipA }
                    .pressable { torchOn = true; camera?.cameraControl?.enableTorch(true) }
                    .clip(RoundedCornerShape(50)).background(CamHi)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Ico("bolt", Color.Black, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "Always use the flashlight for best results",
                    color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }
        LaunchedEffect(Unit) { CvScanner.splitSpread = true }

        // bottom controls
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val pillBg by animateColorAsState(if (found) CamHi else Color.Black.copy(alpha = 0.55f), label = "pill")
            val nextScale by animateFloatAsState(
                if (pages.isNotEmpty()) 1f else 0f, spring(dampingRatio = 0.55f), label = "next"
            )
            Text(
                if (found) "Page found" else "Looking for a page…",
                color = if (found) Color.Black else Color(0xFFD9D9D9), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(pillBg)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    PageStack(pages, onClick = { if (!busy) onNext() })
                }
                Shutter(found = found, busy = busy) {
                    busy = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    scope.launch { flash.snapTo(0.75f); flash.animateTo(0f, tween(280)) }
                    val hint = corners
                    takePhoto(
                        context, imageCapture,
                        onSaved = { file ->
                            scope.launch {
                                val page = withContext(Dispatchers.Default) {
                                    try { buildPage(file, hint) } catch (e: Exception) { null }
                                }
                                if (page != null) onAdd(page)
                                else Toast.makeText(context, "Scan failed, try again", Toast.LENGTH_SHORT).show()
                                busy = false
                            }
                        },
                        onFail = { busy = false }
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (nextScale > 0.01f) {
                        Box(Modifier.graphicsLayer { scaleX = nextScale; scaleY = nextScale; alpha = nextScale.coerceIn(0f, 1f) }) {
                            NpcButton("Next · ${pages.size}", onNext, enabled = !busy)
                        }
                    }
                }
            }
        }

        // capture flash
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = flash.value }.background(Color.White))
    }
}

// ============================================================ REVIEW
@Composable
fun ReviewScreen(
    pages: MutableList<Page>,
    onBack: () -> Unit,
    onSaved: (List<ByteArray>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { pages.size })
    var look by remember { mutableStateOf(CvScanner.look) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var rendering by remember { mutableStateOf(false) }
    var cropIdx by remember { mutableStateOf(-1) }
    var menuOpen by remember { mutableStateOf(false) }
    var askName by remember { mutableStateOf(false) }
    var pdfName by remember { mutableStateOf("") }

    if (cropIdx in pages.indices) {
        val idx = cropIdx
        CropScreen(pages[idx]) { np ->
            if (np != null && idx in pages.indices) pages[idx] = np
            cropIdx = -1
        }
        return
    }

    fun applyLook(l: CvScanner.Look) {
        if (l == look || rendering) return
        scope.launch {
            rendering = true
            CvScanner.look = l
            look = l
            val snap = pages.toList()
            val made = withContext(Dispatchers.Default) {
                snap.map { try { rebuildPage(it, it.corners) } catch (e: Exception) { it } }
            }
            made.forEachIndexed { i, np ->
                val at = pages.indexOfFirst { it === snap[i] }
                if (at >= 0) pages[at] = np
            }
            rendering = false
        }
    }

    fun startSave(name: String) {
                    scope.launch {
                        saving = true
                        progress = 0
                        status = "Building PDF…"
                        val list = pages.toList()
                        val ok = PdfMaker.export(context, list, name)
                        saving = false
                        if (ok) {
                            val jp = list.map { it.jpeg }
                            list.forEach { it.file.delete() }
                            pages.clear()
                            onSaved(jp)
                        }
                    }
    }
    if (askName) {
        AlertDialog(
            onDismissRequest = { askName = false },
            shape = RoundedCornerShape(16.dp), containerColor = Surf, titleContentColor = TextHi, textContentColor = TextLo,
            title = { Text("Name your PDF") },
            text = {
                OutlinedTextField(
                    value = pdfName, onValueChange = { pdfName = it }, singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextHi, unfocusedTextColor = TextHi,
                        focusedBorderColor = Accent, unfocusedBorderColor = SurfHi, cursorColor = Accent
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { askName = false; startSave(pdfName) }) { Text("Save", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { askName = false }) { Text("Cancel", color = TextLo) }
            }
        )
    }

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", onBack)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Review", color = TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Page ${pagerState.currentPage + 1} of ${pages.size}", color = TextLo, fontSize = 12.sp)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 36.dp),
                pageSpacing = 14.dp
            ) { i ->
                val pg = pages.getOrNull(i)
                if (pg != null) {
                    val bmp = remember(pg.jpeg) {
                        val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeByteArray(pg.jpeg, 0, pg.jpeg.size, o)
                    }
                    Box(
                        Modifier.fillMaxSize().padding(vertical = 10.dp).graphicsLayer {
                            val f = abs((pagerState.currentPage - i) + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
                            val s = 1f - 0.08f * f
                            scaleX = s; scaleY = s; alpha = 1f - 0.45f * f
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Page ${i + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .aspectRatio(bmp.width.toFloat() / bmp.height)
                                .shadow(12.dp, RoundedCornerShape(10.dp))
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                        )
                    }
                }
            }
            if (rendering) {
                Box(
                    Modifier.fillMaxSize().background(Bg.copy(alpha = 0.88f)).pointerInput(Unit) {},
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Accent)
                        Spacer(Modifier.height(10.dp))
                        Text("Applying look…", color = TextHi)
                    }
                }
            }
        }

        // dots
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
            for (i in pages.indices) {
                val on = i == pagerState.currentPage
                val w by animateDpAsState(if (on) 20.dp else 7.dp, label = "dot")
                Box(
                    Modifier.padding(horizontal = 3.dp).height(7.dp).width(w)
                        .clip(RoundedCornerShape(50)).background(if (on) Accent else SurfHi)
                )
            }
        }

        // look pills
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
            listOf(CvScanner.Look.MAGIC to "Magic", CvScanner.Look.GRAY to "Gray", CvScanner.Look.BW to "B&W").forEach { (l, name) ->
                val sel = look == l
                val bg by animateColorAsState(if (sel) Accent else Color.Transparent, label = "lp")
                Text(
                    name, color = if (sel) Pal.onAccent else TextHi, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 4.dp)
                        .then(if (!saving && !rendering) Modifier.pressable { applyLook(l) } else Modifier)
                        .clip(RoundedCornerShape(50)).border(1.dp, if (sel) Accent else Pal.outline, RoundedCornerShape(50)).background(bg)
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                )
            }
        }

        // actions
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ActionTile("plus", "Add", onBack, enabled = !saving && !rendering, pad = 5.dp)
            ActionTile("back", "Left", {
                val i = pagerState.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                if (i > 0 && i < pages.size) {
                    val t = pages[i]; pages[i] = pages[i - 1]; pages[i - 1] = t
                    scope.launch { pagerState.animateScrollToPage(i - 1) }
                }
            }, enabled = !saving && !rendering, pad = 5.dp)
            ActionTile("next", "Right", {
                val i = pagerState.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                if (i >= 0 && i < pages.size - 1) {
                    val t = pages[i]; pages[i] = pages[i + 1]; pages[i + 1] = t
                    scope.launch { pagerState.animateScrollToPage(i + 1) }
                }
            }, enabled = !saving && !rendering, pad = 5.dp)
            ActionTile("rotate", "Rotate", {
                if (pages.isNotEmpty()) {
                    val old = pages[pagerState.currentPage.coerceIn(0, pages.size - 1)]
                    scope.launch {
                        val np = withContext(Dispatchers.Default) { rotatePage(old) }
                        val at = pages.indexOfFirst { it === old }
                        if (at >= 0) pages[at] = np
                    }
                }
            }, enabled = !saving && !rendering, pad = 5.dp)
            ActionTile("crop", "Crop", {
                if (pages.isNotEmpty()) cropIdx = pagerState.currentPage.coerceIn(0, pages.size - 1)
            }, enabled = !saving && !rendering, pad = 5.dp)
            ActionTile("trash", "Delete", {
                if (pages.isNotEmpty()) {
                    val i = pagerState.currentPage.coerceIn(0, pages.size - 1)
                    pages[i].file.delete()
                    pages.removeAt(i)
                    if (pages.isEmpty()) onBack()
                }
            }, enabled = !saving && !rendering, tint = Danger, pad = 5.dp)
        }

        // save
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            AnimatedVisibility(visible = saving) {
                Column {
                    LinearProgressIndicator(color = Accent, trackColor = SurfHi, modifier = Modifier.fillMaxWidth())
                    Text(status, color = TextLo, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            NpcButton(
                if (saving) "Saving…" else "Save PDF",
                onClick = {
                    pdfName = "NPC_Scan_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date())
                    askName = true
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving && !rendering,
                icon = "doc"
            )
        }
    }
}

// ============================================================ CROP
@Composable
fun CropScreen(page: Page, onDone: (Page?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val img = remember(page) { loadUpright(page.file, 2) }
    var pts by remember(page) { mutableStateOf(page.corners) }
    var active by remember { mutableStateOf(-1) }
    var working by remember { mutableStateOf(false) }
    BackHandler { if (!working) onDone(null) }

    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Crop", color = TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
        Text("Drag each corner to where you want it", color = TextLo, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(img.width.toFloat() / img.height.toFloat())) {
                Image(
                    bitmap = img.asImageBitmap(), contentDescription = "Original photo",
                    contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()
                )
                Canvas(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { start ->
                                var best = -1
                                var bd = 90f * 90f
                                for (i in 0..3) {
                                    val dx = pts[i].x * size.width - start.x
                                    val dy = pts[i].y * size.height - start.y
                                    val d = dx * dx + dy * dy
                                    if (d < bd) { bd = d; best = i }
                                }
                                active = best
                            },
                            onDrag = { change, drag ->
                                val a = active
                                if (a >= 0) {
                                    change.consume()
                                    val p = pts[a]
                                    val np = PointF(
                                        (p.x + drag.x / size.width).coerceIn(0f, 1f),
                                        (p.y + drag.y / size.height).coerceIn(0f, 1f)
                                    )
                                    pts = pts.toMutableList().also { it[a] = np }
                                }
                            },
                            onDragEnd = { active = -1 },
                            onDragCancel = { active = -1 }
                        )
                    }
                ) {
                    val path = Path().apply {
                        moveTo(pts[0].x * size.width, pts[0].y * size.height)
                        for (i in 1..3) lineTo(pts[i].x * size.width, pts[i].y * size.height)
                        close()
                    }
                    drawPath(path, CamHi.copy(alpha = 0.12f))
                    drawPath(path, CamHi, style = Stroke(width = 5f, join = StrokeJoin.Round))
                    for (i in 0..3) {
                        val c = Offset(pts[i].x * size.width, pts[i].y * size.height)
                        drawCircle(Color.Black.copy(alpha = 0.5f), 34f, c)
                        drawCircle(if (i == active) Color.White else Color(0xFFBDBDBD), 26f, c, alpha = 0.9f)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            NpcButton("Cancel", { onDone(null) }, Modifier.weight(1f), filled = false, enabled = !working)
            NpcButton("Auto", { pts = CvScanner.detectCorners(img, null) }, Modifier.weight(1f), filled = false, enabled = !working)
            NpcButton(
                if (working) "Working…" else "Apply",
                {
                    working = true
                    scope.launch {
                        val np = withContext(Dispatchers.Default) {
                            try { rebuildPage(page, pts) } catch (e: Exception) { null }
                        }
                        if (np == null) Toast.makeText(context, "Crop failed", Toast.LENGTH_SHORT).show()
                        working = false
                        onDone(np)
                    }
                },
                Modifier.weight(1f), enabled = !working
            )
        }
    }
}

// ============================================================ SAVED
@Composable
fun SavedScreen(jpegs: List<ByteArray>, onHome: () -> Unit, onAnother: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pdf by remember { mutableStateOf<SavedPdf?>(null) }

    LaunchedEffect(Unit) { pdf = withContext(Dispatchers.IO) { loadSaved(context).firstOrNull() } }

    val prog = remember { Animatable(0f) }
    LaunchedEffect(Unit) { prog.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }

    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(36.dp))
        val ink = Pal.text
        Canvas(Modifier.size(112.dp)) {
            val sw = 2.5.dp.toPx()
            val circleP = (prog.value / 0.6f).coerceIn(0f, 1f)
            val checkP = ((prog.value - 0.55f) / 0.45f).coerceIn(0f, 1f)
            drawArc(
                ink, -90f, 360f * circleP, false, topLeft = Offset(sw, sw),
                size = Size(size.width - 2 * sw, size.height - 2 * sw), style = Stroke(sw, cap = StrokeCap.Round)
            )
            val w = size.width
            val p1 = Offset(w * 0.30f, w * 0.52f); val p2 = Offset(w * 0.44f, w * 0.66f); val p3 = Offset(w * 0.71f, w * 0.37f)
            val path = Path().apply { moveTo(p1.x, p1.y); lineTo(p2.x, p2.y); lineTo(p3.x, p3.y) }
            val pm = androidx.compose.ui.graphics.PathMeasure().apply { setPath(path, false) }
            val seg = Path()
            pm.getSegment(0f, pm.length * checkP, seg, true)
            drawPath(seg, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Spacer(Modifier.height(18.dp))
        Appear(0) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Saved", color = TextHi, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${jpegs.size} page${if (jpegs.size == 1) "" else "s"} · Downloads/NPC Docs",
                    color = TextLo, fontSize = 14.sp
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        Appear(1) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NpcButton("Open PDF", { pdf?.let { openPdf(context, it.uri) } }, Modifier.fillMaxWidth(), enabled = pdf != null, icon = "doc")
                NpcButton("Share", { pdf?.let { sharePdf(context, it.uri) } }, Modifier.fillMaxWidth(), filled = false, enabled = pdf != null, icon = "share")
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NpcButton("Scan another", onAnother, filled = false)
            NpcButton("Home", onHome, filled = false)
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ============================================================ page building (same logic as before)
private fun importPage(context: Context, uri: Uri): Page {
    val f = File(context.cacheDir, "import_${System.nanoTime()}.jpg")
    context.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
    return buildPage(f, null)
}

/** Detect (or use the live box) + flatten one new photo into a Page. Runs off the main thread. */
private fun buildPage(file: File, hint: List<PointF>?): Page {
    val photo = loadUpright(file)
    val corners = CvScanner.detectCorners(photo, hint)
    val page = makePage(file, photo, corners)
    photo.recycle()
    return page
}

/** Re-flatten the original photo with the user's own corners (and the current look). */
/** Re-flatten the original photo with the user's own corners (keeps the look and the rotation). */
private fun rebuildPage(page: Page, corners: List<PointF>): Page {
    val photo = loadUpright(page.file)
    val np = makePage(page.file, photo, corners, page.rot)
    photo.recycle()
    return np
}

private fun makePage(file: File, photo: Bitmap, corners: List<PointF>, rot: Int = 0): Page {
    var prep = CvScanner.renderPage(photo, corners)
    if (rot != 0) prep = turn(prep, rot)
    return packPage(file, corners, rot, prep)
}

private fun turn(src: Bitmap, deg: Int): Bitmap {
    val m = Matrix().apply { postRotate(deg.toFloat()) }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
}

private fun packPage(file: File, corners: List<PointF>, rot: Int, prep: Bitmap): Page {
    val th = 160
    val tw = (prep.width * th.toFloat() / prep.height).toInt().coerceAtLeast(1)
    val thumb = Bitmap.createScaledBitmap(prep, tw, th, true)
    val bytes = ByteArrayOutputStream()
        .also { prep.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        .toByteArray()
    return Page(file, corners, bytes, thumb, rot)
}

/** Turn a page 90° clockwise. Fast: rotates the finished page, and Crop/Look keep the turn. */
private fun rotatePage(page: Page): Page {
    val src = BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size)
    val r = turn(src, 90)
    return packPage(page.file, page.corners, (page.rot + 90) % 360, r)
}
private fun takePhoto(
    context: Context,
    imageCapture: ImageCapture,
    onSaved: (File) -> Unit,
    onFail: () -> Unit
) {
    val file = File(context.cacheDir, "capture_${System.currentTimeMillis()}.jpg")
    val options = ImageCapture.OutputFileOptions.Builder(file).build()
    imageCapture.takePicture(
        options,
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                onSaved(file)
            }

            override fun onError(exc: ImageCaptureException) {
                Toast.makeText(context, "Capture failed: ${exc.message}", Toast.LENGTH_LONG).show()
                onFail()
            }
        }
    )
}

/** Loads the JPEG and rotates it the right way up (phones store the turn in EXIF). */
private fun loadUpright(file: File, sample: Int = 1): Bitmap {
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
    val orientation = ExifInterface(file.absolutePath)
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (degrees == 0f) return bmp
    val m = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
}
package io.pdof.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import io.pdof.app.Prefs
import io.pdof.app.vnc.Keysyms
import io.pdof.app.vnc.Viewer
import kotlin.math.max
import kotlin.math.min

/** Wallpaper-free fallback rule: 1 cm ≈ 16 dp on a phone. */

@Composable
fun ViewerScreen(prefs: Prefs, onBack: () -> Unit) {
    val frame by Viewer.frame.collectAsState()
    val connected by Viewer.connected.collectAsState()
    val desktop by Viewer.desktopSize.collectAsState()
    val error by Viewer.error.collectAsState()
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    var zoom by remember { mutableFloatStateOf(1f) }
    var showKeys by remember { mutableStateOf(false) }
    var typeMode by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var superKey by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(Size.Zero) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    // Host -> guest clipboard on open, when the user enabled sync.
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(connected) {
        if (!connected || !prefs.clipboardSync) return@LaunchedEffect
        runCatching {
            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!text.isNullOrBlank()) Viewer.cutText(text)
        }
    }

    val dw = max(desktop.first, 1)
    val dh = max(desktop.second, 1)
    val fit = if (canvasSize.width > 0f) min(canvasSize.width / dw, canvasSize.height / dh) else 1f
    val scale = fit * zoom
    val offsetX = (canvasSize.width - dw * scale) / 2f
    val offsetY = (canvasSize.height - dh * scale) / 2f

    fun toGuest(x: Float, y: Float): Pair<Int, Int> {
        val gx = ((x - offsetX) / scale).toInt().coerceIn(0, dw - 1)
        val gy = ((y - offsetY) / scale).toInt().coerceIn(0, dh - 1)
        return gx to gy
    }

    fun click(mask: Int, x: Float, y: Float) {
        val (gx, gy) = toGuest(x, y)
        Viewer.pointer(mask, gx, gy)
        Viewer.pointer(0, gx, gy)
    }

    fun wheel(up: Boolean, x: Float, y: Float, horizontal: Boolean = false) {
        val (gx, gy) = toGuest(x, y)
        val button = when {
            horizontal && up -> 6
            horizontal -> 7
            up -> 4
            else -> 5
        }
        Viewer.pointer(button, gx, gy)
        Viewer.pointer(0, gx, gy)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { canvasSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val sym = Keysyms.forKeyCode(native.keyCode)
                    .takeIf { it != 0 } ?: Keysyms.printable(native)
                if (sym == 0) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> Viewer.key(sym, true)
                    KeyEventType.KeyUp -> Viewer.key(sym, false)
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { click(1, it.x, it.y) },
                        onLongPress = { click(4, it.x, it.y) },
                        onDoubleTap = {
                            click(1, it.x, it.y)
                            click(1, it.x, it.y)
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        if (gestureZoom != 1f) {
                            zoom = (zoom * gestureZoom).coerceIn(0.5f, 4f)
                        } else if (pan.getDistance() > 0f) {
                            // Two-finger drag scrolls the guest.
                            val steps = (pan.getDistance() / 40f).toInt().coerceAtLeast(1)
                            val up = pan.y < 0
                            repeat(steps) { wheel(up, offsetX + dw * scale / 2, offsetY + dh * scale / 2) }
                        }
                    }
                },
        ) {
            val f = frame
            if (f != null) {
                drawImage(
                    image = f.bitmap.asImageBitmap(),
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(f.bitmap.width, f.bitmap.height),
                    dstOffset = IntOffset(offsetX.toInt(), offsetY.toInt()),
                    dstSize = IntSize((dw * scale).toInt(), (dh * scale).toInt()),
                    filterQuality = FilterQuality.Low,
                )
            }
        }

        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onBack) { Text("Back") }
            OutlinedButton(onClick = { showKeys = !showKeys }) { Text("Keys") }
            OutlinedButton(onClick = { typeMode = !typeMode }) { Text("Type") }
            OutlinedButton(onClick = { zoom = 1f }) { Text("Fit") }
            if (!connected) {
                Text("connecting...", color = Color.White, fontSize = 12.sp)
            }
        }

        if (error != null) {
            Surface(
                color = Color(0xCC000000),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp),
            ) {
                Text(
                    error ?: "",
                    color = Color(0xFFFFB4AB),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (typeMode) {
                SoftKeyboardBar()
            }
            if (showKeys) {
                KeyBar(
                    ctrl = ctrl,
                    alt = alt,
                    superKey = superKey,
                    onCtrl = { ctrl = it },
                    onAlt = { alt = it },
                    onSuper = { superKey = it },
                    onKey = { sym ->
                        if (ctrl) Viewer.key(Keysyms.CONTROL_L, true)
                        if (alt) Viewer.key(Keysyms.ALT_L, true)
                        if (superKey) Viewer.key(Keysyms.SUPER_L, true)
                        Viewer.key(sym, true)
                        Viewer.key(sym, false)
                        if (superKey) Viewer.key(Keysyms.SUPER_L, false)
                        if (alt) Viewer.key(Keysyms.ALT_L, false)
                        if (ctrl) Viewer.key(Keysyms.CONTROL_L, false)
                    },
                )
            }
        }

        if (!connected && frame == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Waiting for wayvnc in the guest", color = Color.White)
                Text(
                    "The desktop prints PDOF_DESKTOP_READY before this appears. " +
                        "If it stays here, open the console and export diagnostics.",
                    color = Color(0xFFB0B8C4),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun KeyBar(
    ctrl: Boolean,
    alt: Boolean,
    superKey: Boolean,
    onCtrl: (Boolean) -> Unit,
    onAlt: (Boolean) -> Unit,
    onSuper: (Boolean) -> Unit,
    onKey: (Int) -> Unit,
) {
    Surface(color = Color(0xCC161A20)) {
        Column(Modifier.fillMaxWidth().padding(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = ctrl, onClick = { onCtrl(!ctrl) }, label = { Text("Ctrl") })
                FilterChip(selected = alt, onClick = { onAlt(!alt) }, label = { Text("Alt") })
                FilterChip(selected = superKey, onClick = { onSuper(!superKey) }, label = { Text("Super") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.ESCAPE) }, label = { Text("Esc") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.TAB) }, label = { Text("Tab") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                FilterChip(selected = false, onClick = { onKey(Keysyms.LEFT) }, label = { Text("\u2190") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.UP) }, label = { Text("\u2191") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.DOWN) }, label = { Text("\u2193") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.RIGHT) }, label = { Text("\u2192") })
                FilterChip(selected = false, onClick = { onKey(Keysyms.RETURN) }, label = { Text("Enter") })
            }
        }
    }
}

/**
 * Soft keyboard input: a transparent field takes the IME text and sends each
 * new character as its own key event, then clears itself. Modifiers from the
 * key bar are not applied here; IME text arrives already composed.
 */
@Composable
private fun SoftKeyboardBar() {
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    Surface(color = Color(0xCC161A20)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = text,
                onValueChange = { new ->
                    if (new.length > text.length) {
                        new.drop(text.length).forEach { c ->
                            val sym = Keysyms.forChar(c)
                            if (sym != 0) {
                                Viewer.key(sym, true)
                                Viewer.key(sym, false)
                            }
                        }
                    } else if (new.length < text.length) {
                        repeat(text.length - new.length) {
                            Viewer.key(Keysyms.BACKSPACE, true)
                            Viewer.key(Keysyms.BACKSPACE, false)
                        }
                    }
                    text = ""
                },
                textStyle = TextStyle(color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .background(Color(0xFF22272F))
                    .padding(8.dp),
                singleLine = true,
            )
            Button(onClick = { text = "" ; focusRequester.requestFocus() }) { Text("Type") }
        }
    }
}

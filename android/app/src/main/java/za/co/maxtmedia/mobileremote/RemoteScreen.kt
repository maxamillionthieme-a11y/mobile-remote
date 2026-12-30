package za.co.maxtmedia.mobileremote

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import za.co.maxtmedia.mobileremote.rfb.Keysyms

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen(
    session: Session, store: PcStore, disconnect: () -> Unit,
    /** For ScreenCheck only: pretend the phone keyboard is open. */
    previewKeyboard: Boolean = false,
) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(MouseMode.valueOf(store.lastMode)) }
    val remote = remember(session) { RemoteView(context, session).also { it.mode = mode } }
    val imeOpen = WindowInsets.isImeVisible || previewKeyboard
    var barOpen by remember { mutableStateOf(true) }

    // Full screen while connected; system bars come back with a swipe.
    val hostView = LocalView.current
    DisposableEffect(Unit) {
        val window = (hostView.context as Activity).window
        val ctl = WindowCompat.getInsetsController(window, hostView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { ctl.show(WindowInsetsCompat.Type.systemBars()) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .imePadding()
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // (ScreenCheck draws on the computer, where Android's video surfaces don't exist.)
            if (!session.isPreview) AndroidView(factory = { VideoView(it, session, remote) }, modifier = Modifier.fillMaxSize())
            AndroidView(factory = { remote }, modifier = Modifier.fillMaxSize())

            // Scroll bar on the right edge: drag it to scroll the PC.
            ScrollBar(session, Modifier.align(Alignment.CenterEnd))

            // Top bar
            Row(
                Modifier.align(Alignment.TopEnd).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (barOpen) {
                    Row(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xCC1C1D1F))
                            .border(1.dp, C.line, RoundedCornerShape(16.dp))
                    ) {
                        BarButton(
                            if (mode == MouseMode.TOUCHPAD) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                            if (mode == MouseMode.TOUCHPAD) "Touchpad mode" else "Direct mode",
                        ) {
                            mode = if (mode == MouseMode.TOUCHPAD) MouseMode.DIRECT else MouseMode.TOUCHPAD
                            remote.mode = mode; remote.invalidate()
                            store.lastMode = mode.name
                            Toast.makeText(
                                context,
                                if (mode == MouseMode.TOUCHPAD) "Touchpad: drag to move the pointer" else "Direct: tap where you want to click",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        BarButton(
                            if (imeOpen) Icons.Rounded.KeyboardHide else Icons.Rounded.Keyboard,
                            "Keyboard", active = imeOpen,
                        ) { if (imeOpen) remote.hideKeyboard() else remote.showKeyboard() }
                        BarButton(Icons.Rounded.FitScreen, "Fit to screen") { remote.fit() }
                        MoreMenu(session, store, context, disconnect)
                        BarButton(Icons.Rounded.Close, "Disconnect") { disconnect() }
                    }
                    Spacer(Modifier.width(4.dp))
                }
                SmallRound(if (barOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "Toolbar") {
                    barOpen = !barOpen
                }
            }

            StatusOverlay(session, disconnect)
        }

        if (imeOpen) ExtraKeys(session)
        if (previewKeyboard) Box(
            Modifier.fillMaxWidth().height(270.dp).background(Color(0xFF2B2C30)),
            contentAlignment = Alignment.Center,
        ) { Text("(your phone's keyboard)", color = C.dim) }
    }
}

@Composable
private fun ScrollBar(session: Session, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val trackH = 240.dp
    val thumbH = 64.dp
    val range = with(density) { (trackH - thumbH).toPx() }
    var thumb by remember { mutableStateOf(range / 2) }   // px from the top of the track
    var dragging by remember { mutableStateOf(false) }
    var acc by remember { mutableStateOf(0f) }
    val step = with(density) { 14.dp.toPx() }
    Box(
        modifier
            .padding(end = 4.dp)
            .width(40.dp).height(trackH)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false; thumb = range / 2; acc = 0f },
                    onDragCancel = { dragging = false; thumb = range / 2; acc = 0f },
                ) { change, dy ->
                    change.consume()
                    thumb = (thumb + dy).coerceIn(0f, range)
                    acc += dy
                    val n = (acc / step).toInt()
                    if (n != 0) { session.scroll(n); acc -= n * step }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Track
        Box(Modifier.fillMaxHeight().width(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x661C1D1F)))
        // Thumb
        Box(
            Modifier.align(Alignment.TopCenter)
                .offset { IntOffset(0, thumb.toInt()) }
                .width(if (dragging) 12.dp else 8.dp).height(thumbH)
                .clip(RoundedCornerShape(6.dp))
                .background(if (dragging) C.accent else Color(0xCCB0B2B8)),
        )
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(42.dp)) {
        Icon(icon, label, tint = if (active) C.accent else C.text, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun SmallRound(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(34.dp).clip(CircleShape).background(Color(0x991C1D1F)),
    ) { Icon(icon, label, tint = C.dim, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun MoreMenu(session: Session, store: PcStore, context: android.content.Context, disconnect: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var confirmShutdown by remember { mutableStateOf(false) }
    if (confirmShutdown) {
        AlertDialog(
            onDismissRequest = { confirmShutdown = false },
            containerColor = C.surface,
            title = { Text("Shut down ${session.pc.name}?", color = C.text) },
            text = { Text("Open apps on the PC will close. You'll need to switch it on again by hand.", color = C.dim) },
            confirmButton = {
                TextButton(onClick = {
                    confirmShutdown = false
                    session.shutDownPc()
                    Toast.makeText(context, "Shutting down ${session.pc.name}", Toast.LENGTH_SHORT).show()
                    // Give the keys time to leave the send queue: closing cuts it off.
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ disconnect() }, 800)
                }) { Text("Shut down", color = C.accent) }
            },
            dismissButton = { TextButton(onClick = { confirmShutdown = false }) { Text("Cancel", color = C.dim) } },
        )
    }
    Box {
        BarButton(Icons.Rounded.MoreVert, "More") { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = C.surface) {
            Text("Picture", color = C.dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            listOf(Session.AUTO to "Auto (fits your connection)", 2 to "Fast (mobile data)", 6 to "Balanced", 9 to "Sharp (home Wi-Fi)").forEach { (q, name) ->
                DropdownMenuItem(
                    text = { Text(name, color = if (session.quality == q) C.accent else C.text) },
                    onClick = { session.quality = q; store.quality = q; open = false },
                )
            }
            DropdownMenuItem(
                text = {
                    Text(if (session.videoWanted) "Smooth video: on" else "Smooth video: off",
                        color = if (session.videoWanted) C.accent else C.text)
                },
                onClick = { session.chooseVideo(!session.videoWanted); open = false },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, tint = C.dim) },
                text = { Text("Send phone clipboard to PC", color = C.text) },
                onClick = {
                    open = false
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (text.isNullOrEmpty()) {
                        Toast.makeText(context, "Phone clipboard is empty", Toast.LENGTH_SHORT).show()
                    } else {
                        session.sendClipboard(text)
                        Toast.makeText(context, "Sent. Paste on the PC with Ctrl+V", Toast.LENGTH_SHORT).show()
                    }
                },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, tint = C.dim) },
                text = { Text("Copy PC clipboard to phone", color = C.text) },
                onClick = {
                    open = false
                    val text = session.clipboard
                    if (text.isNullOrEmpty()) {
                        Toast.makeText(context, "Copy something on the PC first", Toast.LENGTH_SHORT).show()
                    } else {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("PC", text))
                    }
                },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Rounded.PowerSettingsNew, null, tint = C.accent) },
                text = { Text("Shut down PC", color = C.text) },
                onClick = { open = false; confirmShutdown = true },
            )
        }
    }
}

@Composable
private fun StatusOverlay(session: Session, disconnect: () -> Unit) {
    when (val s = session.status) {
        Status.Connected -> {}
        is Status.NeedsTrust -> AlertDialog(
            onDismissRequest = disconnect,
            containerColor = C.surface,
            title = { Text(if (s.firstTime) "New computer" else "Certificate changed", color = C.text) },
            text = {
                Column {
                    Text(
                        if (s.firstTime) "Check that this matches the fingerprint the Linux setup script printed:"
                        else "This computer's certificate is different from last time. Only continue if you re-ran the setup script.",
                        color = C.dim,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(s.fingerprint, color = C.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { session.trust(s.fingerprint) }) { Text("Trust", color = C.accent) } },
            dismissButton = { TextButton(onClick = disconnect) { Text("Cancel", color = C.dim) } },
        )
        else -> Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 360.dp).padding(24.dp).clip(RoundedCornerShape(20.dp)).background(C.surface).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val (title, detail) = when (s) {
                    Status.Connecting -> "Connecting to ${session.pc.name}…" to session.pc.host
                    is Status.Reconnecting -> "Reconnecting…" to s.why
                    is Status.Failed -> "Couldn't connect" to s.why
                    else -> "" to ""
                }
                if (s !is Status.Failed) {
                    CircularProgressIndicator(color = C.accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(14.dp))
                }
                Text(title, color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(detail, color = C.dim, fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = disconnect) { Text("Back", color = C.dim) }
                    if (s is Status.Failed) {
                        Button(
                            onClick = { session.retry() },
                            colors = ButtonDefaults.buttonColors(containerColor = C.accent),
                        ) { Text("Try again") }
                    }
                }
            }
        }
    }
}

// ---------- extra keys row ----------

private sealed interface K {
    data class Key(val label: String, val sym: Int, val repeat: Boolean = false) : K
    data class Modifier(val label: String, val sym: Int) : K
}

private val extraKeys: List<K> = buildList {
    add(K.Key("Esc", Keysyms.ESCAPE))
    add(K.Key("Tab", Keysyms.TAB))
    add(K.Modifier("Ctrl", Keysyms.CTRL))
    add(K.Modifier("Alt", Keysyms.ALT))
    add(K.Modifier("Super", Keysyms.SUPER))
    add(K.Modifier("Shift", Keysyms.SHIFT))
    add(K.Key("←", Keysyms.LEFT, true))
    add(K.Key("↑", Keysyms.UP, true))
    add(K.Key("↓", Keysyms.DOWN, true))
    add(K.Key("→", Keysyms.RIGHT, true))
    add(K.Key("⌫", Keysyms.BACKSPACE, true))
    add(K.Key("Del", Keysyms.DELETE, true))
    add(K.Key("Home", Keysyms.HOME))
    add(K.Key("End", Keysyms.END))
    add(K.Key("PgUp", Keysyms.PAGE_UP, true))
    add(K.Key("PgDn", Keysyms.PAGE_DOWN, true))
    for (n in 1..12) add(K.Key("F$n", Keysyms.f(n)))
    add(K.Key("PrtSc", Keysyms.PRINT))
    add(K.Key("Ins", Keysyms.INSERT))
}

@Composable
private fun ExtraKeys(session: Session) {
    LazyRow(
        Modifier.fillMaxWidth().background(C.bg).padding(vertical = 6.dp),
        contentPadding = PaddingValues(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(extraKeys) { k ->
            when (k) {
                is K.Key -> RepeatKey(k.label) { session.tapKey(k.sym) }
                is K.Modifier -> ModKey(k, session)
            }
        }
    }
}

@Composable
private fun RepeatKey(label: String, onPress: () -> Unit) {
    var down by remember { mutableStateOf(false) }
    Box(
        Modifier
            .height(40.dp).widthIn(min = 46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (down) C.line else C.raised)
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown()
                        down = true
                        onPress()
                        // Hold to repeat (arrows, backspace…)
                        val job = launch {
                            delay(420)
                            while (true) { onPress(); delay(55) }
                        }
                        waitForUpOrCancellation()
                        job.cancel()
                        down = false
                    }
                }
            }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = C.text, fontSize = 14.sp) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModKey(k: K.Modifier, session: Session) {
    val state = when (k.sym) {
        Keysyms.CTRL -> session.ctrl
        Keysyms.ALT -> session.alt
        Keysyms.SHIFT -> session.shift
        else -> session.superKey
    }
    fun set(m: Mod) = when (k.sym) {
        Keysyms.CTRL -> session.ctrl = m
        Keysyms.ALT -> session.alt = m
        Keysyms.SHIFT -> session.shift = m
        else -> session.superKey = m
    }
    Box(
        Modifier
            .height(40.dp).widthIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (state == Mod.LOCKED) C.accent else C.raised)
            .border(1.5.dp, if (state == Mod.ONCE) C.accent else Color.Transparent, RoundedCornerShape(10.dp))
            // Tap: on for the next key. Tap again: locked on. Again: off. Hold: press it on its own.
            .combinedClickable(
                onClick = { set(when (state) { Mod.OFF -> Mod.ONCE; Mod.ONCE -> Mod.LOCKED; Mod.LOCKED -> Mod.OFF }) },
                onLongClick = { set(Mod.OFF); session.tapModifierAlone(k.sym) },
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(k.label, color = C.text, fontSize = 14.sp, fontWeight = if (state != Mod.OFF) FontWeight.SemiBold else FontWeight.Normal) }
}

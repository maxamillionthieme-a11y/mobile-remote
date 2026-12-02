package za.co.maxtmedia.mobileremote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import za.co.maxtmedia.mobileremote.update.Updates

@Composable
fun PcListScreen(store: PcStore, connect: (Pc) -> Unit, scan: () -> Unit) {
    var pcs by remember { mutableStateOf(store.all()) }
    var editing by remember { mutableStateOf<Pc?>(null) }
    var adding by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(C.bg)
            .safeDrawingPadding()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(28.dp))
            Text("Mobile Remote", color = C.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Text("Your Linux desktop, on your phone", color = C.dim, fontSize = 15.sp)
            Spacer(Modifier.height(24.dp))
            UpdateBanner()

            if (pcs.isEmpty()) {
                EmptyState(onScan = scan, onAdd = { adding = true })
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    items(pcs, key = { it.id }) { pc ->
                        PcCard(pc, onOpen = { connect(pc) }, onEdit = { editing = pc })
                    }
                }
            }
        }

        if (pcs.isNotEmpty()) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { adding = true },
                    colors = ButtonDefaults.buttonColors(containerColor = C.raised, contentColor = C.text),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(52.dp),
                ) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Type in")
                }
                Button(
                    onClick = scan,
                    colors = ButtonDefaults.buttonColors(containerColor = C.accent),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(52.dp),
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Scan QR code")
                }
            }
        }
    }

    if (adding || editing != null) {
        EditPcDialog(
            pc = editing,
            onDismiss = { adding = false; editing = null },
            onSave = { store.save(it); pcs = store.all(); adding = false; editing = null },
            onDelete = { store.delete(it.id); pcs = store.all(); editing = null },
        )
    }
}

/** Shows when maxt-apps.vercel.app has a newer version; one tap downloads and installs it. */
@Composable
private fun UpdateBanner() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Updates.check(context.applicationContext) }
    val state by Updates.state.collectAsState()
    var hidden by rememberSaveable { mutableStateOf(false) }
    val s = state
    val release = when (s) {
        is Updates.State.Ready -> s.release
        is Updates.State.Downloading -> s.release
        is Updates.State.Failed -> s.release
        Updates.State.None -> null
    } ?: return
    if (hidden && s !is Updates.State.Downloading) return

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(C.surface)
            .border(1.dp, C.accent, RoundedCornerShape(18.dp))
            .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Update ready · v${release.versionName}", color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            // The release notes are one change per line; show them as a short list.
            val notes = release.notes.lines().map { it.trim().removePrefix("-").trim() }.filter { it.isNotEmpty() }.take(4)
            Text(
                when (s) {
                    is Updates.State.Downloading -> "Downloading… ${(s.progress * 100).toInt()}%"
                    is Updates.State.Failed -> s.message
                    else -> if (notes.isEmpty()) "A new version of Mobile Remote is out." else notes.joinToString("\n") { "• $it" }
                },
                color = C.dim, fontSize = 13.sp, lineHeight = 18.sp,
            )
        }
        if (s !is Updates.State.Downloading) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { Updates.startInstall(context, release) }) {
                Text("Update", color = C.accent, fontWeight = FontWeight.Medium)
            }
            IconButton(onClick = { hidden = true }) { Icon(Icons.Rounded.Close, "Later", tint = C.dim) }
        }
    }
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun EmptyState(onScan: () -> Unit, onAdd: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(C.surface)
            .padding(22.dp)
    ) {
        Text("Connect your computer", color = C.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Text(
            "On the Linux computer, open Mobile Remote from the app launcher. " +
                "It shows a QR code: scan it and you're connected.\n\n" +
                "Both the phone and the computer need Tailscale switched on, so it works from any Wi-Fi.",
            color = C.dim, fontSize = 14.sp, lineHeight = 20.sp,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onScan,
                colors = ButtonDefaults.buttonColors(containerColor = C.accent),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.QrCodeScanner, null)
                Spacer(Modifier.width(8.dp))
                Text("Scan QR code")
            }
            TextButton(onClick = onAdd) { Text("Type it in", color = C.dim) }
        }
    }
}

@Composable
private fun PcCard(pc: Pc, onOpen: () -> Unit, onEdit: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(C.surface)
            .border(1.dp, C.line, RoundedCornerShape(18.dp))
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(C.raised),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Computer, null, tint = C.accent) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(pc.name, color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text("${pc.host}:${pc.port}", color = C.dim, fontSize = 13.sp)
        }
        IconButton(onClick = onEdit) { Icon(Icons.Rounded.Edit, "Edit", tint = C.dim) }
    }
}

@Composable
private fun EditPcDialog(pc: Pc?, onDismiss: () -> Unit, onSave: (Pc) -> Unit, onDelete: (Pc) -> Unit) {
    var name by remember { mutableStateOf(pc?.name ?: "My Linux PC") }
    var host by remember { mutableStateOf(pc?.host ?: "") }
    var port by remember { mutableStateOf((pc?.port ?: 5900).toString()) }
    var user by remember { mutableStateOf(pc?.username ?: "") }
    var pass by remember { mutableStateOf(pc?.password ?: "") }
    val valid = host.isNotBlank() && port.toIntOrNull() in 1..65535

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surface,
        title = { Text(if (pc == null) "Add computer" else "Edit computer", color = C.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Name", name) { name = it }
                Field("Address (Tailscale IP or name)", host, KeyboardType.Uri) { host = it.trim() }
                Field("Port", port, KeyboardType.Number) { port = it.filter(Char::isDigit) }
                Field("Username", user) { user = it.trim() }
                Field("Password", pass, KeyboardType.Password, secret = true) { pass = it }
                if (pc?.fingerprint != null) {
                    Text("Trusted certificate: ${pc.fingerprint.take(23)}…", color = C.dim, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                // A new address means a new computer: forget the old certificate.
                val keepFp = pc?.fingerprint.takeIf { pc?.host == host && pc.port == port.toInt() }
                onSave(
                    (pc ?: Pc(name = "", host = "", username = "", password = "")).copy(
                        name = name.ifBlank { host }, host = host, port = port.toInt(),
                        username = user, password = pass, fingerprint = keepFp,
                    )
                )
            }) { Text("Save", color = if (valid) C.accent else C.dim) }
        },
        dismissButton = {
            Row {
                if (pc != null) TextButton(onClick = { onDelete(pc) }) { Text("Delete", color = C.danger) }
                TextButton(onClick = onDismiss) { Text("Cancel", color = C.dim) }
            }
        },
    )
}

@Composable
private fun Field(
    label: String, value: String, type: KeyboardType = KeyboardType.Text, secret: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = C.accent, unfocusedBorderColor = C.line,
            focusedLabelColor = C.accent, unfocusedLabelColor = C.dim, cursorColor = C.accent,
            focusedTextColor = C.text, unfocusedTextColor = C.text,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

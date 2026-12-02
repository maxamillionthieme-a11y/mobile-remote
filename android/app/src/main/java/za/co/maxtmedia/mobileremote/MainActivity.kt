package za.co.maxtmedia.mobileremote

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

// Max's palette: one charcoal tone in three steps, off-white text, one orange accent.
object C {
    val bg = Color(0xFF1C1D1F)
    val surface = Color(0xFF26272A)
    val raised = Color(0xFF313236)
    val line = Color(0xFF3C3D42)
    val text = Color(0xFFEDEBE6)
    val dim = Color(0xFF9C9A95)
    val accent = Color(0xFFE8590C)
    val danger = Color(0xFFE5484D)
}

class MainActivity : ComponentActivity() {
    private var session: Session? = null
    private var live by mutableStateOf<Session?>(null)
    private lateinit var store: PcStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        store = PcStore(this)

        setContent {
            AppTheme {
                App(store = store, live = live, connect = ::connect, disconnect = ::disconnect, scan = ::scan)
            }
        }
        if (savedInstanceState == null) pair(intent?.dataString)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pair(intent.dataString)
    }

    private fun connect(pc: Pc) {
        session?.stop()
        val s = Session(pc, store, store.quality).also { it.start() }
        session = s
        live = s
    }

    private fun disconnect() {
        session?.stop()
        session = null
        live = null
    }

    /** A QR code / pairing link: save the computer and connect to it straight away. */
    private fun pair(link: String?): Boolean {
        val pc = Pairing.parse(link) ?: return false
        connect(Pairing.save(store, pc))
        return true
    }

    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code ->
                if (!pair(code.rawValue)) {
                    toast("That isn't a Mobile Remote code. On the computer, open Mobile Remote from the app launcher.")
                }
            }
            .addOnFailureListener { toast("Couldn't open the scanner: ${it.message}") }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        if (isFinishing) session?.stop()
        super.onDestroy()
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = C.accent, onPrimary = C.text,
        background = C.bg, onBackground = C.text,
        surface = C.surface, onSurface = C.text,
        surfaceVariant = C.raised, onSurfaceVariant = C.dim,
        surfaceContainerHigh = C.surface, outline = C.line, error = C.danger,
    ),
    content = content,
)

@Composable
fun App(store: PcStore, live: Session?, connect: (Pc) -> Unit, disconnect: () -> Unit, scan: () -> Unit) {
    if (live == null) {
        PcListScreen(store, connect, scan)
    } else {
        BackHandler { disconnect() }
        RemoteScreen(live, store, disconnect)
    }
}

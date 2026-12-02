package za.co.maxtmedia.mobileremote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Draws the app's screens on the computer and saves them as pictures in app/build/screens,
 * to check the layout without a phone. Run with: gradlew testDebugUnitTest --tests "*ScreenCheck*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenCheck {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val store get() = PcStore(compose.activity)

    private fun desktop(): Bitmap =
        javaClass.classLoader!!.getResourceAsStream("desktop.png").use { BitmapFactory.decodeStream(it) }
            .copy(Bitmap.Config.ARGB_8888, true)

    private fun session(status: Status, picture: Bitmap? = desktop()) =
        Session(Pc(name = "Home PC", host = "100.101.102.103", username = "alex", password = "x"), store, 6)
            .also { it.preview(picture, status) }

    private fun draw(name: String, screen: @Composable () -> Unit) {
        compose.setContent { AppTheme { screen() } }
        repeat(10) { compose.waitForIdle(); ShadowLooper.idleMainLooper(); Thread.sleep(50) }
        val root = compose.activity.findViewById<ViewGroup>(android.R.id.content)
        val m = compose.activity.resources.displayMetrics
        root.measure(
            MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, m.widthPixels, m.heightPixels)
        val bitmap = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val file = File(File("build/screens").apply { mkdirs() }, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Saved ${file.absolutePath}")
    }

    @Test fun listEmpty() = draw("1-list-empty") { PcListScreen(store, {}, {}) }

    @Test fun listSaved() {
        store.save(Pc(name = "Home PC", host = "100.101.102.103", username = "alex", password = "x"))
        store.save(Pc(name = "Studio laptop", host = "studio-laptop", username = "alex", password = "x"))
        draw("2-list-saved") { PcListScreen(store, {}, {}) }
    }

    @Test fun remotePortrait() = draw("3-remote-portrait") { RemoteScreen(session(Status.Connected), store, {}) }

    @Test fun remoteKeyboard() = draw("4-remote-keyboard") {
        RemoteScreen(session(Status.Connected), store, {}, previewKeyboard = true)
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    fun remoteLandscape() = draw("5-remote-landscape") { RemoteScreen(session(Status.Connected), store, {}) }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    fun remoteLandscapeKeyboard() = draw("6-remote-landscape-keyboard") {
        RemoteScreen(session(Status.Connected), store, {}, previewKeyboard = true)
    }

    @Test fun connecting() = draw("7-connecting") {
        RemoteScreen(session(Status.Reconnecting("Computer isn't answering. Is the Linux side running?")), store, {})
    }

    @Test fun trust() = draw("8-trust") {
        RemoteScreen(
            session(Status.NeedsTrust("3F:A2:9C:11:D4:7B:E0:52:8A:6C:19:F3:BB:04:7E:C1:5D:92:A8:33:6F:E7:0B:C4:21:9D:58:AE:13:F6:4C:87", true), null),
            store, {},
        )
    }
}

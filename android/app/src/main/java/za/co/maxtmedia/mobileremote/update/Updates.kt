package za.co.maxtmedia.mobileremote.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates. The download page publishes version.json next to the APK (release.sh
 * writes both); the app checks it on start and can fetch and install the new APK itself.
 */
object Updates {

    private const val VERSION_URL = "https://maxt-apps.vercel.app/mobile-remote/version.json"

    data class Release(val versionCode: Long, val versionName: String, val apkUrl: String, val sizeBytes: Long, val notes: String)

    sealed interface State {
        data object None : State
        data class Ready(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class Failed(val release: Release, val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state.asStateFlow()

    private var checked = false

    /** Once per app start. Quietly does nothing when offline or the page can't be reached. */
    suspend fun check(context: Context) {
        if (checked) return
        checked = true
        val release = withContext(Dispatchers.IO) {
            try {
                val json = JSONObject(fetchText(VERSION_URL))
                Release(
                    versionCode = json.getLong("versionCode"),
                    versionName = json.getString("versionName"),
                    apkUrl = json.getString("apk"),
                    sizeBytes = json.optLong("size"),
                    notes = json.optString("notes"),
                )
            } catch (e: Exception) {
                null
            }
        } ?: return
        if (release.versionCode > installedVersion(context) && _state.value == State.None) {
            _state.value = State.Ready(release)
        }
    }

    // Outlives the screen, so connecting to a PC mid-download doesn't cancel it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun startInstall(context: Context, release: Release) {
        if (_state.value is State.Downloading) return
        scope.launch { install(context.applicationContext, release) }
    }

    private suspend fun install(context: Context, release: Release) {
        _state.value = State.Downloading(release, 0f)
        val apk = try {
            withContext(Dispatchers.IO) { download(context, release) }
        } catch (e: Exception) {
            _state.value = State.Failed(release, "Couldn't download it. Check your connection and try again.")
            return
        }
        // Only hand it to Android if it really is this app, at the promised version.
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
        if (info?.packageName != context.packageName || info.longVersionCode < release.versionCode) {
            _state.value = State.Failed(release, "That download didn't look right. Try again.")
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            _state.value = State.Ready(release) // Stays until the new version replaces this one.
        } catch (e: Exception) {
            _state.value = State.Failed(release, "Android wouldn't open the installer.")
        }
    }

    private fun download(context: Context, release: Release): File {
        val dir = File(context.cacheDir, "updates").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }
        }
        val out = File(dir, "MobileRemote-${release.versionName}.apk")
        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt() else 0
                        if (percent != shown) {
                            shown = percent
                            _state.value = State.Downloading(release, percent / 100f)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return out
    }

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            useCaches = false
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) error("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun installedVersion(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
}

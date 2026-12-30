package za.co.maxtmedia.mobileremote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A saved computer. */
data class Pc(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 5900,
    val username: String,
    val password: String,
    /** Certificate fingerprint we said yes to the first time. */
    val fingerprint: String? = null,
)

/** Saved computers, kept in the app's private storage. */
class PcStore(context: Context) {
    private val prefs = context.getSharedPreferences("pcs", Context.MODE_PRIVATE)

    fun all(): List<Pc> {
        val arr = JSONArray(prefs.getString("list", "[]"))
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Pc(
                id = o.getString("id"),
                name = o.getString("name"),
                host = o.getString("host"),
                port = o.optInt("port", 5900),
                username = o.optString("username"),
                password = o.optString("password"),
                fingerprint = o.optString("fingerprint").ifEmpty { null },
            )
        }
    }

    fun get(id: String): Pc? = all().firstOrNull { it.id == id }

    fun save(pc: Pc) {
        val list = all().toMutableList()
        val i = list.indexOfFirst { it.id == pc.id }
        if (i >= 0) list[i] = pc else list.add(pc)
        write(list)
    }

    fun delete(id: String) = write(all().filterNot { it.id == id })

    private fun write(list: List<Pc>) {
        val arr = JSONArray()
        list.forEach { pc ->
            arr.put(JSONObject().apply {
                put("id", pc.id); put("name", pc.name); put("host", pc.host); put("port", pc.port)
                put("username", pc.username); put("password", pc.password)
                put("fingerprint", pc.fingerprint ?: "")
            })
        }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    var lastMode: String
        get() = prefs.getString("mode", "TOUCHPAD")!!
        set(v) = prefs.edit().putString("mode", v).apply()

    /** Use video when the computer offers it. Off = always the picture mode. */
    var video: Boolean
        get() = prefs.getBoolean("video", true)
        set(v) = prefs.edit().putBoolean("video", v).apply()

    var quality: Int
        get() = prefs.getInt("quality", 6)
        set(v) = prefs.edit().putInt("quality", v).apply()
}

package za.co.maxtmedia.mobileremote

import android.net.Uri

/**
 * The link inside the QR code that `mobileremote qr` shows on the computer:
 *   mobileremote://pair?n=NAME&h=HOST&p=PORT&u=USER&w=PASSWORD&f=FINGERPRINT(hex, no colons)
 * The phone's camera app opens it in Mobile Remote, or the app's own Scan button reads it.
 */
object Pairing {
    /** The computer the link describes, or null if it isn't a Mobile Remote link. */
    fun parse(text: String?): Pc? {
        val uri = runCatching { Uri.parse(text?.trim() ?: return null) }.getOrNull() ?: return null
        if (uri.scheme != "mobileremote" || uri.host != "pair") return null
        val host = uri.getQueryParameter("h")?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.getQueryParameter("p")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 5900
        val fp = uri.getQueryParameter("f")
            ?.uppercase()
            ?.takeIf { it.length == 64 && it.all { c -> c in "0123456789ABCDEF" } }
            ?.chunked(2)?.joinToString(":")
        return Pc(
            name = uri.getQueryParameter("n")?.takeIf { it.isNotBlank() } ?: host,
            host = host,
            port = port,
            username = uri.getQueryParameter("u") ?: "",
            password = uri.getQueryParameter("w") ?: "",
            fingerprint = fp,
        )
    }

    /** Saves [pc], updating the saved computer with the same address instead of adding a second one. */
    fun save(store: PcStore, pc: Pc): Pc {
        val old = store.all().firstOrNull { it.host == pc.host && it.port == pc.port }
        val merged = if (old == null) pc else pc.copy(id = old.id, name = old.name)
        store.save(merged)
        return merged
    }
}

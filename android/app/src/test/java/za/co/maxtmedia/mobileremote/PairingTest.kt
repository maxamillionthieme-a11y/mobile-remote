package za.co.maxtmedia.mobileremote

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import za.co.maxtmedia.mobileremote.rfb.RfbClient

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairingTest {
    private val fp = "B92F4C5B0371CE6F9ABC847A3BB6ECA9BE23DFAFD001C3728BBACC43CCECC040"

    @Test
    fun readsTheLinkFromTheComputer() {
        val pc = Pairing.parse("mobileremote://pair?n=desktop&h=100.101.102.103&p=5900&u=alex&w=a%2Bb%26c&f=$fp")!!
        assertEquals("desktop", pc.name)
        assertEquals("100.101.102.103", pc.host)
        assertEquals(5900, pc.port)
        assertEquals("alex", pc.username)
        assertEquals("a+b&c", pc.password)
        assertEquals(fp.chunked(2).joinToString(":"), pc.fingerprint)
    }

    @Test
    fun ignoresOtherCodes() {
        assertNull(Pairing.parse("https://example.com"))
        assertNull(Pairing.parse("mobileremote://pair?n=x"))
        assertNull(Pairing.parse(null))
        // A broken fingerprint is dropped, so the app asks about the certificate instead of trusting it.
        assertNull(Pairing.parse("mobileremote://pair?h=1.2.3.4&f=1234")!!.fingerprint)
    }

    @Test
    fun scanningAgainUpdatesTheSameComputer() {
        val store = PcStore(ApplicationProvider.getApplicationContext())
        val first = Pairing.save(store, Pairing.parse("mobileremote://pair?n=a&h=1.2.3.4&u=alex&w=old")!!)
        val again = Pairing.save(store, Pairing.parse("mobileremote://pair?n=b&h=1.2.3.4&u=alex&w=new")!!)
        assertEquals(first.id, again.id)
        assertEquals(1, store.all().size)
        assertEquals("new", store.all()[0].password)
    }

    /** The real link from `mobileremote pair-url`, used to log in to the real wayvnc. Set MR_PAIR_URL to run. */
    @Test
    fun realLinkLogsIn() {
        val link = System.getenv("MR_PAIR_URL")
        org.junit.Assume.assumeTrue("MR_PAIR_URL not set", !link.isNullOrEmpty())
        val pc = Pairing.parse(link)!!
        val client = RfbClient(pc.host, pc.port, pc.username, pc.password, pc.fingerprint,
            { _, _, _, _, _, _ -> }, object : RfbClient.Listener {
                override fun onResize(width: Int, height: Int) {}
                override fun onFrame(x: Int, y: Int, w: Int, h: Int) {}
            })
        client.connect()
        println("Logged in to '${client.desktopName}' from the QR link, ${client.framebuffer.width}x${client.framebuffer.height}")
        client.close()
    }

    /**
     * Sends the shutdown combo to the real PC. Only runs with MR_SHUTDOWN_TEST=1 as well as MR_PAIR_URL,
     * because once the PC's binding is live this really does shut it down.
     */
    @Test
    fun shutdownComboReachesPc() {
        val link = System.getenv("MR_PAIR_URL")
        org.junit.Assume.assumeTrue("MR_SHUTDOWN_TEST not set", System.getenv("MR_SHUTDOWN_TEST") == "1" && !link.isNullOrEmpty())
        val pc = Pairing.parse(link)!!
        val client = RfbClient(pc.host, pc.port, pc.username, pc.password, pc.fingerprint,
            { _, _, _, _, _, _ -> }, object : RfbClient.Listener {
                override fun onResize(width: Int, height: Int) {}
                override fun onFrame(x: Int, y: Int, w: Int, h: Int) {}
            })
        client.connect()
        Session.sendShutdownCombo(client)
        Thread.sleep(1000)
        client.close()
    }
}

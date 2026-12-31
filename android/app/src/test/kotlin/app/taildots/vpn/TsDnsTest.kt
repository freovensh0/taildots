package app.taildots.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TsDnsTest {
    private val official = "https://controlplane.tailscale.com"
    private fun res(addr: String, tailnet: Boolean = false, exit: Boolean = false) =
        """{"addr":"$addr","tailnet":$tailnet,"bootstrap":[],"useWithExitNode":$exit}"""
    private fun route(domain: String, vararg resolvers: String) =
        """{"domain":"$domain","resolvers":[${resolvers.joinToString(",")}]}"""
    private fun report(vararg routes: String, control: String = official, user: String = "userid:42", suffix: String = "tail1234.ts.net", tailnet: String = "example.com") =
        """{"available":true,"controlURL":"$control","tailnet":"$tailnet","selfUser":"$user","magicDNS":true,"magicDNSSuffix":"$suffix","routes":[${routes.joinToString(",")}],"searchDomains":["corp.example"]}"""

    @Test
    fun parseKeepsRoutesResolversOrderAndAvailability() {
        assertNull(TsDns.parse(null))
        assertNull(TsDns.parse(""))
        assertNull(TsDns.parse("""{"available":false}"""))
        assertNull(TsDns.parse("{"))
        assertEquals(emptyList<TailnetDnsRoute>(), TsDns.parse("""{"available":true,"controlURL":"$official","routes":[]}""")!!.routes)
        val parsed = TsDns.parse(report(route("Corp.Example.", res("100.64.0.2:53", true, exit = true), res("192.0.2.53")), route("a.test", res("192.0.2.1"))))!!
        assertEquals(official, parsed.controlUrl)
        assertEquals("tail1234.ts.net", parsed.magicDns)
        assertEquals(listOf("a.test", "corp.example"), parsed.routes.map { it.names })
        val corp = parsed.routes.first { it.names == "corp.example" }
        assertEquals(listOf("100.64.0.2:53", "192.0.2.53"), corp.servers)
        assertTrue(corp.tailnet)
        assertTrue(corp.useWithExitNode)
        assertTrue(corp.applies)
        assertEquals(emptyList<TailnetDnsRoute>(), TsDns.parse(report())!!.routes)
    }

    @Test
    fun damagedResolversStayUnusableAndReverseRoutesAreSeparated() {
        val parsed = TsDns.parse(report(route("m.test", res(""), res("100.64.0.3", true)), route("long.test", res("1".repeat(300))), route("10.in-addr.arpa"), route("168.192.in-addr.arpa", res("100.64.0.53", true))))!!
        assertEquals(listOf("long.test", "m.test", "168.192.in-addr.arpa"), parsed.routes.map { it.names })
        assertEquals(listOf("", "100.64.0.3"), parsed.routes.first { it.names == "m.test" }.servers)
        assertEquals(listOf(""), parsed.routes.first { it.names == "long.test" }.servers)
        assertFalse(parsed.routes.first { it.names == "168.192.in-addr.arpa" }.applies)
    }

    @Test
    fun magicDnsRootAndRefusedNamesAreListedButNotApplied() {
        val parsed = TsDns.parse(report(route("tail1234.ts.net", res("192.0.2.4")), route("localhost", res("192.0.2.1")), route(".", res("192.0.2.1")), route("home.arpa", res("192.0.2.1"))))!!
        assertEquals(listOf(".", "home.arpa", "localhost", "tail1234.ts.net"), parsed.routes.map { it.names })
        assertFalse(parsed.routes.first { it.names == "." }.applies)
        assertFalse(parsed.routes.first { it.names == "localhost" }.applies)
        assertFalse(parsed.routes.first { it.names == "tail1234.ts.net" }.applies)
        assertTrue(parsed.routes.first { it.names == "home.arpa" }.applies)
    }

    @Test
    fun publishRespectsServerMatchConfirmationAndLostSignIn() {
        val setup = VpnSetup.fresh()
        val parsed = TsDns.parse(report(route("corp.example", res("192.0.2.53"))))!!
        val stored = TsDns.publish(setup, parsed, "running", live = true)
        assertEquals(parsed, stored.tailnetDnsCopy)
        assertEquals(stored, TsDns.publish(stored, parsed, "running", live = true))
        assertEquals(setup, TsDns.publish(setup, parsed, "running", live = false))
        assertEquals(setup, TsDns.publish(setup, parsed, "running", live = true, configuredControl = "https://hs.example/base"))
        val doubt = TsDns.publish(stored, null, "needs_login", live = true, lost = true)
        assertFalse(doubt.tailnetDnsCopy!!.confirmed)
        assertTrue(DnsRules.effective(doubt, true).all { it.server.isEmpty() })
        val reconfirmed = TsDns.publish(doubt, parsed, "running", live = true)
        assertTrue(reconfirmed.tailnetDnsCopy!!.confirmed)
        val changed = TsDns.publish(reconfirmed, parsed, "running", live = true, configuredControl = "https://other.example")
        assertNull(changed.tailnetDnsCopy)
    }
}

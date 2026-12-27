package app.taildots.vpn

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OwnVpnParsersTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 3).toByte() })
    private val otherKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 11 + 5).toByte() })

    private fun wg(
        allowed: String = "0.0.0.0/0",
        extraInterface: String = "",
        extraPeer: String = "",
        privateKey: String = key,
        publicKey: String = otherKey,
        endpoint: String = "vpn.example.net:51820",
    ): String = buildString {
        append("[Interface]\nPrivateKey = $privateKey\nAddress = 10.0.0.2\n")
        if (extraInterface.isNotBlank()) append(extraInterface).append('\n')
        append("[Peer]\nPublicKey = $publicKey\nEndpoint = $endpoint\nAllowedIPs = $allowed\n")
        if (extraPeer.isNotBlank()) append(extraPeer).append('\n')
    }

    private fun rejects(why: String, block: () -> Unit) {
        try {
            block()
        } catch (error: IllegalArgumentException) {
            assertTrue("'${error.message}' should mention '$why'", error.message.orEmpty().contains(why, ignoreCase = true))
            return
        }
        fail("expected rejection mentioning '$why'")
    }

    @Test
    fun wireGuardAcceptsFullTunnelSplitHalvesDefaultsAndBom() {
        val full = WgConf.parse("\uFEFF" + wg(extraInterface = "DNS = 1.1.1.1, 2001:db8::1\nMTU = 9000"), "Home")
        assertEquals("Home", full.name)
        assertEquals(listOf("10.0.0.2/32"), full.address)
        assertEquals(listOf("1.1.1.1"), full.dns)
        assertEquals(1500, full.mtu)
        assertEquals(25, full.keepalive ?: 25)
        WgConf.requireFullTunnel(full)

        val halves = WgConf.parse(wg(allowed = "0.0.0.0/1, 128.0.0.0/1"), "Split")
        WgConf.requireFullTunnel(halves)

        val keepalive = WgConf.parse(
            wg(
                extraInterface = "MTU = 100\nDNS = 9.9.9.9",
                extraPeer = "PresharedKey = $key\nPersistentKeepalive = 40",
            ),
            "Keep",
        )
        assertEquals(1280, keepalive.mtu)
        assertEquals(key, keepalive.presharedKey)
        assertEquals(40, keepalive.keepalive)
        val off = WgConf.parse(wg(extraPeer = "PersistentKeepalive = off"), "Off")
        assertEquals(0, off.keepalive)
        val defaultMtu = WgConf.parse(wg(), "Default")
        assertEquals(1420, defaultMtu.mtu)
    }

    @Test
    fun wireGuardRejectsInvalidConfigsWithoutEchoingKeys() {
        rejects("exactly one [Peer]") { WgConf.parse(wg(extraPeer = "[Peer]\nPublicKey = $key\nEndpoint = a.example:1\nAllowedIPs = 0.0.0.0/0"), "x") }
        rejects("exactly one [Peer]") { WgConf.parse("[Interface]\nPrivateKey = $key\nAddress = 10.0.0.2\n", "x") }
        rejects("AmneziaWG") { WgConf.parse(wg(extraInterface = "Jc = 4"), "x") }
        rejects("PrivateKey") {
            try {
                WgConf.parse(wg(privateKey = "short"), "x")
            } catch (error: IllegalArgumentException) {
                assertFalse(error.message.orEmpty().contains("short"))
                throw error
            }
        }
        rejects("PublicKey") { WgConf.parse(wg(publicKey = "A".repeat(44)), "x") }
        rejects("Endpoint") { WgConf.parse(wg(endpoint = "vpn.example.net"), "x") }
        rejects("Endpoint") { WgConf.parse(wg(endpoint = "vpn.example.net:70000"), "x") }
        rejects("host") { WgConf.parse(wg(endpoint = "bad host:51820"), "x") }
        rejects("IPv4 address") { WgConf.parse("[Interface]\nPrivateKey = $key\nAddress = 2001:db8::2\n[Peer]\nPublicKey = $otherKey\nEndpoint = vpn.example.net:1\nAllowedIPs = 0.0.0.0/0\n", "x") }
        rejects("AllowedIPs") { WgConf.parse(wg(allowed = "2001:db8::/32"), "x") }
        rejects("Invalid AllowedIPs") { WgConf.parse(wg(allowed = "10.0.0.0/33"), "x") }
        rejects("MTU") { WgConf.parse(wg(extraInterface = "MTU = big"), "x") }
        rejects("PersistentKeepalive") { WgConf.parse(wg(extraPeer = "PersistentKeepalive = 99999"), "x") }
        rejects("too large") { WgConf.parse(wg() + "#".repeat(17_000), "x") }
        val partial = WgConf.parse(wg(allowed = "10.0.0.0/8"), "x")
        rejects("doesn't cover every IPv4 address") {
            try {
                WgConf.requireFullTunnel(partial)
            } catch (error: IllegalArgumentException) {
                assertFalse(error.message.orEmpty().contains("10.0.0.0/8"))
                throw error
            }
        }
        val ipv6Endpoint = WgConf.parse(wg(endpoint = "[2001:db8::1]:51820"), "v6")
        assertEquals("2001:db8::1" to "51820", WgConf.splitEndpoint(ipv6Endpoint.endpoint))
    }

    private val certPem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"

    private fun ovpn(
        extra: String = "",
        ca: String = "<ca>\n$certPem\n</ca>",
        login: String = "auth-user-pass",
    ): String = buildString {
        append("client\ndev tun\nproto udp\nremote vpn.example.net 1194\n")
        if (login.isNotBlank()) append(login).append('\n')
        append("remote-cert-tls server\ncipher AES-256-GCM\nauth SHA256\n")
        if (ca.isNotBlank()) append(ca).append('\n')
        if (extra.isNotBlank()) append(extra).append('\n')
    }

    @Test
    fun openVpnAcceptsClientProfilesMultipleRemotesInlineLoginAndPullsIgnoredRoutes() {
        val profile = Manual.parseOvpn(
            ovpn(
                extra = "remote vpn2.example.net 443 tcp\nremote-random\n<peer-fingerprint>\n${"ab".repeat(32)}\n</peer-fingerprint>\npull-filter ignore \"route-gateway\"",
                login = "auth-user-pass",
            ),
            "Work",
            "alice",
            "secret-pass",
        )
        assertEquals("Work", profile.name)
        assertNull(Manual.weakness(profile))
        val endpoint = Manual.ovpnEndpoint("ovpn-test", profile)
        assertEquals("openvpn-client", endpoint["type"].toString().trim('"'))
        assertTrue(endpoint.toString().contains("vpn2.example.net"))
        assertTrue(endpoint.toString().contains("remote_random"))
        assertTrue(endpoint.toString().contains("alice"))
        assertTrue(endpoint.toString().contains("secret-pass"))
        assertTrue(endpoint.toString().contains("route_no_pull"))

        val inline = ovpn(login = "<auth-user-pass>\n inline-user \ninline-pass \n</auth-user-pass>")
        val inlineProfile = Manual.parseOvpn(inline, "Inline", "", "")
        assertTrue(Manual.ovpnEndpoint("t", inlineProfile).toString().contains("inline-user"))
        val typed = Manual.parseOvpn(inline, "Typed", "typed-user", "typed-pass")
        val typedJson = Manual.ovpnEndpoint("t", typed).toString()
        assertTrue(typedJson.contains("typed-user"))
        assertFalse(typedJson.contains("inline-user"))

        val certOnly = Manual.parseOvpn(ovpn(login = ""), "Cert", "", "")
        assertNull(Manual.weakness(certOnly))
        assertFalse(Manual.ovpnEndpoint("t", certOnly).toString().contains("username"))
    }

    @Test
    fun openVpnRejectsUnsupportedFeaturesFilesMalformedBlocksAndMissingCredentials() {
        rejects("username and password") { Manual.parseOvpn(ovpn(), "x", "", "") }
        rejects("username and password") { Manual.parseOvpn(ovpn(), "x", "u", "") }
        rejects("too large") { Manual.parseOvpn(ovpn() + "#".repeat(300_000), "x", "u", "p") }
        rejects("client profile") { Manual.parseOvpn(ovpn().replace("client\n", "server\n"), "x", "u", "p") }
        rejects("tun") { Manual.parseOvpn(ovpn().replace("dev tun", "dev tap"), "x", "u", "p") }
        rejects("key-method") { Manual.parseOvpn(ovpn(extra = "key-method 1"), "x", "u", "p") }
        rejects("no 'remote'") { Manual.parseOvpn(ovpn().replace("remote vpn.example.net 1194\n", ""), "x", "u", "p") }
        rejects("PKCS#12") { Manual.parseOvpn(ovpn(extra = "pkcs12 client.p12"), "x", "u", "p") }
        rejects("Static-key") { Manual.parseOvpn(ovpn(extra = "secret static.key"), "x", "u", "p") }
        rejects("HTTP proxy") { Manual.parseOvpn(ovpn(extra = "http-proxy 10.0.0.1 8080"), "x", "u", "p") }
        rejects("SOCKS proxy") { Manual.parseOvpn(ovpn(extra = "socks-proxy 127.0.0.1 1080"), "x", "u", "p") }
        rejects("plugins") { Manual.parseOvpn(ovpn(extra = "plugin foo.so"), "x", "u", "p") }
        rejects("crl-verify") { Manual.parseOvpn(ovpn(extra = "crl-verify crl.pem"), "x", "u", "p") }
        rejects("2FA") { Manual.parseOvpn(ovpn(extra = "static-challenge \"Code\" 1"), "x", "u", "p") }
        rejects("auth-user-pass-verify") { Manual.parseOvpn(ovpn(extra = "auth-user-pass-verify check.sh via-env"), "x", "u", "p") }
        rejects("Static tunnel") { Manual.parseOvpn(ovpn(extra = "ifconfig 10.0.0.2 255.255.255.0"), "x", "u", "p") }
        rejects("<connection>") { Manual.parseOvpn(ovpn(extra = "<connection>\nremote x\n</connection>"), "x", "u", "p") }
        rejects("Encrypted private keys") { Manual.parseOvpn(ovpn(extra = "askpass"), "x", "u", "p") }
        rejects("capath") { Manual.parseOvpn(ovpn(extra = "capath /etc/ssl"), "x", "u", "p") }
        rejects("Windows certificate store") { Manual.parseOvpn(ovpn(extra = "cryptoapicert SUBJ:x"), "x", "u", "p") }
        rejects("Management") { Manual.parseOvpn(ovpn(extra = "management 127.0.0.1 7505"), "x", "u", "p") }
        rejects("tls-ciphersuites") { Manual.parseOvpn(ovpn(extra = "tls-ciphersuites TLS_AES_256_GCM_SHA384"), "x", "u", "p") }
        rejects("file path") { Manual.parseOvpn(ovpn(ca = "") + "ca ca.crt\n", "x", "u", "p") }
        rejects("file path") { Manual.parseOvpn(ovpn(extra = "cert client.crt"), "x", "u", "p") }
        rejects("file path") { Manual.parseOvpn(ovpn(extra = "key client.key"), "x", "u", "p") }
        rejects("file path") { Manual.parseOvpn(ovpn(extra = "tls-auth ta.key"), "x", "u", "p") }
        rejects("needs an inline <ca>") { Manual.parseOvpn(ovpn(ca = ""), "x", "u", "p") }
        rejects("Encrypted private keys") {
            Manual.parseOvpn(
                ovpn(extra = "<cert>\n$certPem\n</cert>\n<key>\n-----BEGIN RSA PRIVATE KEY-----\nProc-Type: 4,ENCRYPTED\nAA==\n-----END RSA PRIVATE KEY-----\n</key>"),
                "x", "u", "p",
            )
        }
        rejects("malformed") { Manual.parseOvpn(ovpn(extra = "<cert>\nnot a pem\n</cert>\n<key>\nnot a pem\n</key>"), "x", "u", "p") }
        rejects("both <cert> and <key>") { Manual.parseOvpn(ovpn(extra = "<cert>\n$certPem\n</cert>"), "x", "u", "p") }
        rejects("only one of tls-auth") {
            Manual.parseOvpn(ovpn(extra = "<tls-auth>\n$certPem\n</tls-auth>\n<tls-crypt>\n$certPem\n</tls-crypt>"), "x", "u", "p")
        }
        rejects("Unsupported OpenVPN option at line") { Manual.parseOvpn(ovpn(extra = "frobnicate 1"), "x", "u", "p") }
        rejects("Unterminated") { Manual.parseOvpn(ovpn(extra = "<ca>\nxx"), "x", "u", "p") }
        rejects("username and password") { Manual.parseOvpn(ovpn(login = "<auth-user-pass>\nalice\n</auth-user-pass>"), "x", "", "") }
        rejects("Unsupported auth digest") { Manual.parseOvpn(ovpn().replace("SHA256", "MD5"), "x", "u", "p") }
        rejects("Unsupported cipher") { Manual.parseOvpn(ovpn().replace("AES-256-GCM", "BF-CBC"), "x", "u", "p") }
        rejects("tls-cipher") { Manual.parseOvpn(ovpn(extra = "tls-cipher DEFAULT"), "x", "u", "p") }
        rejects("fragment only works over UDP") { Manual.parseOvpn(ovpn(extra = "proto tcp\nfragment 1200"), "x", "u", "p") }
    }

    @Test
    fun openVpnFlagsWeakProfilesWithReasons() {
        val base = ovpn()
        for ((extra, says) in listOf(
            "tls-version-min 1.0" to "TLS 1.0",
            "tls-cipher AES128-SHA:DES-CBC3-SHA" to "3DES",
            "tls-cert-profile insecure" to "certificates",
        )) {
            val weak = Manual.weakness(Manual.parseOvpn(base + "\n" + extra, "x", "u", "p"))
            assertNotNull(extra, weak)
            assertTrue(extra, weak!!.contains(says))
        }
        val noCheck = base.replace("remote-cert-tls server\n", "")
        assertTrue(Manual.weakness(Manual.parseOvpn(noCheck, "x", "u", "p"))!!.contains("right server"))
        assertNull(Manual.weakness(Manual.parseOvpn(base + "\ntls-version-min 1.2", "x", "u", "p")))
    }

    private val ssUserinfo = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("aes-256-gcm:pass-word".toByteArray())

    @Test
    fun shadowsocksParsesLinksLegacyManualPluginsAndWeakness() {
        val sip = Manual.parseSs("ss://$ssUserinfo@ss.example.net:8388/?plugin=v2ray-plugin%3Btls%3Bhost%3Da.example#Outline%20NL")
        assertEquals("Outline NL", sip.name)
        assertEquals("ss.example.net", sip.server)
        assertEquals(8388, sip.port)
        assertEquals("aes-256-gcm", sip.method)
        assertEquals("pass-word", sip.password)
        assertEquals("v2ray-plugin", sip.plugin)
        assertEquals("tls;host=a.example", sip.pluginOpts)
        assertNull(Manual.weakness(sip))
        assertNotNull(Manual.weakness(Manual.parseSs("ss://aes-256-cfb:pw@h.example:1#x")))

        val plain = Manual.parseSs("ss://2022-blake3-aes-128-gcm:p%40ss@[2001:db8::1]:443#IPv6")
        assertEquals("2001:db8::1", plain.server)
        assertEquals("p@ss", plain.password)
        assertEquals("IPv6", plain.name)

        val legacyBody = Base64.getEncoder().encodeToString("aes-256-gcm:legacy@h.example:8388".toByteArray())
        val legacy = Manual.parseSs("ss://$legacyBody#Legacy%20box")
        assertEquals("Legacy box", legacy.name)
        assertEquals("h.example", legacy.server)
        assertEquals(8388, legacy.port)

        val obfs = Manual.parseSs("ss://$ssUserinfo@h.example:1/?plugin=simple-obfs%3Bobfs%3Dhttp")
        assertEquals("obfs-local", obfs.plugin)
        assertEquals("obfs=http", obfs.pluginOpts)
        assertEquals("obfs-local", Manual.checkedSs(obfs).plugin)
        assertEquals("ss.example.net", Manual.parseSs("ss://$ssUserinfo@ss.example.net:8388").name)

        val long = Manual.parseSs("ss://$ssUserinfo@h.example:1#" + "n".repeat(200))
        assertEquals(128, long.name.length)

        val manual = Manual.checkedSs(
            SsProfile(name = "Manual", server = "203.0.113.7", port = 8388, method = "CHACHA20-IETF-POLY1305", password = "pw", plugin = "simple-obfs", pluginOpts = "obfs=tls"),
        )
        assertEquals("chacha20-ietf-poly1305", manual.method)
        assertEquals("obfs-local", manual.plugin)
        assertNotNull(Manual.ssOutbound("t", manual)["plugin"])
    }

    @Test
    fun shadowsocksRejectsBadInputsWithoutEchoingSecrets() {
        rejects("ssconf") { Manual.parseSs("ssconf://example.com/key") }
        rejects("ss://") { Manual.parseSs("vmess://abc") }
        rejects("prefix") { Manual.parseSs("ss://$ssUserinfo@h.example:1/?prefix=%16%03%01") }
        rejects("cert=") { Manual.parseSs("ss://$ssUserinfo@h.example:1/?plugin=v2ray-plugin%3Btls%3Bcert%3D%2Fdev%2Fzero#x") }
        rejects("cert=") { Manual.parseSs("ss://$ssUserinfo@h.example:1/?plugin=v2ray-plugin%3Btls%3Bc%5Cert%3D%2Fdev%2Fzero#x") }
        rejects("Unsupported Shadowsocks cipher") { Manual.parseSs("ss://bf-cfb:pw@h.example:1") }
        rejects("Unsupported Shadowsocks cipher") { Manual.parseSs("ss://none:pw@h.example:1") }
        rejects("invalid port") { Manual.parseSs("ss://$ssUserinfo@h.example:0") }
        rejects("invalid port") { Manual.parseSs("ss://$ssUserinfo@h.example:70000") }
        rejects("invalid port") { Manual.parseSs("ss://$ssUserinfo@h.example") }
        rejects("no server host") { Manual.parseSs("ss://$ssUserinfo@:8388") }
        rejects("empty password") { Manual.parseSs("ss://aes-256-gcm:@h.example:1") }
        rejects("Unsupported Shadowsocks plugin") { Manual.parseSs("ss://$ssUserinfo@h.example:1/?plugin=kcptun%3Bkey%3Dx") }
        rejects("malformed %-escape") { Manual.parseSs("ss://%%%@h.example:1") }
        rejects("decode") { Manual.parseSs("ss://!!!notbase64!!!") }
        rejects("too long") { Manual.parseSs("ss://$ssUserinfo@h.example:1/?plugin=" + "a".repeat(9000)) }
        rejects("name is too long") { Manual.parseSs("ss://$ssUserinfo@h.example:1", "n".repeat(200)) }
        rejects("host is too long") { Manual.parseSs("ss://$ssUserinfo@" + "h".repeat(300) + ":1") }
        rejects("invalid server host") { Manual.parseSs("ss://$ssUserinfo@bad host.example:1") }
        rejects("cert=") {
            Manual.checkedSs(
                SsProfile(name = "x", server = "h.example", port = 1, method = "aes-256-gcm", password = "pw", plugin = "v2ray-plugin", pluginOpts = "cert=/dev/zero"),
            )
        }
        rejects("Choose a port") {
            Socks5Profile(name = "x", port = 0, packageName = "com.example.proxy", identity = "a".repeat(64)).checked()
        }
        rejects("127.0.0.1") {
            Socks5Profile(name = "x", host = "10.0.0.1", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64)).checked()
        }
        rejects("both a username and a password") {
            Socks5Profile(name = "x", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64), username = "u").checked()
        }
        val ok = Socks5Profile(name = "x", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64), username = "u", password = "p", allowUdp = true).checked()
        assertEquals(1080, ok.port)
        assertFalse(ok.toString().contains("u"))
    }
}

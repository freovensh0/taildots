package app.taildots.vpn.config

import app.taildots.vpn.ROUTE_KIND_CONFIG
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.Compiler
import app.taildots.vpn.CompileInput
import app.taildots.vpn.DIRECT
import app.taildots.vpn.provider.HttpClient
import app.taildots.vpn.provider.HttpReply
import app.taildots.vpn.provider.HttpRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files
import java.util.Base64

class ConfigImportTest {
    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val realityKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })

    @Test
    fun parsesVlessRealityVisionWithTransportAndMux() {
        val link = "vless://$uuid@example.net:443?security=reality&sni=www.example.com&pbk=$realityKey&sid=abcd&fp=chrome&flow=xtls-rprx-vision&type=ws&host=cdn.example.com&path=%2Fws&ed=2048&mux=h2mux&mux_max_connections=8&alpn=h2,http/1.1#NL%20Server"
        val cfg = ConfigImport.parseLink(link)
        assertEquals("vless", cfg.protocol)
        assertEquals("example.net", cfg.server)
        assertEquals(443, cfg.port)
        assertEquals(uuid, cfg.credential)
        assertEquals("xtls-rprx-vision", cfg.flow)
        assertEquals(true, cfg.tls.enabled)
        assertEquals("www.example.com", cfg.tls.sni)
        assertEquals(listOf("h2", "http/1.1"), cfg.tls.alpn)
        assertEquals("chrome", cfg.tls.fingerprint)
        assertEquals(realityKey, cfg.tls.realityPublicKey)
        assertEquals("abcd", cfg.tls.realityShortId)
        assertEquals("ws", cfg.transport.type)
        assertEquals("/ws", cfg.transport.path)
        assertEquals("cdn.example.com", cfg.transport.host)
        assertEquals(2048, cfg.transport.earlyData)
        assertEquals("h2mux", cfg.multiplex?.protocol)
        assertEquals(8, cfg.multiplex?.maxConnections)
        assertEquals("NL Server", cfg.remark)
        assertFalse(cfg.insecure)
        val out = ConfigImport.outbound("r-1", cfg)
        assertEquals("vless", out["type"]!!.jsonPrimitive.content)
        assertEquals("ws", out["transport"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(out["tls"].toString().contains("reality"))
    }

    @Test
    fun parsesTrojanAndAnytlsWithTlsTransports() {
        val trojan = ConfigImport.parseLink("trojan://p%40ss@host.example:8443?type=grpc&serviceName=svc&sni=host.example&fp=firefox&mux=1#T")
        assertEquals("trojan", trojan.protocol)
        assertEquals("p@ss", trojan.credential)
        assertEquals("grpc", trojan.transport.type)
        assertEquals("svc", trojan.transport.serviceName)
        assertEquals("firefox", trojan.tls.fingerprint)
        assertNotNull(trojan.multiplex)
        val any = ConfigImport.parseLink("anytls://secret@any.example:443?insecure=1&alpn=h2#A")
        assertEquals("anytls", any.protocol)
        assertEquals("secret", any.credential)
        assertTrue(any.insecure)
        assertTrue(any.tls.alpn.contains("h2"))
    }

    @Test
    fun parsesVmessJsonAndUri() {
        val json = """{"v":"2","ps":"VM","add":"vm.example","port":"443","id":"$uuid","aid":"0","scy":"auto","net":"httpupgrade","host":"h.example","path":"/p","tls":"tls","sni":"h.example","fp":"chrome","allowInsecure":"1"}"""
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        val cfg = ConfigImport.parseLink("vmess://$b64")
        assertEquals("vmess", cfg.protocol)
        assertEquals("h.example", cfg.transport.host)
        assertEquals("httpupgrade", cfg.transport.type)
        assertTrue(cfg.insecure)
        assertEquals("VM", cfg.remark)
        val uri = ConfigImport.parseLink("vmess://$uuid@vm.example:10086?type=quic&security=aes-128-gcm&tls=tls&sni=vm.example#Uri")
        assertEquals("vmess", uri.protocol)
        assertEquals("quic", uri.transport.type)
        assertEquals("aes-128-gcm", uri.cipher)
        assertTrue(uri.tls.enabled)
    }

    @Test
    fun parsesHysteria2AndHy2WithObfsAndPortHopping() {
        val cfg = ConfigImport.parseLink("hy2://secret@hy.example:443?sni=hy.example&obfs=salamander&obfs-password=ob&upmbps=100&downmbps=200&mport=20000-20002,20010&insecure=1#HY")
        assertEquals("hysteria2", cfg.protocol)
        assertEquals("secret", cfg.credential)
        assertEquals("salamander", cfg.obfs)
        assertEquals("ob", cfg.obfsPassword)
        assertEquals(100, cfg.upMbps)
        assertEquals(200, cfg.downMbps)
        assertEquals(listOf(20000, 20001, 20002, 20010), cfg.hopPorts)
        val out = ConfigImport.outbound("r", cfg)
        assertEquals("hysteria2", out["type"]!!.jsonPrimitive.content)
        assertTrue(out.toString().contains("salamander"))
    }

    @Test
    fun rejectsMalformedLinksWithoutEchoingSecrets() {
        val bad = listOf(
            "ss://secret" to "scheme",
            "vless://not-a-uuid@host.example:443?security=tls" to "UUID",
            "vless://$uuid@host.example:70000?security=tls" to "port",
            "vless://$uuid@host.example:443?security=tls&foo=bar" to "option",
            "trojan://@host.example:443?security=tls" to "password",
            "vmess://$uuid@host.example:443?security=bad" to "security",
            "hy2://secret@host.example:443?obfs=salamander" to "obfs",
            "vless://$uuid@host.example:443?security=tls&path=%ZZ" to "escape",
            "http://host.example" to "scheme",
        )
        for ((link, expected) in bad) {
            try {
                ConfigImport.parseLink(link)
                fail("Expected rejection for $expected")
            } catch (e: IllegalArgumentException) {
                assertTrue("${e.message}", e.message.orEmpty().contains(expected, ignoreCase = true))
                assertFalse(e.message.orEmpty().contains("secret"))
                assertFalse(e.message.orEmpty().contains(uuid))
            }
        }
        val huge = "vless://$uuid@host.example:443?security=tls#" + "x".repeat(9000)
        try {
            ConfigImport.parseLink(huge)
            fail("Expected size rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("too long"))
        }
    }

    @Test
    fun nameSanitizationRemovesBidiAndFallsBackToProtocolHost() {
        val name = ConfigImport.sanitizeName("bad\u202Ename\n", "vless", "host.example")
        assertFalse(name.contains('\u202E'))
        assertFalse(name.contains('\n'))
        assertEquals("vless · host.example", ConfigImport.sanitizeName("\u200E\n", "vless", "host.example"))
    }

    @Test
    fun subscriptionParsesPlainBase64AndSingbox() {
        val links = listOf(
            "vless://$uuid@a.example:443?security=tls",
            "trojan://pass@b.example:443?security=tls",
            "not a link",
        ).joinToString("\n")
        val plain = Subscriptions.parse(links)
        assertEquals(2, plain.entries.size)
        assertEquals(1, plain.rejected)
        val encoded = Subscriptions.parse(Base64.getEncoder().encodeToString(links.toByteArray()))
        assertEquals(2, encoded.entries.size)
        val sing = Subscriptions.parse("""{"outbounds":[{"type":"trojan","server":"c.example","server_port":443,"password":"pw","tls":{"enabled":true,"server_name":"c.example"}},{"type":"wireguard","server":"x"}]}""")
        assertEquals(1, sing.entries.size)
        assertEquals(1, sing.rejected)
    }

    @Test
    fun subscriptionFetchEnforcesHttpsRedirectsAndSize() {
        val http = HttpClient(HttpClient.Transport { req ->
            when {
                req.url.startsWith("http://") -> HttpReply(200, "x")
                req.url.endsWith("redirect") -> HttpReply(302, "", mapOf("Location" to "http://insecure.example/x"))
                req.url.endsWith("loop") -> HttpReply(302, "", mapOf("Location" to req.url))
                else -> HttpReply(200, "trojan://pass@host.example:443?security=tls")
            }
        })
        try {
            Subscriptions.fetch("http://example.com/x", http = http)
            fail("Expected https rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("HTTPS"))
        }
        try {
            Subscriptions.fetch("https://example.com/redirect", http = http)
            fail("Expected redirect rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("HTTPS"))
        }
        val source = Subscriptions.fetch("https://example.com/ok", http = http)
        assertEquals(1, source.entries.size)
        assertFalse(source.toString().contains("pass"))
    }

    @Test
    fun subscriptionUpdateHoldsInsecureUpdatesForReview() {
        val safe = Subscriptions.parse("trojan://old@host.example:443?security=tls").entries.single()
        val insecure = Subscriptions.parse("trojan://old@host.example:443?security=tls&allowInsecure=1").entries.single()
        val base = SubscriptionSource("id", "Sub", "https://example.com", 1L, entries = listOf(safe))
        val held = Subscriptions.withFetched(base, base.copy(entries = listOf(insecure)))
        assertTrue(held.pendingInsecure)
        assertTrue(held.pending.isNotEmpty())
        assertEquals(listOf(safe), held.entries)
        val noChange = Subscriptions.withFetched(base, base.copy(entries = listOf(safe)))
        assertFalse(noChange.pendingInsecure)
    }


    @Test
    fun subscriptionUpdateMatchesChangedConfigByStableIdentity() {
        val old = Subscriptions.parse("trojan://pass@host.example:443?security=tls&sni=host.example#Old").entries.single()
        val changed = Subscriptions.parse("trojan://pass@host.example:443?security=tls&sni=other.example#New").entries.single()
        assertFalse(old.fingerprint == changed.fingerprint)
        val base = SubscriptionSource("id", "Sub", "https://example.com", 1L, entries = listOf(old))
        val fetched = base.copy(entries = listOf(changed), updatedAt = 2L)
        val matches = Subscriptions.matched(base, fetched)
        assertEquals(changed.fingerprint, matches[old.fingerprint]?.fingerprint)
        val merged = Subscriptions.withFetched(base, fetched)
        assertEquals(listOf("Old"), merged.entries.map { it.label })
        assertEquals(changed.fingerprint, merged.entries.single().fingerprint)
        assertFalse(merged.pendingInsecure)
    }

    @Test
    fun subscriptionFetchRejectsTooLargeContentLengthAndInvalidLinks() {
        val http = HttpClient(HttpClient.Transport { req ->
            when {
                req.url.endsWith("/big") -> HttpReply(200, "trojan://pass@host.example:443?security=tls", mapOf("Content-Length" to "3000000"))
                req.url.endsWith("/bad") -> HttpReply(200, "\"trojan://pass@host.example:443?security=tls&bad=1")
                else -> HttpReply(200, "trojan://pass@host.example:443?security=tls")
            }
        })
        try {
            Subscriptions.fetch("https://example.com/big", http = http)
            fail("Expected size rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("too large"))
        }
        val bad = Subscriptions.parse("trojan://pass@host.example:443?security=tls\nhttps://not-a-link")
        assertEquals(1, bad.entries.size)
        assertEquals(1, bad.rejected)
    }

    @Test
    fun configRouteCompilesAndUnreferencedUnavailableDoesNotBlock() {
        val cfg = ConfigImport.parseLink("vless://$uuid@a.example:443?security=tls&sni=a.example")
        val route = VpnRoute("r1", "Imported", ROUTE_KIND_CONFIG, config = cfg)
        val setup = VpnSetup(
            routes = listOf(route),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "r1")),
            activeProfileId = "default",
        )
        val config = Compiler().compile(CompileInput(setup, "app.taildots"))
        val root = Json.parseToJsonElement(config).jsonObject
        val out = root["outbounds"]!!.jsonArray.map { it.jsonObject }.first { it["tag"]?.jsonPrimitive?.content == "r-r1" }
        assertEquals("vless", out["type"]!!.jsonPrimitive.content)
        val dns = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dns.any { it["tag"]?.jsonPrimitive?.content == "dns-r-r1" && it["detour"]?.jsonPrimitive?.content == "r-r1" })

        val unavailable = route.copy(configUnavailable = "No longer in this subscription.")
        val unused = VpnSetup(
            routes = listOf(unavailable),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
        )
        assertFalse(Compiler().compile(CompileInput(unused, "app.taildots")).contains("r-r1"))
        val referenced = unused.copy(profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "r1")))
        try {
            Compiler().compile(CompileInput(referenced, "app.taildots"))
            fail("Expected fail closed")
        } catch (e: Exception) {
            assertTrue(e.message.orEmpty().contains("No longer in this subscription"))
        }
    }

    @Test
    fun qrClassifiesLinksAndRejectsUnsupportedAndOversized() {
        val link = QrDecode.classify("vless://$uuid@host.example:443?security=tls")
        assertTrue(link is QrResult.Link)
        val sub = QrDecode.classify("https://example.com/sub")
        assertTrue(sub is QrResult.SubscriptionUrl)
        val insecureHttp = QrDecode.classify("http://example.com/sub")
        assertTrue(insecureHttp is QrResult.Unsupported)
        val junk = QrDecode.classify("random text")
        assertTrue(junk is QrResult.Unsupported)
        val huge = QrDecode.classify("vless://$uuid@host.example:443#" + "a".repeat(9000))
        assertTrue(huge is QrResult.Unsupported)
    }

    @Test
    fun qrDecodesGeneratedCodeAndCleansAbandonedCaptures() {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode("https://example.com/sub", com.google.zxing.BarcodeFormat.QR_CODE, 310, 310)
        val pixels = IntArray(320 * 320) { android.graphics.Color.WHITE }
        for (x in 0 until 310) for (y in 0 until 310) {
            if (matrix[x, y]) pixels[(y + 5) * 320 + (x + 5)] = android.graphics.Color.BLACK
        }
        val result = QrDecode.decodePixels(320, 320, pixels)
        assertTrue(result is QrResult.SubscriptionUrl)
        assertEquals("https://example.com/sub", (result as QrResult.SubscriptionUrl).value)

        val dir = Files.createTempDirectory("taildots-qr").toFile()
        val old = java.io.File(dir, "qr-old.jpg").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L) }
        val fresh = java.io.File(dir, "qr-new.jpg").apply { writeText("x") }
        QrDecode.cleanAbandoned(dir)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        QrDecode.cleanCapture(fresh)
        assertFalse(fresh.exists())
    }
}

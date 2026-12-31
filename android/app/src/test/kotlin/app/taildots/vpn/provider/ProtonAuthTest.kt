package app.taildots.vpn.provider

import app.taildots.vpn.VpnCompileException
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtonAuthTest {
    private val seen = mutableListOf<String>()
    private val headers = mutableListOf<Map<String, String>>()
    private val answers = mutableMapOf<String, ArrayDeque<Pair<Int, String>>>()

    private fun answer(path: String, body: String, status: Int = 200) {
        answers.getOrPut(path) { ArrayDeque() }.addLast(status to body)
    }

    private fun http() = HttpClient(
        transport = { request ->
            val path = request.url.removePrefix("https://vpn-api.proton.me")
            seen += path
            headers += request.headers
            val queue = answers[path] ?: throw IllegalStateException("nothing answered $path")
            val (status, body) = if (queue.size > 1) queue.removeFirst() else queue.first()
            HttpReply(status, body)
        },
    )

    private val keyA = "RY8jot0tZvug/zGd4SDBa5yFlMvhzYEto55QfMPSTG0="
    private val keyB = "KsZNPiyO6CgRBY80XmwHv1BmpBwCSBYk7/H/tCyx2Hc="
    private val priv = "dW5icmFpZC10ZXN0LXByaXZhdGUta2V5LTAwMDAwMDE="
    private val proof = "Y2xpZW50LWVwaGVtZXJhbA==\nY2xpZW50LXByb29m\naXMtc2VydmVyLXByb29m"
    private val serverProof = "aXMtc2VydmVyLXByb29m"
    private val info = """{"Code":1000,"Version":4,"Username":"someone","Salt":"c2FsdA==","Modulus":"bW9kdWx1cw==","ServerEphemeral":"c2VydmVy","SRPSession":"srp-1"}"""
    private val signedIn = """{"Code":1000,"UID":"uid-1","AccessToken":"access-1","RefreshToken":"refresh-1","Scope":"vpn","ServerProof":"$serverProof"}"""

    private fun auth(proofText: String = proof) = ProtonAuth { _, _, _, _, _, _ -> proofText }

    private fun conf(label: String = "NL#1", key: String = keyA) = """
        [Interface]
        PrivateKey = $priv
        Address = 10.2.0.2/32
        DNS = 10.2.0.1
        [Peer]
        # $label
        PublicKey = $key
        Endpoint = 185.159.157.1:51820
        AllowedIPs = 0.0.0.0/0
    """.trimIndent()

    @Test
    fun plainSignInReturnsSessionWithProofAndVpnScope() {
        answer("/auth/info", info)
        answer("/auth", signedIn)
        val session = (auth().signIn("someone@example.com", "hunter2".toByteArray(), http()) as ProtonAuth.Step.Authorized).session
        assertEquals("uid-1", session.uid)
        assertEquals("access-1", session.token)
        assertEquals("refresh-1", session.refresh)
        assertEquals("vpn", session.scope)
        assertFalse(session.toString().contains("access-1"))
        assertEquals(listOf("/auth/info", "/auth"), seen)
        assertTrue(headers[0]["x-pm-appversion"].orEmpty().startsWith("external-vpn-taildots@"))
    }

    @Test
    fun twoFactorCodeCompletesPendingSessionAndWrongCodeKeepsIt() {
        val challenge = """{"Code":1000,"UID":"uid-2","AccessToken":"restricted","RefreshToken":"refresh-2","Scopes":["twofactor"],"2FA":{"Enabled":1},"ServerProof":"$serverProof"}"""
        answer("/auth/info", info)
        answer("/auth", challenge)
        answer("/auth/2fa", """{"Code":8002,"Error":"Wrong code 123456 for uid-2 access-2"}""")
        answer("/auth/2fa", """{"Code":1000,"UID":"uid-2","AccessToken":"access-2","RefreshToken":"refresh-2","Scope":"vpn"}""")
        val client = auth()
        val h = http()
        val pending = (client.signIn("someone@example.com", "hunter2".toByteArray(), h) as ProtonAuth.Step.NeedCode).session
        assertTrue(pending.pending)
        val wrong = runCatching { client.verifyCode(pending, "123456", h) }.exceptionOrNull()
        assertNotNull(wrong)
        assertTrue(wrong!!.message.orEmpty().contains("didn't work"))
        assertFalse(wrong.message.orEmpty().contains("123456"))
        assertFalse(wrong.message.orEmpty().contains("access-2"))
        val done = client.verifyCode(pending, " 654321 ", h)
        assertEquals("access-2", done.token)
        assertFalse(done.pending)
        assertEquals(listOf("/auth/info", "/auth", "/auth/2fa", "/auth/2fa"), seen)
        assertEquals("Bearer restricted", headers[2]["Authorization"])
        assertEquals("uid-2", headers[2]["x-pm-uid"])
    }

    @Test
    fun proofMismatchAndHumanCheckQuoteNoReplyText() {
        answer("/auth/info", info)
        answer("/auth", signedIn.replace(serverProof, "c29tZXRoaW5nLWVsc2U="))
        val mismatch = runCatching { auth().signIn("someone@example.com", "hunter2".toByteArray(), http()) }.exceptionOrNull()
        assertTrue(mismatch!!.message.orEmpty().contains("couldn't be verified"))
        assertFalse(mismatch.message.orEmpty().contains("access-1"))

        answers.clear()
        seen.clear()
        answer("/auth/info", info)
        answer("/auth", """{"Code":9001,"Error":"human verification required from 203.0.113.9"}""")
        val human = runCatching { auth().signIn("someone@example.com", "hunter2".toByteArray(), http()) }.exceptionOrNull()
        assertTrue(human!!.message.orEmpty().contains("browser"))
        assertFalse(human.message.orEmpty().contains("203.0.113.9"))
    }

    @Test
    fun passwordBytesAreClearedEvenWhenProofFails() {
        answer("/auth/info", info)
        val password = "hunter2".toByteArray()
        runCatching {
            ProtonAuth { _, _, _, _, _, _ -> throw IllegalStateException("no engine") }
                .signIn("someone@example.com", password, http())
        }
        assertTrue(password.all { it == 0.toByte() })
    }

    @Test
    fun catalogueKeepsOnlyOnlinePlanServersAndDropsSecureCoreTorPrivate() {
        answer("/vpn/v2", """{"Code":1000,"VPN":{"MaxTier":2,"MaxConnect":10}}""")
        fun peer(name: String, ip: String, key: String = keyA) =
            """{"Name":"$name","EntryIP":"$ip","Domain":"node-${name.lowercase().replace('#', '-')}.protonvpn.net","Status":1,"X25519PublicKey":"$key"}"""
        fun logical(name: String, tier: Int?, servers: List<String>, status: Int = 1, features: Int = 0, country: String = "NL", city: String = "Amsterdam", load: Int = 12) =
            """{"Name":"$name","Status":$status,"Load":$load,"Tier":${tier ?: "null"},"Features":$features,"City":"$city","ExitCountry":"$country","Servers":[${servers.joinToString(",")}]}"""
        answer(
            "/vpn/v1/logicals?WithIpV6=1",
            """{"Code":1000,"LogicalServers":[""" +
                logical("NL#1", 0, listOf(peer("NL#1", "185.159.157.1"))) + "," +
                logical("SE#1", 2, listOf(peer("SE#1", "185.159.157.2")), features = 1) + "," +
                logical("US-TOR#1", 2, listOf(peer("US-TOR#1", "185.159.157.3")), features = 2) + "," +
                logical("US#9", 3, listOf(peer("US#9", "185.159.157.4"))) + "," +
                logical("NL#2", null, listOf(peer("NL#2", "185.159.157.5"))) + "," +
                logical("NL#3", 1, listOf(peer("NL#3", "185.159.157.6")), status = 0) + "," +
                logical("NL#5", 1, listOf(peer("NL#5", "10.2.0.9"))) + "," +
                logical("NL#6", 1, listOf(peer("NL#6", "185.159.157.8", "bm90LWEta2V5"))) + "," +
                logical("NL#8", 2, listOf(peer("NL#8", "185.159.157.10", keyB)), city = "Rotterdam") +
                "]}",
        )
        val entries = auth().catalogue(ProtonSession("uid-1", "access-1", "refresh-1", "vpn"), free = false, http())
        assertEquals(listOf("NL#1", "NL#8"), entries.map { it.serverName })
        assertEquals("Netherlands", entries[0].country)
        assertEquals("Amsterdam", entries[0].city)
        assertEquals(listOf("185.159.157.1"), entries[0].ips)
        assertTrue(entries[0].free)
        assertEquals("Rotterdam", entries[1].city)
        assertEquals(listOf("185.159.157.10"), entries[1].ips)
        assertFalse(entries[1].free)
    }

    @Test
    fun protonSignInStoresSessionButNeverPasswordAndRejectsWithoutConfig() {
        val http = http()
        val password = "hunter2"
        val missing = runCatching {
            Proton.signIn(mapOf("username" to "someone@example.com", "password" to password), http)
        }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertTrue(missing!!.message.orEmpty().contains(".conf"))

        val old = Proton.auth
        Proton.auth = auth()
        try {
            answer("/auth/info", info)
            answer("/auth", signedIn)
            answer("/vpn/v2", """{"Code":1000,"VPN":{"MaxTier":2}}""")
            answer("/vpn/v1/logicals?WithIpV6=1", """{"Code":1000,"LogicalServers":[${logical}]}""")
            val blob = Proton.signIn(mapOf("username" to "someone@example.com", "password" to password, "key" to conf()), http)
            assertFalse(blob.contains(password))
            val account = Proton.keyAccount(blob)
            assertEquals("uid-1", account.protonSession?.uid)
            assertEquals("185.159.157.1", account.protonEntries?.single()?.ipv4)
            assertEquals("NL", Proton.countries(blob, http).single().code)
            val link = Proton.connect(
                ProviderLocation("proton", countryCode = "NL", country = "Netherlands"),
                blob,
                http,
            ) as WgProviderLink
            assertEquals("185.159.157.1", link.server.ip)
            assertTrue(link.peer.presharedKey == null)
        } finally {
            Proton.auth = old
        }
    }

    @Test
    fun protonRefreshRotatesSessionAndSignOutRevokes() {
        val old = Proton.auth
        val client = auth()
        Proton.auth = client
        try {
            answer("/auth/info", info)
            answer("/auth", signedIn)
            answer("/vpn/v2", """{"Code":1000,"VPN":{"MaxTier":2}}""")
            answer("/vpn/v1/logicals?WithIpV6=1", """{"Code":1000,"LogicalServers":[${logical}]}""")
            val h = http()
            val blob = Proton.signIn(
                mapOf("username" to "someone@example.com", "password" to "hunter2", "key" to conf()),
                h,
            )
            answers["/vpn/v2"] = ArrayDeque(listOf(401 to """{"Code":401}""", 200 to """{"Code":1000,"VPN":{"MaxTier":2}}"""))
            answer("/auth/v4/refresh", """{"Code":1000,"UID":"uid-1","AccessToken":"access-new","RefreshToken":"refresh-new","Scopes":["vpn"]}""")
            answer("/vpn/v1/logicals?WithIpV6=1", """{"Code":1000,"LogicalServers":[${logical}]}""")
            val refreshed = Proton.refresh(blob, h)
            assertNotNull(refreshed)
            val account = Proton.keyAccount(refreshed!!.account)
            assertEquals("access-new", account.protonSession?.token)
            assertEquals("refresh-new", account.protonSession?.refresh)
            assertEquals("NL", refreshed.countries.single().code)
            answer("/auth/v4", """{"Code":1000}""")
            assertTrue(Proton.signOut(refreshed.account, h))
            assertTrue(seen.contains("/auth/v4"))
            assertEquals("Bearer access-new", headers.last()["Authorization"])
            assertTrue(Proton.revoked(blob, h).not())
        } finally {
            Proton.auth = old
        }
    }

    private val logical = """{"Name":"NL#1","Status":1,"Load":12,"Tier":0,"Features":0,"City":"Amsterdam","ExitCountry":"NL","Servers":[{"Name":"NL#1","EntryIP":"185.159.157.1","Domain":"node-nl-01.protonvpn.net","Status":1,"X25519PublicKey":"$keyA"}]}"""
}

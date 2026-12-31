package app.taildots.vpn.provider

import app.taildots.vpn.ROUTE_KIND_PROVIDER
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderStackTest {
    private fun transport(reply: (HttpRequest) -> HttpReply) = HttpClient.Transport { request -> reply(request) }

    @Test
    fun providerFieldsCoverEveryProvider() {
        val expected = mapOf(
            "nord" to listOf("username", "password"),
            "mullvad" to listOf("account"),
            "pia" to listOf("username", "password"),
            "ivpn" to listOf("account"),
            "airvpn" to listOf("key"),
            "expressvpn" to listOf("username", "password"),
            "surfshark" to listOf("key"),
            "windscribe" to listOf("config"),
            "proton" to listOf("username", "password", "code", "key"),
        )
        assertEquals(expected.keys, Providers.all.map { it.id }.toSet())
        expected.forEach { (id, keys) ->
            val provider = Providers.get(id)!!
            assertEquals(keys, provider.fields.map { it.key })
            assertTrue(provider.help.isNotBlank())
        }
    }

    @Test
    fun nordSignInStoresOnlyOpaqueAccountAndNeverLogsPassword() {
        val http = HttpClient(
            transport { request ->
                when {
                    request.url.endsWith("/users/token") -> HttpReply(200, """{"token":"tok"}""")
                    request.url.contains("/users/services/credentials") -> HttpReply(
                        200,
                        """{"nordlynx_private_key":"${TEST_KEY}","username":"u","password":"p"}""",
                    )
                    else -> HttpReply(404)
                }
            },
        )
        val blob = Nord.signIn(mapOf("username" to "me@example.com", "password" to "secret-pass"), http)
        assertTrue(blob.contains(TEST_KEY))
        assertFalse(blob.contains("secret-pass"))
        val account = Nord.account(blob)
        assertEquals(TEST_KEY, account.key)
    }

    @Test
    fun wrongCredentialsAndRateLimitAreReadable() {
        val refused = HttpClient(transport { HttpReply(401, "body with secret token") })
        val e1 = runCatching { Nord.signIn(mapOf("username" to "a", "password" to "b"), refused) }.exceptionOrNull()
        assertNotNull(e1)
        assertTrue(refused.explain(e1!!, "NordVPN").contains("didn't accept"))
        assertFalse(refused.explain(e1, "NordVPN").contains("secret"))

        val limited = HttpClient(transport { HttpReply(429, "slow") })
        val e2 = runCatching { Pia.signIn(mapOf("username" to "p1", "password" to "b"), limited) }.exceptionOrNull()
        assertNotNull(e2)
        assertTrue(limited.explain(e2!!, "PIA").contains("too many attempts"))
    }

    @Test
    fun mullvadRejectsShortAccountLocally() {
        val http = HttpClient(transport { HttpReply(500) })
        val e = runCatching { Mullvad.signIn(mapOf("account" to "123"), http) }.exceptionOrNull()
        assertNotNull(e)
        assertTrue(http.explain(e!!, "Mullvad").contains("16 digits"))
    }

    @Test
    fun ivpnChallengeAndSlotsFullCarryNoSecrets() {
        val challenge = HttpClient(transport { HttpReply(200, """{"status":70011}""") })
        val e = runCatching {
            Ivpn.session(200 to """{"status":70011}""", "i-AAAA-BBBB-CCCC", TEST_KEY, "kem", false, 1L, challenge)
        }.exceptionOrNull()
        assertTrue(e is ProviderChallenge)
        assertFalse(e!!.message.orEmpty().contains("i-AAAA"))

        val slots = HttpClient(transport { HttpReply(200, """{"status":602,"service_status":{"limit":5}}""") })
        val s = runCatching {
            Ivpn.session(200 to """{"status":602,"service_status":{"limit":5}}""", "i-AAAA-BBBB-CCCC", TEST_KEY, "kem", false, 1L, slots)
        }.exceptionOrNull()
        assertTrue(s is ProviderSlotsFull)
        assertTrue(s!!.message.orEmpty().contains("5"))
        assertTrue((s as ProviderSlotsFull).retry.containsKey("force"))
    }

    @Test
    fun protonConfigMatchesConfiguredServerAndRejectsOthers() {
        val conf = """
            [Interface]
            PrivateKey = $TEST_KEY
            Address = 10.2.0.2/32
            DNS = 10.2.0.1

            [Peer]
            PublicKey = $TEST_KEY
            AllowedIPs = 0.0.0.0/0
            Endpoint = 185.159.157.1:51820
            # NL-FREE#1
        """.trimIndent()
        val blob = Proton.signIn(mapOf("key" to conf), HttpClient(transport { HttpReply(500) }))
        val countries = Proton.configCountries(Proton.keyAccount(blob))
        assertEquals("NL", countries.single().code)
        val loc = ProviderLocation("proton", countryCode = "NL", country = "Netherlands")
        val link = Proton.connect(loc, blob, HttpClient(transport { HttpReply(500) }))
        assertEquals("185.159.157.1", link.server.ip)
        val wrong = runCatching {
            Proton.connect(ProviderLocation("proton", countryCode = "DE", country = "Germany"), blob, HttpClient(transport { HttpReply(500) }))
        }.exceptionOrNull()
        assertTrue(wrong is ProviderFail)
    }

    @Test
    fun providerStoreOptionsCatalogsAndReferences() {
        var setup = VpnSetup.fresh()
        setup = ProviderStore.setOption(setup, "mullvad", PROTECT, "on")
        assertEquals("on", ProviderStore.option(setup, "mullvad", PROTECT))
        setup = ProviderStore.setOption(setup, "mullvad", PROTECT, "off")
        assertEquals("off", ProviderStore.option(setup, "mullvad", PROTECT))
        val catalog = listOf(ProviderCountry(1, "Sweden", "SE", 1, listOf(ProviderCity(2, "Malmo", "se", emptyList()))))
        setup = ProviderStore.cacheCatalog(setup, "mullvad", catalog, now = 1000L)
        assertTrue(ProviderStore.catalogueFresh(setup, "mullvad", now = 1000L + 1000))
        assertFalse(ProviderStore.catalogueFresh(setup, "mullvad", now = 1000L + ProviderStore.CATALOG_STALE_MS + 1))
        setup = ProviderStore.addRoute(
            setup, "Work", "route-1", "mullvad",
            ProviderLocation("mullvad", countryCode = "SE", country = "Sweden"), null, null,
        )
        setup = setup.copy(profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "route-1")))
        assertEquals(listOf("Default (default)"), ProviderStore.references(setup, "mullvad"))
        val clean = ProviderStore.removeProvider(setup, "mullvad")
        assertTrue(clean.routes.isEmpty())
    }

    @Test
    fun addressesRejectPrivateAndLocalRanges() {
        assertTrue(Addr.server("185.0.0.1"))
        assertFalse(Addr.server("10.0.0.1"))
        assertFalse(Addr.server("127.0.0.1"))
        assertFalse(Addr.server("192.168.1.1"))
        assertNotNull(WgKeys.publicOf(WgKeys.generate().private))
    }

    private companion object {
        const val TEST_KEY = "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH="
    }

    @Test
    fun ivpnLinkMapsNativeHopAndDisguiseMetadata() {
        val list = """
            {
              "wireguard": [
                {
                  "gateway": "se-gw",
                  "country_code": "SE",
                  "country": "Sweden",
                  "city": "Stockholm",
                  "hosts": [
                    {"hostname": "se1.example", "host": "185.0.0.10", "public_key": "$TEST_KEY", "local_ip": "10.0.0.2/32", "multihop_port": 51821, "v2ray": "185.0.0.20", "load": 12.0}
                  ]
                }
              ],
              "config": {"ports": {"wireguard": [{"type": "UDP", "port": 2049}], "v2ray": {"id": "11111111-2222-3333-4444-555555555555", "wireguard": [{"type": "UDP", "port": 443}]}}}
            }
        """.trimIndent()
        val parsed = Ivpn.parse(list)
        val account = Ivpn.Account("i-AAAA-BBBB-CCCC", "tok", TEST_KEY, "10.0.0.2", psk = TEST_KEY)
        val link = Ivpn.link(parsed, ProviderLocation("ivpn", countryCode = "SE", country = "Sweden"), account)
        assertEquals(51821, link.hopPort)
        assertNotNull(link.disguise)
        assertTrue(link.offers("v2ray"))
        assertEquals("se1.example", link.server.host)
        assertTrue(Ivpn.nativeHop)
        assertFalse(Pia.viaUnsafe.not())
        assertFalse(AirVpn.viaUnsafe)
    }

    @Test
    fun providerStoreResolvesNativeHopThroughEntryAndFailsClosedWhenMissing() {
        val serverJson = """
            {
              "wireguard": [
                {
                  "gateway": "se-gw", "country_code": "SE", "country": "Sweden", "city": "Stockholm",
                  "hosts": [{"hostname": "se1.example", "host": "185.0.0.10", "public_key": "$TEST_KEY", "local_ip": "10.0.0.2/32", "multihop_port": 51821, "load": 10.0}]
                },
                {
                  "gateway": "us-gw", "country_code": "US", "country": "United States", "city": "New York",
                  "hosts": [{"hostname": "us1.example", "host": "185.0.0.11", "public_key": "$TEST_KEY", "local_ip": "10.0.0.2/32", "multihop_port": 51822, "load": 20.0}]
                }
              ],
              "config": {"ports": {"wireguard": [{"type": "UDP", "port": 2049}], "v2ray": {"id": "11111111-2222-3333-4444-555555555555", "wireguard": [{"type": "UDP", "port": 443}]}}}
            }
        """.trimIndent()
        val http = HttpClient(transport { request ->
            when {
                request.url.endsWith("/v5/servers.json") -> HttpReply(200, serverJson)
                else -> HttpReply(404)
            }
        })
        val account = Ivpn.Account("i-AAAA-BBBB-CCCC", "tok", TEST_KEY, "10.0.0.2", psk = TEST_KEY)
        val blob = kotlinx.serialization.json.Json.encodeToString(Ivpn.Account.serializer(), account)
        val entry = VpnRoute(
            "pe", "SE", ROUTE_KIND_PROVIDER, provider = "ivpn",
            providerLocation = ProviderLocation("ivpn", countryCode = "SE", country = "Sweden"),
            providerPin = ProviderServer("se1.example", "se1.example", "185.0.0.10", TEST_KEY, 10, "Stockholm", "SE"),
        )
        val exit = VpnRoute(
            "px", "US", ROUTE_KIND_PROVIDER, provider = "ivpn",
            providerLocation = ProviderLocation("ivpn", countryCode = "US", country = "United States"),
            providerPin = ProviderServer("us1.example", "us1.example", "185.0.0.11", TEST_KEY, 20, "New York", "US"),
            via = "pe", viaNative = true,
        )
        val setup = VpnSetup(
            routes = listOf(entry, exit),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "px")),
            providerAccounts = mapOf("ivpn" to blob),
        )
        val plan = ProviderStore.resolve(setup, listOf("pe", "px"), mapOf("ivpn" to blob), http, { _, _ -> "off" })
        val exitLink = plan.links["px"]?.link as? WgProviderLink
        assertNotNull(exitLink)
        assertEquals("185.0.0.10:51822", exitLink!!.peer.endpoint)
        assertEquals("185.0.0.10", exitLink.hopEntry)
        assertEquals(51822, exitLink.hopPort)
        assertTrue(plan.unavailable.isEmpty())

        val missingEntry = setup.copy(routes = listOf(exit))
        val failed = ProviderStore.resolve(missingEntry, listOf("px"), mapOf("ivpn" to blob), http, { _, _ -> "off" })
        assertTrue(failed.links.isEmpty())
        assertTrue(failed.unavailable["px"].orEmpty().contains("Entry route removed"))

        val sameServerEntry = entry.copy(providerPin = exit.providerPin?.copy(ip = "185.0.0.11", host = "us1.example", name = "us1.example"))
        val same = setup.copy(routes = listOf(sameServerEntry, exit))
        val samePlan = ProviderStore.resolve(same, listOf("pe", "px"), mapOf("ivpn" to blob), http, { _, _ -> "off" })
        assertTrue(samePlan.links["px"] == null)
        assertTrue(samePlan.unavailable["px"].orEmpty().contains("same server"))

        val noPort = serverJson.replace("\"multihop_port\": 51822", "\"multihop_port\": 0")
        val noPortHttp = HttpClient(transport { request ->
            when {
                request.url.endsWith("/v5/servers.json") -> HttpReply(200, noPort)
                else -> HttpReply(404)
            }
        })
        val noPortPlan = ProviderStore.resolve(setup, listOf("pe", "px"), mapOf("ivpn" to blob), noPortHttp, { _, _ -> "off" })
        assertTrue(noPortPlan.links["px"] == null)
        assertTrue(noPortPlan.unavailable["px"].orEmpty().contains("multi-hop"))
    }
}

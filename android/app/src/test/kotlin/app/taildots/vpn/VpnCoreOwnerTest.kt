package app.taildots.vpn

import app.taildots.core.CoreController
import app.taildots.core.CoreEnvironment
import app.taildots.testing.FakeCoreBridgeFactory
import app.taildots.testing.FakeCoreFileSink
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VpnCoreOwnerTest {
    @Test
    fun vpnOwnerKeepsEmbeddedCoreAvailableWhileAppReleases() = runBlocking {
        val dir = Files.createTempDirectory("taildots-vpn-core").toFile()
        try {
            val bridgeFactory = FakeCoreBridgeFactory()
            val controller = CoreController(
                factory = bridgeFactory,
                sink = FakeCoreFileSink(),
                environment = CoreEnvironment(
                    configDir = File(dir, "config"),
                    dataDir = File(dir, "data"),
                    version = "0.1.0",
                    defaultHostname = "phone",
                ),
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.acquire(CoreController.Owner.App)
            assertNotNull(controller.current())
            controller.acquire(CoreController.Owner.Vpn)
            controller.release(CoreController.Owner.App)
            assertNotNull(controller.current())
            controller.release(CoreController.Owner.Vpn)
            assertNull(controller.current())
        } finally {
            dir.deleteRecursively()
        }
    }
}
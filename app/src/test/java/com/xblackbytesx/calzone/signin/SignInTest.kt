package com.xblackbytesx.calzone.signin

import android.app.Application
import android.os.Looper
import com.xblackbytesx.calzone.account.Session
import com.xblackbytesx.calzone.account.TokenCipher
import com.xblackbytesx.calzone.bridge.Bridges
import com.xblackbytesx.calzone.bridge.CalendarBridge
import com.xblackbytesx.calzone.bridge.ContactsBridge
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.prefs.PrefsStore
import com.xblackbytesx.calzone.reminders.Reminders
import com.xblackbytesx.calzone.sync.SyncRunner
import java.io.File
import java.nio.file.Files
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Any web page or app can open a sign-in address: it must never sign in by itself (decision 39). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SignInTest {
    private val code = "czl_" + "a".repeat(43)

    private object Plain : TokenCipher {
        override fun seal(plain: String) = plain
        override fun open(sealed: String) = sealed
    }

    private fun model(): SignInViewModel {
        val lib = System.getProperty("uniffi.component.calzone_ffi.libraryOverride")?.let(::File)
        assumeTrue("host libcalzone_ffi.so missing (make core)", lib?.isFile == true)
        val app: Application = RuntimeEnvironment.getApplication()
        val core = Core(Files.createTempDirectory("cz").resolve("store.db").toString())
        val session = Session(app, Plain)
        val prefs = PrefsStore(app)
        val bridges = Bridges(core, CalendarBridge(app, core), ContactsBridge(app, core))
        return SignInViewModel(app, core, session, SyncRunner(app, core, session, bridges, prefs, Reminders(app, core, prefs)))
    }

    /** Waits for the view model's own thread hops. */
    private fun SignInViewModel.reach(step: Step) {
        val until = System.currentTimeMillis() + 5_000
        while (ui.value.step != step && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(step, ui.value.step)
    }

    @Test
    fun anOpenedAddressAsksFirst() {
        MockWebServer().use { server ->
            server.start()
            val vm = model()
            vm.opened(server.url("/link/$code").toString())
            vm.reach(Step.CONFIRM)
            assertEquals("${server.hostName}:${server.port}", vm.ui.value.confirm?.host)
            assertEquals(false, vm.ui.value.confirm?.https)
            assertEquals("the server heard nothing", 0, server.requestCount)
        }
    }

    @Test
    fun theHostShownIsTheOneThatWouldBeUsed() {
        val vm = model()
        vm.opened("https://calzone.example.com@elsewhere.example/link/$code")
        vm.reach(Step.CONFIRM)
        assertEquals("elsewhere.example", vm.ui.value.confirm?.host)
        assertTrue(vm.ui.value.confirm!!.https)
    }

    @Test
    fun aScannedHttpAddressAsksToo() {
        val vm = model()
        vm.step(Step.SCAN)
        vm.code("http://192.168.1.10:8080/link/$code")
        vm.reach(Step.CONFIRM)
        assertEquals("192.168.1.10:8080", vm.ui.value.confirm?.host)
    }
}

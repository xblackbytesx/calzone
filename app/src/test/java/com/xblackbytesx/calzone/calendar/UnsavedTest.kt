package com.xblackbytesx.calzone.calendar

import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.xblackbytesx.calzone.account.Session
import com.xblackbytesx.calzone.account.TokenCipher
import com.xblackbytesx.calzone.bridge.Bridges
import com.xblackbytesx.calzone.bridge.CalendarBridge
import com.xblackbytesx.calzone.bridge.ContactsBridge
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.core.Link
import com.xblackbytesx.calzone.prefs.PrefsStore
import com.xblackbytesx.calzone.reminders.Reminders
import com.xblackbytesx.calzone.sync.SyncRunner
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uniffi.calzone_ffi.HttpResult
import uniffi.calzone_ffi.HttpTransport

/** A notification, a widget or another app never closes an editor with unsaved changes by itself (decision 42). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UnsavedTest {
    private val day = LocalDate.of(2027, 3, 14)
    private lateinit var vm: CalendarViewModel

    private object Plain : TokenCipher {
        override fun seal(plain: String) = plain
        override fun open(sealed: String) = sealed
    }

    /** One calendar to write in, with nothing in it. */
    private val server = object : HttpTransport {
        override fun send(method: String, path: String, body: String?): HttpResult = when {
            path.endsWith("/link") ->
                HttpResult(200u, """{"token":"czd_x","account":{"name":"mila","display_name":"Mila","device":"d","device_label":"JVM","push":false,"push_hosts":[]}}""", null)
            path.endsWith("/collections") -> HttpResult(
                200u,
                """{"collections":[{"id":"cal","kind":"calendar","owner":"mila","owner_name":"Mila","name":"Home","description":"",
                    "components":["VEVENT"],"access":"owner","read_only":false,"subscribed":false,"state":0,"mine":{"hidden":false}}]}""",
                null,
            )
            else -> HttpResult(404u, """{"error":"","code":"not_found"}""", null)
        }
    }

    @Before
    fun start() {
        val lib = System.getProperty("uniffi.component.calzone_ffi.libraryOverride")?.let(::File)
        assumeTrue("host libcalzone_ffi.so missing (make core)", lib?.isFile == true)
        CalendarRequests.taken()
        val app: Application = RuntimeEnvironment.getApplication()
        val core = Core(Files.createTempDirectory("cz").resolve("store.db").toString())
        core.signIn(server, Link("https://calzone.example.com", "czl_x"), "JVM test")
        core.sync(server)
        val prefs = PrefsStore(app)
        val bridges = Bridges(core, CalendarBridge(app, core), ContactsBridge(app, core))
        val reminders = Reminders(app, core, prefs)
        val runner = SyncRunner(app, core, Session(app, Plain), bridges, prefs, reminders)
        vm = CalendarViewModel(app, core, runner, prefs, bridges, SavedStateHandle(), reminders)
        until("a calendar to write in") { vm.ui.value.writable.isNotEmpty() }
        vm.newEvent(null)
    }

    /** Or it would take the next test's request. */
    @After
    fun stop() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
    }

    /** Waits for the view model's own thread hops. */
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(what, ok())
    }

    private fun type() = vm.change(vm.ui.value.editor!!.draft.copy(title = "Dentist"))

    @Test
    fun keepEditingKeepsEveryWord() {
        type()
        CalendarRequests.send(Request.Open(Target("cal", "other.ics", null)))
        until("the question") { vm.ui.value.waiting != null }
        assertEquals("Dentist", vm.ui.value.editor?.draft?.title)
        vm.discardFor(go = false)
        assertNull(vm.ui.value.waiting)
        assertNull("the notification's event stays closed", vm.ui.value.sheet)
        assertEquals("Dentist", vm.ui.value.editor?.draft?.title)
    }

    @Test
    fun discardGoesWhereItWasAsked() {
        type()
        CalendarRequests.send(Request.Day(day))
        until("the question") { vm.ui.value.waiting != null }
        vm.discardFor(go = true)
        assertNull(vm.ui.value.editor)
        assertNull(vm.ui.value.waiting)
        assertEquals(day, vm.ui.value.anchor)
    }

    @Test
    fun anUntouchedEditorMakesWayAtOnce() {
        CalendarRequests.send(Request.Day(day))
        until("the day") { vm.ui.value.anchor == day }
        assertNull(vm.ui.value.editor)
        assertNull(vm.ui.value.waiting)
    }
}

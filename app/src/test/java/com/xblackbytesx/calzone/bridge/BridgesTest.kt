package com.xblackbytesx.calzone.bridge

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteQueryBuilder
import android.net.Uri
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.core.Link
import com.xblackbytesx.calzone.prefs.Prefs
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uniffi.calzone_ffi.HttpResult
import uniffi.calzone_ffi.HttpTransport
import android.accounts.Account as AndroidAccount

/** As much of Android's contacts as the bridge uses: tables, and batches that are applied whole or not at all. */
class FakeContacts : ContentProvider() {
    private lateinit var db: SQLiteDatabase

    /** Runs once, before the next batch. */
    var beforeBatch: ((SQLiteDatabase) -> Unit)? = null

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        db.execSQL(
            "CREATE TABLE raw_contacts (_id INTEGER PRIMARY KEY, account_name, account_type, sourceid, sync1, sync2, sync3, " +
                "raw_contact_is_read_only, dirty INTEGER DEFAULT 0, deleted INTEGER DEFAULT 0)",
        )
        val columns = (1..15).joinToString(", ") { "data$it" }
        db.execSQL("CREATE TABLE data (_id INTEGER PRIMARY KEY, raw_contact_id INTEGER, mimetype, $columns)")
        db.execSQL(
            "CREATE TABLE groups (_id INTEGER PRIMARY KEY, account_name, account_type, title, sourceid, sync1, group_visible, should_sync, " +
                "dirty INTEGER DEFAULT 0, deleted INTEGER DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE settings (account_name, account_type, ungrouped_visible, should_sync)")
        return true
    }

    private fun where(uri: Uri, selection: String?): String? {
        val id = uri.pathSegments.getOrNull(1) ?: return selection
        return "_id = $id" + (selection?.let { " AND ($it)" } ?: "")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
        SQLiteQueryBuilder().apply { tables = uri.pathSegments[0] }
            .query(db, projection, where(uri, selection), args, null, null, order)

    override fun insert(uri: Uri, values: ContentValues?): Uri = ContentUris.withAppendedId(uri, db.insertOrThrow(uri.pathSegments[0], null, values))

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
        db.update(uri.pathSegments[0], values, where(uri, selection), args)

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
        db.delete(uri.pathSegments[0], where(uri, selection), args)

    override fun getType(uri: Uri): String? = null

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        beforeBatch?.also { beforeBatch = null }?.invoke(db)
        db.beginTransaction()
        try {
            return super.applyBatch(operations).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    /** Every contact by name, with its phone numbers. */
    fun phones(): Map<String, List<String>> {
        val out = mutableMapOf<String, List<String>>()
        db.rawQuery(
            "SELECT n.data1, group_concat(p.data1) FROM raw_contacts r " +
                "LEFT JOIN data n ON n.raw_contact_id = r._id AND n.mimetype LIKE '%/name' " +
                "LEFT JOIN data p ON p.raw_contact_id = r._id AND p.mimetype LIKE '%/phone_v2' GROUP BY r._id",
            null,
        ).use { c -> while (c.moveToNext()) out[c.getString(0) ?: "?"] = c.getString(1)?.split(',').orEmpty() }
        return out
    }
}

/** The contacts bridge on the REAL core and a made-up contacts provider: no change from the server may get lost on the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BridgesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val account = AndroidAccount("mila@example.com", "test")
    private val cards = mutableListOf<Pair<String, String>>()
    private lateinit var contacts: FakeContacts
    private lateinit var core: Core
    private lateinit var bridges: Bridges

    /** The household's server: one address book, and what is in [cards]. */
    private val server = object : HttpTransport {
        override fun send(method: String, path: String, body: String?): HttpResult {
            val answer = when {
                path.endsWith("/link") -> """{"token":"czd_x","account":{"name":"mila","display_name":"Mila","device":"d","device_label":"JVM","push":false,"push_hosts":[]}}"""
                path.endsWith("/collections") ->
                    """{"collections":[{"id":"book","kind":"addressbook","owner":"mila","owner_name":"Mila","name":"Contacts","description":"",
                        "components":[],"access":"owner","read_only":false,"subscribed":false,"state":${cards.size},"mine":{"hidden":false}}]}"""
                "/changes" in path -> {
                    val since = path.substringAfter("since=", "0").substringBefore('&').toInt()
                    val changes = cards.withIndex().drop(since).joinToString(",") { (i, c) ->
                        val vcard = "BEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:${c.first}\\r\\nN:;${c.first};;;\\r\\nFN:${c.first}\\r\\nTEL;TYPE=CELL:${c.second}\\r\\nEND:VCARD\\r\\n"
                        """{"name":"${c.first}.vcf","revision":${i + 1},"body":"$vcard"}"""
                    }
                    """{"collection":"book","since":$since,"state":${cards.size},"more":false,"changes":[$changes]}"""
                }
                else -> return HttpResult(404u, """{"error":"","code":"not_found"}""", null)
            }
            return HttpResult(200u, answer, null)
        }
    }

    @Before
    fun start() {
        val lib = System.getProperty("uniffi.component.calzone_ffi.libraryOverride")?.let(::File)
        assumeTrue("host libcalzone_ffi.so missing (make core)", lib?.isFile == true)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        contacts = Robolectric.buildContentProvider(FakeContacts::class.java).create("com.android.contacts").get()
        core = Core(Files.createTempDirectory("cz").resolve("store.db").toString())
        core.signIn(server, Link("https://calzone.example.com", "czl_x"), "JVM test")
        bridges = Bridges(core, CalendarBridge(app, core), ContactsBridge(app, core))
        // Whatever an earlier test's bridge remembered.
        runBlocking { ContactsBridge(app, core).forget() }
    }

    private fun sync() = runBlocking {
        core.sync(server)
        bridges.inbound(account, Prefs())
    }

    @Test
    fun aContactBeingEditedDoesNotKeepANewOneOut() {
        cards += "Anna" to "1"
        sync()
        assertEquals(mapOf("Anna" to listOf("1")), contacts.phones())

        cards += "Anna" to "2"
        cards += "Bram" to "3"
        // Someone starts editing Anna after the bridge looked: its batch cannot go in whole.
        contacts.beforeBatch = { it.execSQL("UPDATE raw_contacts SET dirty = 1 WHERE sourceid = 'Anna.vcf'") }
        sync()
        assertEquals("Anna is left alone, Bram is there", mapOf("Anna" to listOf("1"), "Bram" to listOf("3")), contacts.phones())
    }

    @Test
    fun aChangeAndroidFailedToTakeComesWithTheNextRun() {
        cards += "Anna" to "1"
        sync()
        cards += "Bram" to "3"
        contacts.beforeBatch = { error("the contacts provider died") }
        sync()
        assertEquals(setOf("Anna"), contacts.phones().keys)
        sync()
        assertEquals(mapOf("Anna" to listOf("1"), "Bram" to listOf("3")), contacts.phones())
    }
}

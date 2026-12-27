package com.xblackbytesx.calzone.sync

import android.accounts.Account
import android.content.SyncResult
import android.os.Bundle
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import android.provider.ContactsContract
import com.xblackbytesx.calzone.bridge.FakeContacts
import org.robolectric.Robolectric

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdaptersTest {
    /** Android calls a sync off by interrupting its thread; an exception there would end the app. */
    @Test
    fun aSyncAndroidCallsOffEndsQuietly() {
        val app = RuntimeEnvironment.getApplication()
        Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY)
        val client = app.contentResolver.acquireContentProviderClient(ContactsContract.AUTHORITY)!!
        val result = SyncResult()
        Thread.currentThread().interrupt()
        try {
            EngineSyncAdapter(app).onPerformSync(Account("a", "t"), Bundle.EMPTY, ContactsContract.AUTHORITY, client, result)
        } finally {
            Thread.interrupted()
        }
        assertFalse(result.hasError())
    }
}

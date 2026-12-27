package com.xblackbytesx.calzone.push

import android.app.Activity
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.xblackbytesx.calzone.account.Session
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.core.CoreError
import com.xblackbytesx.calzone.model.CzJson
import com.xblackbytesx.calzone.model.Notice
import com.xblackbytesx.calzone.sync.SyncWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Starting and stopping UnifiedPush (a distributor such as ntfy must be installed). */
object Push {
    fun available(context: Context): Boolean = UnifiedPush.getDistributors(context).isNotEmpty()

    /** Uses the distributor already chosen, or the phone's default; false when there is none. */
    fun enable(activity: Activity, done: (Boolean) -> Unit) {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            if (ok) UnifiedPush.register(activity)
            done(ok)
        }
    }

    fun disable(context: Context) {
        val _ = runCatching { UnifiedPush.unregister(context) }
    }

    fun enabled(context: Context): Boolean = UnifiedPush.getAckDistributor(context) != null

    /** After signing in again: the distributor hands the endpoint over once more, for the new token. */
    fun reregister(context: Context) {
        val _ = runCatching { UnifiedPush.register(context) }
    }
}

/**
 * UnifiedPush events (decision 16 in calzone-server). A new endpoint goes to
 * the server with its WebPush keys (the server encrypts to them and accepts
 * nothing else); a message that did not decrypt is dropped, so knowing the
 * endpoint is not enough to wake the phone. A message only says which
 * collections changed: it starts a sync, which fetches the rest.
 */
class PushReceiver : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet ?: return
        PushWorker.register(this, endpoint.url, keys.pubKey, keys.auth)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (!message.decrypted) return
        // Only a well-formed notice counts; its content is not needed beyond that.
        if (runCatching { CzJson.decodeFromString(Notice.serializer(), message.content.decodeToString()) }.isFailure) return
        SyncWorker.now(this)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {}

    override fun onUnregistered(instance: String) = PushWorker.unregister(this)
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PushEntry {
    fun core(): Core
    fun session(): Session
}

/**
 * Tells the server this phone's endpoint, or that it has none any more. The
 * distributor says it once, and the service that hears it may be gone a
 * moment later, so WorkManager carries it: once there is a network, and
 * again when the server does not answer. The last word replaces an earlier
 * one still waiting.
 */
class PushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val entry = EntryPointAccessors.fromApplication(applicationContext, PushEntry::class.java)
        val core = entry.core()
        val transport = entry.session().current()?.transport ?: return Result.success()
        val endpoint = inputData.getString(ENDPOINT)
        return withContext(Dispatchers.IO) {
            try {
                if (endpoint != null) {
                    core.registerPush(transport, endpoint, inputData.getString(KEY).orEmpty(), inputData.getString(AUTH).orEmpty())
                } else {
                    core.unregisterPush(transport)
                }
                core.refreshAccount(transport)
                Result.success()
            } catch (_: CoreError.Offline) {
                if (runAttemptCount < MAX_TRIES) Result.retry() else Result.failure()
            } catch (_: CoreError) {
                Result.failure()
            }
        }
    }

    companion object {
        private const val NAME = "push-endpoint"
        private const val ENDPOINT = "endpoint"
        private const val KEY = "key"
        private const val AUTH = "auth"
        private const val MAX_TRIES = 10

        fun register(context: Context, endpoint: String, key: String, auth: String) =
            enqueue(context, workDataOf(ENDPOINT to endpoint, KEY to key, AUTH to auth))

        fun unregister(context: Context) = enqueue(context, Data.EMPTY)

        private fun enqueue(context: Context, input: Data) {
            val request = OneTimeWorkRequestBuilder<PushWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(input)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

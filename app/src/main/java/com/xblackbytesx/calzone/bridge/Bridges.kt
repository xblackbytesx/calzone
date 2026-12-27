package com.xblackbytesx.calzone.bridge

import android.util.Log
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.prefs.Prefs
import android.accounts.Account as AndroidAccount

/**
 * One run's writes into Android, after the engine ran. An object that
 * cannot be written is logged and left out; anything thrown means Android
 * itself failed, and the bridge writes everything again next time.
 */
interface Pass {
    /** Mirror one object the server changed, when it is in one of this bridge's collections. */
    fun write(collection: String, name: String)

    /** Everything was written: remember what Android holds now. */
    suspend fun finish()
}

/** A bridge between the store and one of Android's providers. */
interface Mirror {
    fun permitted(): Boolean

    /** Android's edits since the last run into pending edits (before the engine runs). */
    fun outbound(a: AndroidAccount, prefs: Prefs)

    /** The collections this phone shows, and whatever must be written in full. */
    suspend fun begin(a: AndroidAccount, prefs: Prefs): Pass

    /** The next run writes everything again (no access now, or a run broke off). */
    suspend fun forget()
}

/**
 * Both bridges around every engine run (decisions 13 and 17): their
 * outbound halves before it, then one pass over the store's local change
 * log, each change handed to the bridge whose collection it is in. The log
 * is read once, so a bridge without access (or one that failed) writes
 * everything again on its next good run instead of missing a change. It is
 * forgotten only after both bridges finished: when the app is ended before
 * that, the next run reads the same changes again. A failure is logged
 * without content and never stops a sync.
 */
class Bridges(private val core: Core, calendar: CalendarBridge, contacts: ContactsBridge) {
    private val all: List<Mirror> = listOf(calendar, contacts)

    /** Both may write (the main screen asks until they may). */
    fun permitted(): Boolean = all.all { it.permitted() }

    fun outbound(a: AndroidAccount, prefs: Prefs) {
        for (m in all) if (m.permitted()) guarded(m) { m.outbound(a, prefs) }
    }

    suspend fun inbound(a: AndroidAccount, prefs: Prefs) {
        val passes = mutableMapOf<Mirror, Pass>()
        suspend fun failed(m: Mirror, e: Exception) {
            Log.w(TAG, "${m.javaClass.simpleName}: ${e.javaClass.simpleName}")
            passes -= m
            guarded(m) { m.forget() }
        }
        for (m in all) {
            if (!m.permitted()) {
                guarded(m) { m.forget() }
                continue
            }
            try {
                passes[m] = m.begin(a, prefs)
            } catch (e: Exception) {
                failed(m, e)
            }
        }
        var read = 0L
        while (true) {
            val changes = core.localChanges(read, 500)
            if (changes.isEmpty()) break
            for (ch in changes) {
                val name = ch.name ?: continue
                for ((m, p) in passes.toMap()) {
                    try {
                        p.write(ch.collection, name)
                    } catch (e: Exception) {
                        failed(m, e)
                    }
                }
            }
            read = changes.last().seq
        }
        for ((m, p) in passes.toMap()) {
            try {
                p.finish()
            } catch (e: Exception) {
                failed(m, e)
            }
        }
        core.forgetLocalChanges(read)
    }

    private inline fun guarded(m: Mirror, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "${m.javaClass.simpleName}: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "CalZoneBridge"

        /** Everything the main screen asks for at once. */
        val PERMISSIONS = CalendarBridge.PERMISSIONS + ContactsBridge.PERMISSIONS
    }
}

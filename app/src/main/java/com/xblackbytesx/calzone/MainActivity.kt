package com.xblackbytesx.calzone

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xblackbytesx.calzone.account.Session
import com.xblackbytesx.calzone.calendar.CalendarScreen
import com.xblackbytesx.calzone.calendar.CalendarRequests
import com.xblackbytesx.calzone.calendar.Intents
import com.xblackbytesx.calzone.calendar.requestOf
import com.xblackbytesx.calzone.reminders.Notices
import com.xblackbytesx.calzone.core.Core
import com.xblackbytesx.calzone.home.HomeScreen
import com.xblackbytesx.calzone.prefs.PrefsStore
import com.xblackbytesx.calzone.prefs.Theme
import com.xblackbytesx.calzone.signin.SignInScreen
import com.xblackbytesx.calzone.ui.CzTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var session: Session
    @Inject lateinit var prefs: PrefsStore

    /** A sign-in address opened from a camera app or browser. */
    private var link by mutableStateOf<String?>(null)

    /** The person asked to sign in again (signed out on the server). */
    private var signInAgain by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Reopened from the recent apps, Android sends the old intent again: it was handled then.
        val again = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState != null) {
            link = savedInstanceState.getString(LINK)
        } else if (!again) {
            link = linkOf(intent)
            opened(intent)
        }
        setContent {
            // Both read before anything is drawn, so a light theme does not start dark.
            val loaded by prefs.prefs.collectAsStateWithLifecycle(null)
            val signedIn by session.signedIn.collectAsStateWithLifecycle(null)
            val p = loaded ?: return@setContent
            val dark = when (p.theme) {
                Theme.DARK, Theme.BLACK -> true
                Theme.LIGHT -> false
                Theme.SYSTEM -> isSystemInDarkTheme()
            }
            // The bars' icons follow the app's theme, which need not be the phone's.
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            CzTheme(dark = dark, black = p.theme == Theme.BLACK) {
                when {
                    signedIn == null -> {}
                    signedIn == false || link != null || signInAgain -> SignInScreen(
                        link = link,
                        canGoBack = signedIn == true,
                        onBack = {
                            link = null
                            signInAgain = false
                        },
                        onDone = {
                            link = null
                            signInAgain = false
                        },
                    )
                    else -> {
                        // The calendar is the app; settings sit behind its button (decision 23).
                        var settings by rememberSaveable { mutableStateOf(false) }
                        // A notification, a widget or another app asked for the calendar.
                        val asked by CalendarRequests.requests.collectAsStateWithLifecycle()
                        LaunchedEffect(asked) { if (asked != null) settings = false }
                        if (settings) {
                            BackHandler { settings = false }
                            HomeScreen(onSignInAgain = { signInAgain = true }, onBack = { settings = false })
                        } else {
                            CalendarScreen(onOpenSettings = { settings = true })
                        }
                    }
                }
            }
        }
    }

    /** A sign-in address waiting for a yes survives a rotation. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(LINK, link)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        linkOf(intent)?.let { link = it }
        opened(intent)
    }

    /** A notification, a widget or another app (decision 34): handed to the calendar screen. */
    private fun opened(intent: Intent?) {
        val r = requestOf(intent) ?: return
        intent?.getIntExtra(Intents.EXTRA_NOTICE, 0)?.takeIf { it != 0 }?.let { Notices.cancel(this, it) }
        CalendarRequests.send(r)
    }

    private fun linkOf(intent: Intent?): String? = intent?.dataString?.takeIf { Core.link(it) != null }

    private companion object {
        const val LINK = "link"
    }
}

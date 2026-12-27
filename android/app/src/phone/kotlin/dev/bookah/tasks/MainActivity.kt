package dev.bookah.tasks

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.bookah.tasks.ui.AppRoot
import dev.bookah.tasks.ui.BookahTheme
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    /** The same ViewModel the screens use (one per activity), reachable from [onNewIntent]. */
    private val model: AppViewModel by viewModels { viewModelFactory { initializer { AppViewModel((application as BookahApp).graph) } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.screenCreatedAt = monotonicMs()
        enableEdgeToEdge()
        val graph = (application as BookahApp).graph
        // a link opens its task once: not again when the screen is rebuilt (rotation) or the app is reopened from Recents
        if (savedInstanceState == null) handleLink(intent)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalHost provides graph.host) {
                BookahTheme(state.prefs.themeId, state.prefs.appearance, artwork = if (state.prefs.artwork) Art.forMonth(LocalDate.now().monthValue) else null) {
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.onResume() }
                    // Android 13 and later ask once before notifications may show (the reminders need them)
                    val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
                    androidx.compose.runtime.LaunchedEffect(state.phase) {
                        if (state.phase == Phase.SignedIn && android.os.Build.VERSION.SDK_INT >= 33) {
                            val sp = getSharedPreferences("reminders", MODE_PRIVATE)
                            if (!sp.getBoolean("asked", false)) { sp.edit().putBoolean("asked", true).apply(); askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                        }
                    }
                    AppRoot(model, state)
                }
            }
        }
    }

    /** The app was already running (singleTask): a link from another app arrives here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /**
     * bookahtasks://task?uid=...&list=... from BookahCalendar (see [dev.bookah.tasks.data.TaskLinks]). Anything else, or junk, is ignored
     * quietly. The link is never logged or shown: the list address contains the user name.
     */
    private fun handleLink(i: Intent?) {
        if (i == null) return
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (i.action == ACTION_QUICK_ADD) {
            // from our ShareActivity (cleaned shared text) or the quick-settings tile (no text); the text is cleaned again here because
            // MainActivity is exported and any app could send this action
            fun extra(name: String) = runCatching { i.getStringExtra(name) }.getOrNull()
            val shared = if (extra(EXTRA_SHARED_TITLE) == null && extra(EXTRA_SHARED_URL) == null) null
                else dev.bookah.tasks.data.SharedText.of(extra(EXTRA_SHARED_TITLE), extra(EXTRA_SHARED_URL), extra(EXTRA_SHARED_NOTES))
            setIntent(Intent(this, MainActivity::class.java))          // handled: a rotation or Recents never opens the sheet again
            model.openShared(shared)
            return
        }
        if (i.action == ACTION_OPEN_TASK) {
            // a reminder notification was tapped (our own immutable PendingIntent): open that task with its reschedule sheet
            val href = i.getStringExtra("href"); val uid = i.getStringExtra("uid")
            setIntent(Intent(this, MainActivity::class.java))
            if (!href.isNullOrEmpty() && !uid.isNullOrEmpty()) model.openFromReminder(href, uid)
            return
        }
        if (i.action != Intent.ACTION_VIEW) return
        val link = dev.bookah.tasks.data.TaskLinks.parse(i.dataString)
        setIntent(Intent(this, MainActivity::class.java))          // handled: a later look at the intent finds nothing to open
        if (link != null) model.openLink(link)
    }
}

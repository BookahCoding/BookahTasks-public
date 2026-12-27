package dev.bookah.tasks

import androidx.compose.runtime.staticCompositionLocalOf
import dev.bookah.tasks.data.PlannedReminder
import java.util.Locale

/** What the app asks of the device it runs on. The phone and the Windows program each have one; everything else is shared. */
interface Host {
    val versionName: String

    /** "owner/name" of the releases, or empty: then the app never looks for updates. */
    val releasesRepo: String

    /** The Windows program: a permanent sidebar when there is room, buttons instead of swipes, and no phone-only words. */
    val isDesktop: Boolean

    /** Refreshing in the background, about every 15 minutes, from sign-in to sign-out. Stopping also drops a push that waits. */
    fun startBackgroundRefresh()
    fun stopBackgroundRefresh()

    /** Sends the queued changes ([AppGraph.pushQueued]) after [delaySeconds], as soon as there is a network. */
    fun pushSoon(delaySeconds: Long)

    /** Makes the device's reminders equal to [plan]. */
    fun scheduleReminders(plan: List<PlannedReminder>)
    fun remindersAllowed(): Boolean

    /** The tasks or the look changed: whatever shows them outside the app (the phone's widget) draws itself again. */
    fun tasksChanged()

    /** Opens a web address in the browser. Nothing happens when nothing can open it. */
    fun openLink(url: String)

    fun calendarInstalled(): Boolean
    fun openCalendar()

    /** A short message that goes away by itself; false when the device has none (then the app shows it in a dialog). */
    fun shortMessage(id: Int): Boolean
    fun crashLog(): String
    fun clearCrashLog()
}

val LocalHost = staticCompositionLocalOf<Host> { error("no host") }

/** The texts of the app in the current language, for code that is not a composable. */
interface Texts {
    val locale: Locale
    fun get(id: Int, vararg args: Any): String
    fun plural(id: Int, n: Int, vararg args: Any): String
}

/** Milliseconds of a clock that never jumps, for measuring how long something took. */
fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

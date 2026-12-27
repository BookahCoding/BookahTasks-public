package dev.bookah.tasks.desktop

import androidx.compose.runtime.mutableStateListOf
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import dev.bookah.tasks.AppGraph
import dev.bookah.tasks.CrashLog
import dev.bookah.tasks.Host
import dev.bookah.tasks.data.PlannedReminder
import dev.bookah.tasks.finishFromReminder
import dev.bookah.tasks.stillPlanned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI

/** Which reminders wait and which are due. Kept apart from the clock and the screen so that it can be tested. */
class ReminderQueue(startedAt: Long) {
    /** [at] is when it rings: the planned moment, or later after "+1 hour". */
    private class Entry(val r: PlannedReminder, val at: Long, val again: Boolean)
    private var waiting = emptyList<Entry>()
    private val done = HashSet<String>()
    private var last = startedAt

    /** A new plan holds only later reminders, so one that came due since the last look and has not rung yet stays. */
    @Synchronized fun plan(new: List<PlannedReminder>) {
        val keys = new.map { it.key }.toSet()
        waiting = new.filter { it.key !in done }.map { Entry(it, it.triggerAtMs, false) } + waiting.filter { it.again || it.r.key !in keys && it.at <= last + LATE }
    }

    @Synchronized fun again(r: PlannedReminder, at: Long) { waiting = waiting.filterNot { it.again && it.r.key == r.key } + Entry(r, at, true) }
    @Synchronized fun clear() { waiting = emptyList() }

    /** What came due. The caller still checks that each task would remind today as planned ([stillPlanned]). */
    @Synchronized fun due(now: Long): List<PlannedReminder> {
        last = now
        val (ripe, later) = waiting.partition { it.at <= now }
        waiting = later
        return ripe.sortedBy { it.at }.filter { it.again || done.add(it.r.key) }.map { it.r }
    }

    private companion object { const val LATE = 60_000L }
}

/** A reminder on the screen; [canFinish] is false on a read-only list. */
class Ringing(val r: PlannedReminder, val canFinish: Boolean)

class DesktopHost(private val dir: File, val pc: PcSettings, private val scope: CoroutineScope, /** False in a test folder. */ private val real: Boolean) : Host {
    lateinit var graph: AppGraph
    private val queue = ReminderQueue(System.currentTimeMillis())

    /** The reminders on the screen now, newest last. */
    val ringing = mutableStateListOf<Ringing>()

    override val versionName: String get() = System.getProperty("bookah.version") ?: "0.0.0"
    override val releasesRepo: String get() = System.getProperty("bookah.releases").orEmpty()
    override val isDesktop get() = true

    private var refresh: Job? = null
    override fun startBackgroundRefresh() {
        if (refresh?.isActive == true) return
        refresh = scope.launch(Dispatchers.Default) { while (true) { delay(15 * 60_000L); graph.backgroundRefresh() } }
    }

    private val pushes = ArrayList<Job>()
    private var retry: Job? = null

    /** One look at the queue for each change; without a connection one of them keeps trying, every minute. */
    override fun pushSoon(delaySeconds: Long) {
        synchronized(pushes) {
            pushes.removeAll { !it.isActive }
            pushes += scope.launch(Dispatchers.Default) { delay(delaySeconds * 1000); if (!graph.pushQueued()) keepTrying() }
        }
    }

    private fun keepTrying() = synchronized(pushes) {
        if (retry?.isActive != true) retry = scope.launch(Dispatchers.Default) { do delay(60_000L) while (!graph.pushQueued()) }
    }

    override fun stopBackgroundRefresh() {
        refresh?.cancel(); refresh = null
        synchronized(pushes) { pushes.forEach { it.cancel() }; pushes.clear(); retry?.cancel(); retry = null }
        queue.clear()
        ringing.clear()
    }

    /** Looks at the wall clock every few seconds: right after the PC wakes up, too. */
    fun startReminders() {
        scope.launch {
            while (true) {
                val due = queue.due(System.currentTimeMillis())
                if (due.isNotEmpty()) {
                    try { ring(due) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                }
                delay(5_000)
            }
        }
    }

    private suspend fun ring(due: List<PlannedReminder>) {
        val now = withContext(Dispatchers.IO) {
            val lists = graph.store.lists()
            due.filter { stillPlanned(graph, it) }.map { r -> Ringing(r, graph.store.objectByHref(r.href)?.let { o -> lists.firstOrNull { it.id == o.listId }?.editable } == true) }
        }
        if (pc.reminders && now.isNotEmpty()) {
            for (x in now) { ringing.removeAll { it.r.key == x.r.key }; ringing.add(x) }
            java.awt.Toolkit.getDefaultToolkit().beep()
        }
        withContext(Dispatchers.Default) { graph.rescheduleReminders() }          // makes room for the next ones
    }

    /** The buttons of a reminder; a refused change leaves it on the screen. */
    fun finish(x: Ringing, tomorrow: Boolean) { scope.launch { if (withContext(Dispatchers.IO) { graph.finishFromReminder(x.r, tomorrow) }) ringing.remove(x) } }
    fun later(x: Ringing) { ringing.remove(x); queue.again(x.r, System.currentTimeMillis() + 60 * 60_000L) }

    override fun scheduleReminders(plan: List<PlannedReminder>) = queue.plan(plan)
    override fun remindersAllowed() = pc.reminders
    override fun tasksChanged() {}

    // only web addresses: anything else in a task's text (a file, a program) is not opened
    override fun openLink(url: String) {
        val uri = runCatching { URI(url) }.getOrNull() ?: return
        if (uri.scheme?.lowercase() !in setOf("https", "http")) return
        runCatching { Desktop.getDesktop().browse(uri) }
    }

    /** Where BookahCalendar's installer said it put the program. */
    private fun calendar(): File? = if (!real) null else runCatching {
        Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\BookahCalendar", "DisplayIcon")
    }.getOrNull()?.let(::File)?.takeIf { it.isFile && it.name == "BookahCalendar.exe" }
    override fun calendarInstalled() = calendar() != null
    override fun openCalendar() { calendar()?.let { runCatching { ProcessBuilder(it.path).directory(it.parentFile).start() } } }

    override fun shortMessage(id: Int) = false
    override fun crashLog() = CrashLog.read(CrashLog.file(dir))
    override fun clearCrashLog() = CrashLog.clear(CrashLog.file(dir))
}

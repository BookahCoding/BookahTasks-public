package dev.bookah.tasks

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import dev.bookah.tasks.data.PlannedReminder
import dev.bookah.tasks.widget.WidgetRefresh

class PhoneHost(private val context: Context) : Host {
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val releasesRepo: String get() = BuildConfig.RELEASES_REPO
    override val isDesktop get() = false
    override fun startBackgroundRefresh() = RefreshWorker.schedule(context)
    override fun stopBackgroundRefresh() { RefreshWorker.cancel(context); PushWorker.cancel(context) }
    override fun pushSoon(delaySeconds: Long) = PushWorker.enqueue(context, delaySeconds)
    override fun scheduleReminders(plan: List<PlannedReminder>) = ReminderScheduler(context).reschedule(plan)
    override fun remindersAllowed() = ReminderNotifier.notificationsAllowed(context)
    override fun tasksChanged() = WidgetRefresh.request(context)
    override fun openLink(url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    private fun calendar() = runCatching { context.packageManager.getLaunchIntentForPackage("dev.bookah.calendar") }.getOrNull()
    override fun calendarInstalled() = calendar() != null
    override fun openCalendar() { calendar()?.let { i -> runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } }

    override fun shortMessage(id: Int): Boolean { Toast.makeText(context, id, Toast.LENGTH_LONG).show(); return true }
    override fun crashLog() = CrashLog.read(CrashLog.file(context.filesDir))
    override fun clearCrashLog() = CrashLog.clear(CrashLog.file(context.filesDir))
}

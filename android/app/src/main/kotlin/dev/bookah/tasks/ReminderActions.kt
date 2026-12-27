package dev.bookah.tasks

import dev.bookah.tasks.data.IcsPatcher
import dev.bookah.tasks.data.PlannedReminder
import dev.bookah.tasks.data.ReminderPlanner
import dev.bookah.tasks.data.Reschedule
import dev.bookah.tasks.data.RescheduleTarget
import dev.bookah.tasks.data.TaskCompletion
import dev.bookah.tasks.data.TaskParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** True when the task, as it is saved now, would still plan exactly this reminder (same kind and moment). Stale alarms and stale Done taps fail this. */
fun stillPlanned(graph: AppGraph, r: PlannedReminder): Boolean {
    val zone = ZoneId.systemDefault()
    val obj = graph.store.objectByHref(r.href) ?: return false
    val task = TaskParser.parse(obj, zone).firstOrNull { !it.isOccurrenceCopy && it.uid == r.uid } ?: return false
    return ReminderPlanner.plan(listOf(task), r.triggerAtMs - 1, zone).any { it.key == r.key }
}

/**
 * The buttons of a reminder: Done, or [tomorrow]. Under the same write lock as the screens, and only when the task still plans exactly this
 * reminder: a stale reminder, a vanished task or a task changed meanwhile only makes the reminder go away. False when the change was refused
 * (a task in conflict, or a next date that could not be worked out): then the reminder stays, so the task is not silently left undone.
 */
suspend fun AppGraph.finishFromReminder(r: PlannedReminder, tomorrow: Boolean): Boolean {
    try {
        writeLock.withLock {
            val obj = store.objectByHref(r.href)
            if (obj == null || !stillPlanned(this, r)) return@withLock
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            if (tomorrow) {
                // the same rule as "Tomorrow" in the reschedule sheet (which date moves, times kept, Someday left)
                val out = Reschedule.applyTo(obj.ics, RescheduleTarget.Tomorrow, LocalDate.now(zone), prefs.flow.first().eveningHour, zone)
                if (out != null) outbox.edit(r.href, IcsPatcher.touch(out, now))
            } else {
                // like ticking in the app: a repeating task moves on; finishing a parent also finishes its open subtasks
                if (TaskCompletion.tick(store, outbox, r.href, null, zone, now) is TaskCompletion.Outcome.Skipped) return false
            }
        }
        host.pushSoon(0)
        changed.tryEmit(Unit)
        host.tasksChanged()
        rescheduleReminders()
        return true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return false
    }
}

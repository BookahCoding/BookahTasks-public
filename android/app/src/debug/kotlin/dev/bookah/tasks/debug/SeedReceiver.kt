package dev.bookah.tasks.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.bookah.tasks.BookahApp

/**
 * `adb shell am broadcast -a dev.bookah.tasks.SEED -n dev.bookah.tasks/.debug.SeedReceiver --ei count 800`
 * Replaces the cache with generated tasks (three task lists and one event-only calendar) and a fake session, so the app opens straight
 * on Today. Syncing then fails (the fake server does not exist), which also tests the offline path: cached tasks stay.
 * Only the debug build contains this class.
 */
class SeedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = seedSampleData((context.applicationContext as BookahApp).graph, intent.getIntExtra("count", 60))
}

package dev.bookah.tasks

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import dev.bookah.tasks.data.KeystoreVault
import dev.bookah.tasks.data.SqliteTaskStore

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("prefs")

class BookahApp : Application() {
    val graph: AppGraph by lazy {
        val host = PhoneHost(this)
        AppGraph(host, SqliteTaskStore(this), KeystoreVault(this), PrefsStore(dataStore, host::tasksChanged))
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(CrashLog.file(filesDir))
        RefreshWorker.schedule(this)      // KEEP: an existing schedule is left alone; with nobody signed in a run does nothing
    }
}

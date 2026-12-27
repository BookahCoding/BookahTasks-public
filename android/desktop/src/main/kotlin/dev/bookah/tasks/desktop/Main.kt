package dev.bookah.tasks.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.bookah.tasks.*
import dev.bookah.tasks.data.Http
import dev.bookah.tasks.debug.FakeServer
import dev.bookah.tasks.debug.seedSampleData
import dev.bookah.tasks.data.PlannedReminder
import dev.bookah.tasks.data.ReminderKind
import dev.bookah.tasks.data.TaskLinks
import dev.bookah.tasks.data.TaskWhen
import dev.bookah.tasks.platform.appTexts
import dev.bookah.tasks.platform.Back
import dev.bookah.tasks.platform.stringResource
import dev.bookah.tasks.ui.AppRoot
import dev.bookah.tasks.ui.BookahTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.jetbrains.skia.Image
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Two running copies would write the same files, so a second start only brings the first window to the front (and hands over the link it was started with). */
private fun onlyOne(dir: File, link: String?): RandomAccessFile? {
    val f = RandomAccessFile(File(dir, "running.lock"), "rw")
    if (runCatching { f.channel.tryLock() }.getOrNull() != null) return f
    f.close()
    // written under another name first, so that the running copy never reads half of it
    val note = File(dir, "show.new")
    note.writeText(link.orEmpty())
    java.nio.file.Files.move(note.toPath(), File(dir, "show").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    return null
}

/** A second screen may be gone since the last time. */
private fun onScreen(w: List<Int>): Boolean {
    if (w[2] < 200 || w[3] < 150) return false
    val title = java.awt.Rectangle(w[0] + 40, w[1], w[2] - 80, 30)
    return java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { it.defaultConfiguration.bounds.intersection(title).let { r -> r.width > 80 && r.height > 15 } }
}

/** Everything that lives as long as the program. */
class Program(val dir: File, test: Boolean, sample: Boolean, val scope: CoroutineScope) {
    val pc = PcSettings(File(dir, "pc.properties"), real = !test)
    val host = DesktopHost(dir, pc, scope, real = !test)
    private val store = JdbcTaskStore(File(dir, "tasks.db"))
    val graph = AppGraph(host, store, WindowsVault(File(dir, "vault.properties")), PrefsStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job]))) { File(dir, "prefs.preferences_pb") }))

    init {
        host.graph = graph
        if (sample) {
            // made-up tasks and a server in memory: nothing goes to the network, whatever is clicked
            if (store.lists().isEmpty()) seedSampleData(graph, 60)
            val fake = FakeServer.from(store).also { FakeServer.current = it }
            graph.apiFactory = { fake }
        }
    }

    fun close() = store.close()
}

/** Keys for the lists themselves; never while a sheet, a page or a text field is in use. */
fun shortcut(e: KeyEvent, model: AppViewModel): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    if (e.key == Key.Escape) return Back.press()
    val s = model.state.value
    if (s.phase != Phase.SignedIn || s.quickAdd || s.conflicts.isNotEmpty() || s.confirmSignOut || s.message != null || Back.covered()) return false
    if (e.key == Key.F5) { model.refresh(); return true }
    if (e.isAltPressed) return false
    if (e.isCtrlPressed) {
        when (e.key) {
            Key.N -> { model.openTask(null); model.openQuickAdd(true) }
            Key.F -> { model.openTask(null); model.openSearch(true) }
            Key.Comma -> { model.openTask(null); model.openSettings(true) }
            Key.Z -> if (s.undo != null && s.openTask == null) model.undo() else return false
            else -> return false
        }
        return true
    }
    if (s.openTask != null || s.searchOpen || s.settingsOpen || s.reordering) return false
    when (e.key) {
        Key.N -> model.openQuickAdd(true)
        Key.One -> model.show(Screen.Schedule)
        Key.Two -> model.show(Screen.Today)
        Key.Three -> model.show(Screen.Inbox)
        Key.Four -> model.show(Screen.Upcoming)
        Key.Five -> model.show(Screen.Someday)
        Key.Six -> model.show(Screen.Waiting)
        Key.Seven -> model.show(Screen.Logbook)
        else -> return false
    }
    return true
}

fun main(args: Array<String>) {
    fun arg(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    AppGraph.screenCreatedAt = monotonicMs()
    // Direct3D keeps one processor core busy all the time with this PC's AMD driver, even with the window hidden (measured 26/12/2026), and a
    // program that waits in the tray all day must not. The pages are simple enough to be drawn without the graphics card. SKIKO_RENDER_API overrides it.
    if (System.getProperty("skiko.renderApi") == null) System.setProperty("skiko.renderApi", "SOFTWARE_FAST")
    // Tests give a folder of their own, so that they never touch the real calendars. --sample works only in such a folder.
    val test = "--data" in args
    val dir = File(arg("--data") ?: (System.getenv("LOCALAPPDATA") + "\\BookahTasks\\data")).apply { mkdirs() }
    // bookahtasks://task?... from BookahCalendar (the installer registers it): opens that task's page and never changes anything
    val link = args.firstOrNull { it.startsWith("bookahtasks:", ignoreCase = true) }?.take(4000)
    val lock = onlyOne(dir, link) ?: return
    CrashLog.install(CrashLog.file(dir))
    Http.USER_AGENT = "BookahTasks (Windows)"
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val program = Program(dir, test, test && "--sample" in args, scope)
    val host = program.host
    val pc = program.pc

    application {
        val model = remember { AppViewModel(program.graph).also { m -> host.startBackgroundRefresh(); host.startReminders(); TaskLinks.parse(link)?.let(m::openLink) } }
        val state by model.state.collectAsState()
        var shown by remember { mutableStateOf("--hidden" !in args || !pc.tray) }
        val old = remember { pc.window?.takeIf(::onScreen) }
        val at = rememberWindowState(
            if (old?.get(4) == 1) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = old?.let { WindowPosition(it[0].dp, it[1].dp) } ?: WindowPosition(Alignment.Center),
            size = old?.let { DpSize(it[2].dp, it[3].dp) } ?: DpSize(1120.dp, 820.dp),
        )
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(at.position, at.size, at.placement) }.collect { (pos, size, how) ->
                if (at.isMinimized || how == WindowPlacement.Fullscreen || !pos.isSpecified) return@collect
                val before = pc.window
                // a window that fills the screen keeps the place it goes back to
                val place = if (how == WindowPlacement.Maximized && before != null) before.take(4) else listOf(pos.x.value.toInt(), pos.y.value.toInt(), size.width.value.toInt(), size.height.value.toInt())
                pc.window = place + (if (how == WindowPlacement.Maximized) 1 else 0)
            }
        }
        var front by remember { mutableStateOf(0) }
        fun show() { shown = true; at.isMinimized = false; front++ }
        fun quit() { program.close(); lock.close(); exitApplication() }
        LaunchedEffect(Unit) { val f = File(dir, "show"); f.delete()
            while (true) {
                delay(700)
                if (!f.isFile) continue
                val text = runCatching { f.readText() }.getOrNull()?.take(4000)
                if (f.delete()) { show(); TaskLinks.parse(text)?.let(model::openLink) }
            }
         }
        val icon = remember { BitmapPainter(Image.makeFromEncoded(DesktopHost::class.java.getResourceAsStream("/icon.png")!!.use { it.readBytes() }).toComposeImageBitmap()) }

        if (pc.tray) Tray(icon, tooltip = "BookahTasks", onAction = ::show) {
            Item(stringResource(R.string.tray_open), onClick = ::show)
            Separator()
            Item(stringResource(R.string.tray_quit), onClick = ::quit)
        }

        Window({ if (pc.tray) shown = false else quit() }, at, visible = shown, title = "BookahTasks", icon = icon, onKeyEvent = { shortcut(it, model) }) {
            LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(420, 520) }
            LaunchedEffect(front) { if (front > 0) { window.toFront(); window.requestFocus() } }
            CompositionLocalProvider(LocalHost provides host) {
                BookahTheme(state.prefs.themeId, state.prefs.appearance, artwork = if (state.prefs.artwork) Art.forMonth(LocalDate.now().monthValue) else null) {
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.onResume() }
                    AppRoot(model, state)
                }
            }
        }

        if (host.ringing.isNotEmpty()) {
            val area = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            val n = minOf(host.ringing.size, 3)
            val h = 132 * n + 8
            val place = rememberWindowState(size = DpSize(380.dp, h.dp), position = WindowPosition((area.x + area.width - 396).dp, (area.y + area.height - h - 12).dp))
            LaunchedEffect(n) { place.size = DpSize(380.dp, h.dp); place.position = WindowPosition((area.x + area.width - 396).dp, (area.y + area.height - h - 12).dp) }
            // it never takes the keyboard from what is being typed elsewhere
            Window({ host.ringing.clear() }, place, title = "BookahTasks", icon = icon, undecorated = true, transparent = true, resizable = false, alwaysOnTop = true, focusable = false) {
                BookahTheme(state.prefs.themeId, state.prefs.appearance, artwork = if (state.prefs.artwork) Art.forMonth(LocalDate.now().monthValue) else null) {
                    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (x in host.ringing.takeLast(3)) ReminderCard(
                            x.r, x.canFinish, onOpen = { host.ringing.remove(x); show(); model.openFromReminder(x.r.href, x.r.uid) },
                            onDone = { host.finish(x, tomorrow = false) }, onLater = { host.later(x) }, onTomorrow = { host.finish(x, tomorrow = true) }, onDismiss = { host.ringing.remove(x) },
                        )
                    }
                }
            }
        }
    }
}

/** Why the reminder comes, in the words of the phone's notification. */
fun reminderText(r: PlannedReminder, texts: Texts): String {
    val at = Instant.ofEpochMilli(r.atMs).atZone(ZoneId.systemDefault())
    val time = DateTimeFormatter.ofPattern("HH:mm").format(at)
    fun whenText() = Words(texts).whenText(TaskWhen(at.toLocalDate(), if (r.dateOnly) null else at.toLocalTime().withSecond(0).withNano(0)), LocalDate.now())
    return when (r.kind) {
        ReminderKind.Start -> texts.get(if (r.dateOnly) R.string.notif_start_today else R.string.notif_start_now)
        ReminderKind.DueSoon -> texts.get(R.string.notif_due_soon, time)
        ReminderKind.DueToday -> texts.get(R.string.notif_due_today)
        ReminderKind.DueNow -> texts.get(R.string.notif_due_now, time)
        ReminderKind.Custom -> texts.get(R.string.notif_custom, time)
        ReminderKind.StartAt -> texts.get(R.string.notif_starts_when, whenText())
        ReminderKind.DueAt -> texts.get(R.string.notif_due_when, whenText())
    }
}

@Composable
fun ReminderCard(r: PlannedReminder, canFinish: Boolean, onOpen: () -> Unit, onDone: () -> Unit, onLater: () -> Unit, onTomorrow: () -> Unit, onDismiss: () -> Unit) {
    Surface(onOpen, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.title.ifBlank { stringResource(R.string.untitled_task) }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.reminder_dismiss)) }
            }
            Text(reminderText(r, appTexts()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (canFinish) TextButton(onDone) { Text(stringResource(R.string.notif_done)) }
                TextButton(onLater) { Text(stringResource(R.string.notif_snooze)) }
                if (canFinish) TextButton(onTomorrow) { Text(stringResource(R.string.notif_tomorrow)) }
            }
        }
    }
}

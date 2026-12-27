import androidx.compose.ui.input.key.Key
import dev.bookah.tasks.Phase
import dev.bookah.tasks.Screen
import dev.bookah.tasks.data.OutboxState
import dev.bookah.tasks.data.PlannedReminder
import dev.bookah.tasks.data.ReminderPlanner
import dev.bookah.tasks.data.Task
import dev.bookah.tasks.data.TaskLinks
import dev.bookah.tasks.data.TaskWhen
import dev.bookah.tasks.debug.FakeServer
import dev.bookah.tasks.desktop.Ringing
import dev.bookah.tasks.desktop.reminderText
import dev.bookah.tasks.finishFromReminder
import dev.bookah.tasks.platform.DesktopTexts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/** Uses the program as a person would, on made-up tasks and a server in memory. SHOTS=<folder> also keeps pictures. */
class WholeProgramTest {
    @get:Rule val tmp = TemporaryFolder()
    private val before = Locale.getDefault()
    @Before fun english() = Locale.setDefault(Locale.UK)
    @After fun back() = Locale.setDefault(before)

    private val shots = System.getenv("SHOTS")?.let(::File)
    private fun Stage.pic(name: String) { shots?.let { shot(File(it, "$name.png")) } }
    private fun stage(dir: File = tmp.root.resolve("data"), w: Int = 1120, h: Int = 820) = Stage(dir, w, h).apply { until("the tasks") { state.phase == Phase.SignedIn && state.tasks.isNotEmpty() && !state.syncing } }
    private fun Stage.task(title: String): Task? = state.tasks.firstOrNull { it.title == title && !it.isOccurrenceCopy }
    private fun Stage.push() { runBlocking { assertTrue(program.graph.pushQueued()) }; settle(300) }
    private val server get() = FakeServer.current!!
    private fun onServer(title: String) = server.all().values.count { "SUMMARY:$title\r\n" in it }

    @Test fun addTickUndoDeleteOfflineAndRestart() {
        val dir = tmp.root.resolve("data")
        stage(dir).use { s ->
            s.key(Key.N)
            assertTrue(s.state.quickAdd)
            s.pic("add")
            s.type("What needs doing?", "Made with the keyboard tomorrow 10:00")
            s.pic("add-typed")
            s.click("Add")
            s.until("added") { s.task("Made with the keyboard") != null }
            assertFalse(s.state.quickAdd)
            assertEquals(TaskWhen(LocalDate.now().plusDays(1), LocalTime.of(10, 0)), s.task("Made with the keyboard")!!.start)
            s.push()
            assertEquals(1, onServer("Made with the keyboard"))

            // the round button of a mouse user: reschedule from the row, then undo
            val t = s.task("Made with the keyboard")!!
            s.on { it.openTask(t) }
            s.pic("task")
            s.key(Key.Escape)
            assertNull(s.state.openTask)
            s.on { it.toggle(t) }
            s.until("done") { s.task("Made with the keyboard")?.isOpen == false && s.state.undo != null }
            s.pic("done-bar")
            s.click("Undo")
            s.until("open again") { s.task("Made with the keyboard")?.isOpen == true }

            s.on { it.delete(s.task("Made with the keyboard")!!) }
            s.until("deleted") { s.task("Made with the keyboard") == null }
            s.key(Key.Z, ctrl = true)
            s.until("back") { s.task("Made with the keyboard") != null }

            // without a connection the change is kept and sent later
            server.offline = true
            s.on { it.setTitle(s.task("Made with the keyboard")!!, "Changed offline") }
            s.until("shown at once") { s.task("Changed offline") != null }
            runBlocking { assertFalse("asks to be tried again", s.program.graph.pushQueued()) }
            assertEquals(0, onServer("Changed offline"))
            assertEquals(OutboxState.Pending, s.program.graph.store.outboxAll().single().state)
        }
        server.offline = false
        stage(dir).use { s ->
            assertNotNull("kept over a restart", s.task("Changed offline"))
            s.until("sent by itself after the start") { s.program.graph.store.outboxAll().isEmpty() }
            assertTrue("sent: ${server.writes}", server.writes.count { it.startsWith("PUT") } == 1)
        }
    }

    @Test fun aRowIsRescheduledWithItsButton() = stage().use { s ->
        s.on { it.show(Screen.Today) }
        s.pic("today")
        val t = s.task("Water the plants")!!
        s.on { it.show(Screen.OneList(t.listId)) }
        s.pic("list")
        s.clickBeside("Water the plants", "Reschedule")
        assertTrue(s.texts().toString(), s.sees("Next week"))
        assertEquals("this evening is offered only before it begins", LocalTime.now().hour < s.state.prefs.eveningHour, s.sees("This evening"))
        s.pic("reschedule")
        s.key(Key.Two)
        assertTrue("letters and numbers wait while the choice is open", s.state.screen is Screen.OneList)
        s.key(Key.Escape)
        assertFalse(s.sees("Next week"))
        s.clickBeside("Water the plants", "Reschedule")
        s.click("Tomorrow")
        s.until("moved") { s.task("Water the plants")!!.start == TaskWhen(LocalDate.now().plusDays(1), null) }
    }

    @Test fun aConflictAsksAndKeepsBothIfWanted() = stage().use { s ->
        server.touch("Buy a spade")
        s.on { it.setTitle(s.task("Buy a spade")!!, "Buy a red spade") }
        runBlocking { s.program.graph.pushQueued() }
        s.until("the question") { s.state.conflicts.isNotEmpty() }
        s.pic("conflict")
        s.key(Key.N); assertFalse(s.state.quickAdd)
        s.click("Keep both")
        s.until("both") { s.state.conflicts.isEmpty() && s.task("Buy a red spade") != null && s.task("Buy a spade (changed elsewhere)") != null }
    }

    @Test fun screensKeysSearchSettings() = stage().use { s ->
        for ((k, v) in listOf(Key.One to Screen.Schedule, Key.Two to Screen.Today, Key.Three to Screen.Inbox, Key.Four to Screen.Upcoming, Key.Five to Screen.Someday, Key.Six to Screen.Waiting, Key.Seven to Screen.Logbook)) {
            s.key(k); assertEquals(v, s.state.screen); s.pic("screen-$v")
        }
        assertFalse("the sidebar replaces the menu button", s.sees("Open the menu"))
        s.key(Key.F, ctrl = true)
        assertTrue(s.state.searchOpen)
        s.on { it.setSearchQuery("δεη") }; s.settle(600)
        assertTrue(s.texts().any { it.startsWith("Πλήρωσε") })
        s.pic("search")
        s.key(Key.Comma, ctrl = true)
        assertTrue(s.state.settingsOpen && !s.state.searchOpen)
        assertTrue(s.sees("Reminders on this PC"))
        assertFalse(s.texts().any { "Xiaomi" in it })
        s.pic("settings")
        s.key(Key.Escape)
        assertFalse(s.state.settingsOpen)
    }

    @Test fun aLinkFromTheCalendarOpensItsTask() = stage().use { s ->
        val t = s.task("Dentist")!!
        val list = s.state.lists.first { it.id == t.listId }.href
        fun enc(x: String) = java.net.URLEncoder.encode(x, "UTF-8").replace("+", "%20")
        s.on { it.openLink(TaskLinks.parse("bookahtasks://task?uid=" + enc(t.uid) + "&list=" + enc(list))!!) }
        s.until("its page") { s.state.openTask?.uid == t.uid }
        s.on { it.openTask(null); it.openLink(TaskLinks.parse("bookahtasks://task?uid=nobody")!!) }
        s.until("said so") { s.state.message != null }
        s.click("OK")
        assertNull(s.state.message)
        s.on { it.openFromReminder(t.href, t.uid) }
        s.until("the page and the choice of days") { s.state.openTask?.uid == t.uid && s.sees("Next week") }
        s.pic("from-reminder")
    }

    /** A reminder that is due in a moment, on a made-up task. */
    private fun Stage.reminderOf(title: String): PlannedReminder {
        val now = java.time.Instant.now().atZone(ZoneId.systemDefault()).plusMinutes(2)
        on { it.setDates(task(title)!!, TaskWhen(now.toLocalDate(), now.toLocalTime().withSecond(0).withNano(0)), null) }
        settle(400)
        return ReminderPlanner.plan(listOf(task(title)!!), System.currentTimeMillis(), ZoneId.systemDefault()).first()
    }

    @Test fun theButtonsOfAReminder() = stage().use { s ->
        val r = s.reminderOf("Buy a spade")
        assertEquals("Starts now", reminderText(r, DesktopTexts))
        val x = Ringing(r, true)
        s.program.host.ringing.add(x)
        s.on { s.program.host.finish(x, tomorrow = true) }
        s.until("gone") { s.program.host.ringing.isEmpty() }
        assertEquals(LocalDate.now().plusDays(1), s.task("Buy a spade")!!.start!!.date)
        // the same reminder again is stale now: it changes nothing
        assertTrue(runBlocking { s.program.graph.finishFromReminder(r, tomorrow = false) })
        s.settle(300)
        assertTrue(s.task("Buy a spade")!!.isOpen)
        val again = s.reminderOf("Buy a spade")
        assertTrue(runBlocking { s.program.graph.finishFromReminder(again, tomorrow = false) })
        s.until("done") { s.task("Buy a spade")?.isOpen == false }
    }

    @Test fun signingOutWhileASyncRunsLeavesNothingBehind() = stage().use { s ->
        s.on { m -> m.refresh(); m.signOutNow() }
        runBlocking { s.program.graph.backgroundRefresh(); s.program.graph.pushQueued() }
        s.until("signed out") { s.state.phase == Phase.SignedOut && !s.state.signingIn }
        runBlocking { s.program.graph.backgroundRefresh() }
        s.settle(500)
        assertTrue(s.program.graph.store.lists().isEmpty() && s.program.graph.store.allObjects().isEmpty())
        assertNull(runBlocking { s.program.graph.sessions.load() })
        assertEquals(Phase.SignedOut, s.state.phase)
        s.pic("sign-in")
        s.click("Continue in the browser")
        assertNotNull("an empty address is refused at once", s.state.signInError)
        s.click("Use an app password instead")
        assertTrue(s.sees("App password"))
    }

    @Test fun narrowGreekAndDark() {
        stage(w = 460, h = 760).use { s -> s.pic("narrow"); assertTrue(s.sees("Open the menu")); s.click("Open the menu"); s.pic("narrow-menu") }
        Locale.setDefault(Locale.forLanguageTag("el-GR"))
        stage(tmp.root.resolve("greek")).use { s ->
            s.on { it.setAppearance(dev.bookah.tasks.design.Appearance.Dark) }
            s.pic("greek-dark")
            s.on { it.show(Screen.Today) }; s.pic("greek-dark-today")
        }
    }

    /** Drawn without the graphics card, a large window must still be quick enough: measured, not assumed. */
    @Test fun largeWindowIsQuickEnough() = stage(w = 2560, h = 1400).use { s ->
        for (v in listOf(Screen.Upcoming, Screen.Schedule)) {
            val times = s.framesWhile { it.show(v) }
            println("frames $v: median ${times.sorted()[times.size / 2]} ms, slowest ${times.max()} ms")
            assertTrue("$v: $times", times.sorted()[times.size / 2] < 50)
        }
    }
}

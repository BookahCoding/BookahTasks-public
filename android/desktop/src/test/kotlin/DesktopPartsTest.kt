import dev.bookah.tasks.R
import dev.bookah.tasks.data.*
import dev.bookah.tasks.desktop.JdbcTaskStore
import dev.bookah.tasks.desktop.ReminderQueue
import dev.bookah.tasks.desktop.WindowsVault
import dev.bookah.tasks.platform.DesktopTexts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Locale
import kotlin.random.Random

class DesktopPartsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The same random changes to the store in memory (which the shared tests use) and to the one on disk must leave the same content. */
    @Test fun theStoreOnDiskBehavesLikeTheOneInMemory() {
        for (seed in 1..12) {
            val r = Random(seed)
            val disk = JdbcTaskStore(tmp.newFile("s$seed.db"))
            val stores = listOf(MemoryTaskStore(), disk)
            repeat(80) { step ->
                val pick = r.nextInt(14)
                val n = r.nextInt(5)
                val bits = r.nextInt(16)
                val versions = stores.map { it.version() to it.eventsVersion() }
                val answers = stores.map { s ->
                    val id = s.lists().map { it.id }.sorted().getOrNull(n)
                    val some = (0..n).map { RemoteObject("/c/$id/o${(it * bits) % 11}", "e$step", "Γειά \"$it\" ; -- \r\n") }
                    when {
                        pick == 0 -> s.replaceLists((0..4).filter { bits shr it and 1 == 1 || it == 4 }.map { RemoteList("/c/$it/", "Name $step", if (n == 0) null else "#00000$n", n != 1, ListKind.entries[(n + it) % 3], (it * bits) % 7) })
                        pick == 11 -> s.outboxInsert(OutboxItem(0, OutboxKind.entries[n % 3], id ?: 1, "/c/x$bits", if (n == 0) null else "e$n", if (n == 1) null else "ics '$n'", 5L * step, after = if (n == 2) "/c/y" else null))
                        pick == 12 -> s.outboxAll().getOrNull(n)?.let { s.outboxUpdate(it.copy(state = OutboxState.entries[bits % 3], attempts = n, lastCode = 412, serverEtag = "s$n", serverIcs = if (n == 3) null else "their '$n'")) }
                        pick == 13 -> s.outboxAll().getOrNull(n)?.let { s.outboxRemove(it.id) }
                        id == null -> null
                        pick == 1 -> s.setVisible(id, bits % 2 == 0)
                        pick == 2 -> s.setSyncToken(id, if (n == 0) null else "t$step")
                        pick in 3..5 -> s.upsertObjects(id, some)
                        pick == 6 -> s.deleteObjects(id, listOf("/c/$id/o1", "/c/$id/o$bits"))
                        pick == 7 -> if (n == 4) s.clearObjects(id) else null
                        pick == 8 -> s.upsertEvents(id, some, some.mapIndexed { i, _ -> (10L * i) to (10L * i + bits) })
                        pick == 9 -> s.deleteEvents(id, listOf("/c/$id/o0", "/c/$id/o$bits"))
                        else -> s.setShowEvents(id, bits % 2 == 0)
                    }
                }
                assertEquals("seed $seed step $step", answers[0], answers[1])
                fun look(s: TaskStore) = listOf(s.lists(), s.allObjects().sortedBy { it.href }, s.outboxAll(), s.eventsTouching(5, 12).sortedBy { it.href },
                    s.lists().map { l -> listOf(s.eventObjects(l.id).sortedBy { it.href }, s.eventEtags(l.id), s.objectCount(l.id), s.objects(l.id).sortedBy { it.href }) })
                assertEquals("seed $seed step $step", look(stores[0]), look(stores[1]))
                // the screens read again only when the version moved: both must move for the same changes
                if (pick != 0) assertEquals("seed $seed step $step pick $pick", 1, stores.zip(versions).map { (s, v) -> (s.version() != v.first) to (s.eventsVersion() != v.second) }.distinct().size)
            }
            disk.close()
        }
    }

    @Test fun theStoreKeepsItsContentAndAFailedChangeLeavesNothingBehind() {
        val f = tmp.newFile("keep.db")
        JdbcTaskStore(f).use { s ->
            s.upsertObjects(s.replaceLists(listOf(RemoteList("/a/", "A", "#1", true, ListKind.Tasks, 0))).single().id, listOf(RemoteObject("/a/1", "e", "x")))
            s.outboxInsert(OutboxItem(0, OutboxKind.Edit, 1, "/a/1", "e", "y", 7))
        }
        JdbcTaskStore(f).use { s ->
            assertEquals("x", s.objectByHref("/a/1")!!.ics)
            assertEquals("y", s.outboxAll().single().ics)
            val v = s.version()
            @Suppress("UNCHECKED_CAST") val bad = listOf(RemoteObject("/a/2", "e", "y"), null) as List<RemoteObject>
            assertTrue(runCatching { s.upsertObjects(1, bad) }.isFailure)
            assertNull(s.objectByHref("/a/2"))
            assertEquals(v, s.version())
            s.clearAll()
            assertTrue(s.lists().isEmpty() && s.allObjects().isEmpty() && s.outboxAll().isEmpty())
        }
    }

    @Test fun secretsAreUnreadableInTheFile() = runBlocking {
        val f = tmp.root.resolve("vault.properties")
        val v = WindowsVault(f)
        v.put("secret", "made-up-παράδειγμα"); v.put("user", "tester")
        assertEquals("made-up-παράδειγμα", WindowsVault(f).get("secret"))
        assertFalse("made-up" in f.readText() || "tester" in f.readText())
        v.remove("secret")
        assertNull(v.get("secret"))
        assertEquals("tester", v.get("user"))
        f.writeText("user=damaged")
        assertNull(v.get("user"))
    }

    private fun rem(key: String, at: Long) = PlannedReminder(key, at, ReminderKind.Start, key, "/a/$key", key, at, false)

    @Test fun remindersRingOnceAndSurviveANewPlan() {
        val q = ReminderQueue(0)
        q.plan(listOf(rem("a|1000", 1000), rem("b", 90_000_000)))
        assertTrue(q.due(500).isEmpty())
        q.plan(listOf(rem("b", 90_000_000)))                          // made at 1001: "a" is in the past for it and has not rung yet
        assertEquals(listOf("a|1000"), q.due(1500).map { it.key })
        q.plan(listOf(rem("a|1000", 1000)))
        assertTrue(q.due(1600).isEmpty())
        q.plan(listOf(rem("a|5000", 5000)))                           // the task was moved: it rings again
        assertEquals(1, q.due(6000).size)
    }

    @Test fun aVanishedReminderDoesNotRingAndOneMoreHourDoes() {
        val q = ReminderQueue(0)
        q.plan(listOf(rem("gone", 90_000_000)))
        q.plan(emptyList())
        q.plan(listOf(rem("s", 1000)))
        assertEquals(1, q.due(1000).size)
        q.again(rem("s", 1000), 5000)
        q.plan(emptyList())
        assertTrue(q.due(4000).isEmpty())
        assertEquals(listOf("s"), q.due(5000).map { it.key })
        q.again(rem("s", 1000), 9000)                                 // again and again
        assertEquals(listOf("s"), q.due(9000).map { it.key })
        assertTrue(q.due(100_000_000).isEmpty())
    }

    @Test fun everyTextExistsInBothLanguages() {
        val before = Locale.getDefault()
        try {
            for (lang in listOf("en", "el")) {
                Locale.setDefault(Locale.forLanguageTag(lang))
                for (f in R.string::class.java.declaredFields.filter { it.type == Int::class.javaPrimitiveType && '$' !in it.name && it.name !in setOf("settings_sync_note", "pc_reminders_hint") }) {
                    val s = DesktopTexts.get(f.getInt(null))
                    assertTrue(f.name, s.isNotBlank())
                    assertFalse("${f.name}: $s", Regex("(?i)phone|xiaomi|τηλ[εέ]φων").containsMatchIn(s))
                }
                for (f in R.plurals::class.java.declaredFields.filter { it.type == Int::class.javaPrimitiveType && '$' !in it.name }) for (n in 1..2) assertTrue(f.name, DesktopTexts.plural(f.getInt(null), n, n, 3, 4).isNotBlank())
            }
            assertEquals("Άνοιγμα", DesktopTexts.get(R.string.reminder_open))
        } finally { Locale.setDefault(before) }
    }
}

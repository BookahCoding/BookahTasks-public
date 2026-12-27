package dev.bookah.tasks.desktop

import dev.bookah.tasks.data.*
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.concurrent.atomic.AtomicLong

/**
 * The PC's copy of the lists: the same SQLite tables as on the phone (SqliteTaskStore, version 4). One connection, one caller at a time;
 * the lock is the store object itself, which the sync also holds around its own read-then-write steps.
 */
class JdbcTaskStore(file: File) : TaskStore, AutoCloseable {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath)
    private val ver = AtomicLong(0)
    private val evVer = AtomicLong(0)

    init {
        db.createStatement().use { s ->
            s.execute("PRAGMA journal_mode=WAL")
            s.execute("PRAGMA synchronous=NORMAL")
            s.execute(
                "CREATE TABLE IF NOT EXISTS lists(id INTEGER PRIMARY KEY AUTOINCREMENT, href TEXT NOT NULL UNIQUE, name TEXT NOT NULL, " +
                    "color TEXT NOT NULL, kind INTEGER NOT NULL, editable INTEGER NOT NULL, visible INTEGER NOT NULL, sync_token TEXT, sort INTEGER NOT NULL, " +
                    "show_events INTEGER NOT NULL DEFAULT 1)",
            )
            s.execute("CREATE TABLE IF NOT EXISTS objects(href TEXT PRIMARY KEY, list_id INTEGER NOT NULL, etag TEXT NOT NULL, ics TEXT NOT NULL)")
            s.execute("CREATE INDEX IF NOT EXISTS objects_list ON objects(list_id)")
            s.execute(
                "CREATE TABLE IF NOT EXISTS outbox(id INTEGER PRIMARY KEY AUTOINCREMENT, kind INTEGER NOT NULL, list_id INTEGER NOT NULL, href TEXT NOT NULL, " +
                    "base_etag TEXT, ics TEXT, created_at INTEGER NOT NULL, attempts INTEGER NOT NULL, state INTEGER NOT NULL, last_code INTEGER NOT NULL, " +
                    "server_etag TEXT, server_ics TEXT, after_href TEXT)",
            )
            s.execute("CREATE TABLE IF NOT EXISTS events(href TEXT PRIMARY KEY, list_id INTEGER NOT NULL, etag TEXT NOT NULL, ics TEXT NOT NULL, span_from INTEGER NOT NULL, span_to INTEGER NOT NULL)")
            s.execute("CREATE INDEX IF NOT EXISTS events_list ON events(list_id)")
            s.execute("CREATE INDEX IF NOT EXISTS events_span ON events(span_to, span_from)")
            s.execute("PRAGMA user_version=4")
        }
    }

    private fun PreparedStatement.fill(args: Array<out Any?>) = args.forEachIndexed { i, a -> setObject(i + 1, a) }
    private fun run(sql: String, vararg args: Any?) = db.prepareStatement(sql).use { it.fill(args); it.executeUpdate() }
    private fun <T> list(sql: String, vararg args: Any?, row: (ResultSet) -> T): List<T> =
        db.prepareStatement(sql).use { s -> s.fill(args); s.executeQuery().use { r -> buildList { while (r.next()) add(row(r)) } } }
    private fun <T> each(sql: String, items: List<T>, args: (Int, T) -> Array<out Any?>) =
        db.prepareStatement(sql).use { s -> items.forEachIndexed { i, x -> s.fill(args(i, x)); s.addBatch() }; s.executeBatch() }

    @Synchronized private fun <T> read(block: () -> T): T = block()

    /** All of [block] or nothing of it, then a new version of the tasks, of the events, or of both. */
    @Synchronized private fun <T> write(tasks: Boolean = true, events: Boolean = false, block: () -> T): T {
        db.autoCommit = false
        try {
            val r = block()
            db.commit()
            if (tasks) ver.incrementAndGet()
            if (events) evVer.incrementAndGet()
            return r
        } catch (e: Throwable) {
            db.rollback()
            throw e
        } finally {
            db.autoCommit = true
        }
    }

    private fun Boolean.n() = if (this) 1 else 0

    override fun replaceLists(remote: List<RemoteList>): List<TaskList> = write(events = true) {
        val known = lists().associateBy { it.href }
        for (r in remote) {
            val old = known[r.href]
            if (old == null) {
                run("INSERT INTO lists(href,name,color,kind,editable,visible,sort) VALUES(?,?,?,?,?,1,?)", r.href, r.name, r.colorHex ?: DEFAULT_COLOR, r.kind.ordinal, r.canWrite.n(), r.order)
                continue
            }
            run("UPDATE lists SET name=?, color=?, kind=?, editable=?, sort=? WHERE id=?", r.name, r.colorHex ?: old.colorHex, r.kind.ordinal, r.canWrite.n(), r.order, old.id)
            // a calendar that starts or stops holding tasks: its rows belong in the other table now, so the old ones go and a full fetch follows
            if (old.kind != r.kind && (old.kind == ListKind.Events || r.kind == ListKind.Events)) {
                run("UPDATE lists SET sync_token=NULL WHERE id=?", old.id)
                run("DELETE FROM objects WHERE list_id=?", old.id)
                run("DELETE FROM events WHERE list_id=?", old.id)
            }
        }
        val keep = remote.map { it.href }.toSet()
        for (old in known.values) if (old.href !in keep) {
            for (t in listOf("objects", "events", "outbox")) run("DELETE FROM $t WHERE list_id=?", old.id)
            run("DELETE FROM lists WHERE id=?", old.id)
        }
        lists()
    }

    override fun lists(): List<TaskList> = read {
        list("SELECT id, href, name, color, kind, editable, visible, sync_token, sort, show_events FROM lists ORDER BY sort, id") { r ->
            TaskList(
                id = r.getLong(1), href = r.getString(2), name = r.getString(3), colorHex = r.getString(4), kind = ListKind.entries[r.getInt(5)],
                editable = r.getInt(6) == 1, visible = r.getInt(7) == 1, syncToken = r.getString(8), order = r.getInt(9), showEvents = r.getInt(10) == 1,
            )
        }
    }

    override fun setVisible(listId: Long, visible: Boolean) { write { run("UPDATE lists SET visible=? WHERE id=?", visible.n(), listId) } }
    override fun setSyncToken(listId: Long, token: String?) { write(tasks = false) { run("UPDATE lists SET sync_token=? WHERE id=?", token, listId) } }

    private fun stored(sql: String, vararg args: Any?) = read { list("SELECT href, list_id, etag, ics FROM $sql", *args) { StoredObject(it.getString(1), it.getLong(2), it.getString(3), it.getString(4)) } }
    override fun objects(listId: Long) = stored("objects WHERE list_id=?", listId)
    override fun allObjects() = stored("objects")
    override fun objectByHref(href: String) = stored("objects WHERE href=?", href).firstOrNull()
    override fun upsertObjects(listId: Long, objects: List<RemoteObject>) {
        write { each("INSERT OR REPLACE INTO objects(href,list_id,etag,ics) VALUES(?,?,?,?)", objects) { _, o -> arrayOf<Any?>(o.href, listId, o.etag, o.ics) } }
    }
    override fun deleteObjects(listId: Long, hrefs: List<String>) { write { each("DELETE FROM objects WHERE href=? AND list_id=?", hrefs) { _, h -> arrayOf<Any?>(h, listId) } } }
    override fun clearObjects(listId: Long) { write { run("DELETE FROM objects WHERE list_id=?", listId) } }
    override fun objectCount(listId: Long): Int = read { list("SELECT COUNT(*) FROM objects WHERE list_id=?", listId) { it.getInt(1) }.first() }

    override fun outboxAll(): List<OutboxItem> = read {
        list("SELECT id, kind, list_id, href, base_etag, ics, created_at, attempts, state, last_code, server_etag, server_ics, after_href FROM outbox ORDER BY id") { r ->
            OutboxItem(
                id = r.getLong(1), kind = OutboxKind.entries[r.getInt(2)], listId = r.getLong(3), href = r.getString(4), baseEtag = r.getString(5), ics = r.getString(6),
                createdAtMs = r.getLong(7), attempts = r.getInt(8), state = OutboxState.entries[r.getInt(9)], lastCode = r.getInt(10),
                serverEtag = r.getString(11), serverIcs = r.getString(12), after = r.getString(13),
            )
        }
    }

    private fun values(i: OutboxItem) = arrayOf<Any?>(i.kind.ordinal, i.listId, i.href, i.baseEtag, i.ics, i.createdAtMs, i.attempts, i.state.ordinal, i.lastCode, i.serverEtag, i.serverIcs, i.after)
    override fun outboxInsert(item: OutboxItem): Long = write {
        run("INSERT INTO outbox(kind,list_id,href,base_etag,ics,created_at,attempts,state,last_code,server_etag,server_ics,after_href) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", *values(item))
        list("SELECT last_insert_rowid()") { it.getLong(1) }.first()
    }
    override fun outboxUpdate(item: OutboxItem) {
        write { run("UPDATE outbox SET kind=?,list_id=?,href=?,base_etag=?,ics=?,created_at=?,attempts=?,state=?,last_code=?,server_etag=?,server_ics=?,after_href=? WHERE id=?", *values(item), item.id) }
    }
    override fun outboxRemove(id: Long) { write { run("DELETE FROM outbox WHERE id=?", id) } }

    override fun version() = ver.get()
    override fun clearAll() { write(events = true) { for (t in listOf("objects", "events", "outbox", "lists")) run("DELETE FROM $t") } }

    // events of event-only calendars, for the day strip
    override fun setShowEvents(listId: Long, show: Boolean) { write(tasks = false, events = true) { run("UPDATE lists SET show_events=? WHERE id=?", show.n(), listId) } }
    override fun eventObjects(listId: Long) = stored("events WHERE list_id=?", listId)
    override fun eventsTouching(fromDay: Long, toDay: Long) = stored("events WHERE span_to>=? AND span_from<=?", fromDay, toDay)
    override fun eventEtags(listId: Long): Map<String, String> = read { list("SELECT href, etag FROM events WHERE list_id=?", listId) { it.getString(1) to it.getString(2) }.toMap() }
    override fun upsertEvents(listId: Long, objects: List<RemoteObject>, spans: List<Pair<Long, Long>>?) {
        val days = spans ?: objects.map { EventSpan.of(it.ics) }          // worked out outside the lock: parsing takes a moment
        write(tasks = false, events = true) {
            each("INSERT OR REPLACE INTO events(href,list_id,etag,ics,span_from,span_to) VALUES(?,?,?,?,?,?)", objects) { i, o -> arrayOf<Any?>(o.href, listId, o.etag, o.ics, days[i].first, days[i].second) }
        }
    }
    override fun deleteEvents(listId: Long, hrefs: List<String>) { write(tasks = false, events = true) { each("DELETE FROM events WHERE href=? AND list_id=?", hrefs) { _, h -> arrayOf<Any?>(h, listId) } } }
    override fun clearEvents(listId: Long) { write(tasks = false, events = true) { run("DELETE FROM events WHERE list_id=?", listId) } }
    override fun eventsVersion() = evVer.get()

    override fun close() = read { db.close() }
}

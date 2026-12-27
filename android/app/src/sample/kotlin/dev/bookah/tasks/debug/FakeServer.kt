package dev.bookah.tasks.debug

import dev.bookah.tasks.data.*
import java.io.IOException

/** A Nextcloud in memory for trying the app: it starts with a copy of what is saved, checks ETags like the real one, and can be offline. */
class FakeServer(private val lists: List<RemoteList>) : CalDavApi {
    private class Item(val etag: String, val ics: String, val at: Long)
    private val items = LinkedHashMap<String, Item>()
    private val gone = LinkedHashMap<String, Long>()
    private var clock = 0L
    @Volatile var offline = false
    /** Every write that arrived: "PUT /cal/home/x.ics". */
    val writes: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    private fun gate() { if (offline) throw IOException("offline") }
    private fun put(href: String, ics: String): String { val e = "s${++clock}"; items[href] = Item(e, ics, clock); gone.remove(href); return e }

    @Synchronized fun all(): Map<String, String> = items.mapValues { it.value.ics }
    /** Somebody changes a task elsewhere. */
    @Synchronized fun touch(title: String) { val (h, i) = items.entries.first { "SUMMARY:$title\r\n" in it.value.ics }; put(h, TaskEdit.setTitle(i.ics, "$title (changed elsewhere)")) }

    override suspend fun listLists(): List<RemoteList> { gate(); return lists }
    @Synchronized private fun delta(list: String, since: Long?) = SyncDelta(
        clock.toString(), items.filter { it.key.startsWith(list) && (since == null || it.value.at > since) }.map { ChangedEntry(it.key, it.value.etag) },
        if (since == null) emptyList() else gone.filter { it.key.startsWith(list) && it.value > since }.keys.toList(),
    )
    override suspend fun syncCollection(listHref: String, token: String?): SyncDelta { gate(); return delta(listHref, token?.toLong()) }
    @Synchronized private fun some(hrefs: List<String>) = hrefs.mapNotNull { h -> items[h]?.let { RemoteObject(h, it.etag, it.ics) } }
    override suspend fun multiget(listHref: String, hrefs: List<String>): List<RemoteObject> { gate(); return some(hrefs) }
    override suspend fun get(href: String): RemoteObject? { gate(); return some(listOf(href)).firstOrNull() }

    @Synchronized private fun write(href: String, ics: String, ifMatch: String?, createOnly: Boolean): WriteResult {
        writes += "PUT $href"
        val now = items[href]
        if (createOnly && now != null || ifMatch != null && now?.etag != ifMatch) return WriteResult.PreconditionFailed
        return WriteResult.Ok(put(href, ics))
    }
    override suspend fun put(href: String, ics: String, ifMatch: String?, createOnly: Boolean): WriteResult { gate(); return write(href, ics, ifMatch, createOnly) }

    @Synchronized private fun drop(href: String, ifMatch: String?): WriteResult {
        writes += "DELETE $href"
        val now = items[href] ?: return WriteResult.Ok(null)
        if (ifMatch != null && now.etag != ifMatch) return WriteResult.PreconditionFailed
        items.remove(href); gone[href] = ++clock
        return WriteResult.Ok(null)
    }
    override suspend fun delete(href: String, ifMatch: String?): WriteResult { gate(); return drop(href, ifMatch) }

    companion object {
        @Volatile var current: FakeServer? = null

        fun from(store: TaskStore): FakeServer {
            val lists = store.lists()
            val s = FakeServer(lists.map { RemoteList(it.href, it.name, it.colorHex, it.editable, it.kind, it.order) })
            // what still waits to be created is not on the server yet; for a waiting edit the server has the ETag the edit was made on
            val waiting = store.outboxAll().associateBy { it.href }
            for (o in store.allObjects() + lists.flatMap { store.eventObjects(it.id) }) if (waiting[o.href]?.kind != OutboxKind.Create) s.items[o.href] = Item(waiting[o.href]?.baseEtag ?: o.etag, o.ics, 0)
            for (l in lists) store.setSyncToken(l.id, "0")
            return s
        }
    }
}

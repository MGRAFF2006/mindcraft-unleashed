package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class InboxItem(
    val id: String,
    // "prefix", "parked", "rollback", "unverified", "override" or "bootstrap"
    val kind: String,
    val mod: String,
    val title: String,
    val detail: String = "",
    val created: Long = 0,
    val status: String = "open",
    val blocking: Boolean = false,
    val gap: String? = null,
    val version: Int? = null,
    val data: Map<String, String> = emptyMap(),
    val whispered: Boolean = false,
)

object Inbox {
    private val store = LockedJson("inbox.json", ListSerializer(InboxItem.serializer())) { emptyList() }
    private const val KEEP_CLOSED = 200

    fun open(): List<InboxItem> = store.read().filter { it.status == "open" }

    fun post(kind: String, mod: String, key: String, title: String, detail: String = "", blocking: Boolean = false,
             gap: String? = null, version: Int? = null, data: Map<String, String> = emptyMap()): InboxItem = store.modify { items ->
        val id = Gaps.idFor(mod, kind, key)
        items.firstOrNull { it.id == id && it.status == "open" }?.let { return@modify items to it }
        val item = InboxItem(id, kind, mod, title, detail, System.currentTimeMillis(), "open", blocking, gap, version, data)
        val closed = items.filter { it.status != "open" && it.id != id }.takeLast(KEEP_CLOSED)
        (items.filter { it.status == "open" && it.id != id } + closed + item) to item
    }

    fun close(id: String, status: String = "done"): InboxItem? = update(id) { it.copy(status = status) }

    fun update(id: String, change: (InboxItem) -> InboxItem): InboxItem? = store.modify { items ->
        var out: InboxItem? = null
        items.map { if (it.id == id && it.status == "open") change(it).also { n -> out = n } else it } to out
    }
}

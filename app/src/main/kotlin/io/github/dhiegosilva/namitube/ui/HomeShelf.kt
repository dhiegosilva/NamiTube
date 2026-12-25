package io.github.dhiegosilva.namitube.ui

import android.util.Log
import io.github.dhiegosilva.namitube.HomeCache
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What stands in a Home slot until its row is loaded. [action] = the loaded header has a button, so keep room for it. */
internal fun placeholder(title: String, kind: Row.Placeholder.Kind, action: Boolean = false) =
    listOf(Row.Header(title, if (action) "" else null), Row.Placeholder(kind))

/** Takes a placeholder away when nothing came for it; rows already shown stay. */
internal fun Array<List<Row>?>.dropPlaceholder(slot: Int) { if (this[slot]?.any { it is Row.Placeholder } == true) this[slot] = null }

/**
 * One row of a Home page that comes from the network. What was there last is shown at once (a placeholder when there is nothing
 * yet); it is loaded again only when old, when its title changed (another video or song it is based on) or on pull-to-refresh.
 */
internal fun CoroutineScope.homeShelf(
    cache: HomeCache, key: String, title: String, force: Boolean, kind: Row.Placeholder.Kind, slots: Array<List<Row>?>, slot: Int,
    rows: (String, List<VideoItem>) -> List<Row>, publish: () -> Unit, action: Boolean = false, load: suspend () -> List<VideoItem>,
) {
    val old = cache.shelf(key)
    if (old != null) slots[slot] = rows(old.title, old.items)
    else if (slots[slot] == null) slots[slot] = placeholder(title, kind, action)
    if (!force && old != null && old.title == title && cache.fresh(old.at)) return
    launch {
        val l = try { load() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("NamiTube", "shelf $title", e); emptyList() }
        if (l.isNotEmpty()) { cache.put(key, title, l); slots[slot] = rows(title, l) } else slots.dropPlaceholder(slot)
        publish()
    }
}

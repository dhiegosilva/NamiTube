package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.tr

/**
 * The icon packs. The app's code names its icons by the classic drawables (R.drawable.ic_…); [res] swaps in the drawing of the
 * pack in use, so every screen follows the pack without knowing about it (see [tinted]). The packs are made by
 * tools/fetch-icons.py from free icon sets.
 */
object Icons {
    const val THEME = "theme"       // the pref value: whatever the theme asks for
    const val DEFAULT = "broken"
    const val CLASSIC = "classic"

    class Pack(val id: String, val name: String, val credit: String)

    fun packs() = listOf(
        Pack("broken", tr("Broken lines"), "Solar · 480 Design"),
        Pack("duotone", tr("Duotone"), "Solar · 480 Design"),
        Pack("phosphor", "Phosphor", "Phosphor Icons"),
        Pack("lucide", "Lucide", "Lucide"),
        Pack(CLASSIC, tr("Classic"), tr("The app's first icons")),
    )

    @Volatile var current = DEFAULT; private set
    @Volatile private var map: Map<Int, Int> = IconPackData.broken

    /** [pref] is a pack id or [THEME]; then the theme's `icons`, and without one the default (Windows 95 keeps the solid ones). */
    fun use(pref: String) {
        val t = Themes.cur
        val want = if (pref == THEME) t.icons ?: if (t.bevel) CLASSIC else DEFAULT else pref
        current = if (packs().any { it.id == want }) want else DEFAULT
        map = drawables(current)
    }

    private fun drawables(pack: String): Map<Int, Int> = when (pack) {
        "broken" -> IconPackData.broken
        "duotone" -> IconPackData.duotone
        "phosphor" -> IconPackData.phosphor
        "lucide" -> IconPackData.lucide
        else -> emptyMap()
    }

    fun res(id: Int): Int = map[id] ?: id
    /** [id] as [pack] draws it (the previews in Settings). */
    fun res(id: Int, pack: String): Int = drawables(pack)[id] ?: id

    /** Media3 takes the video player's and Now Playing's icons from the layout they are inflated from. */
    fun playerLayout(): Int = when (current) {
        "broken" -> IconPackData.brokenPlayer
        "duotone" -> IconPackData.duotonePlayer
        "phosphor" -> IconPackData.phosphorPlayer
        "lucide" -> IconPackData.lucidePlayer
        else -> R.layout.player_view
    }

    fun controlsLayout(): Int = when (current) {
        "broken" -> IconPackData.brokenControls
        "duotone" -> IconPackData.duotoneControls
        "phosphor" -> IconPackData.phosphorControls
        "lucide" -> IconPackData.lucideControls
        else -> R.layout.music_controls
    }
}

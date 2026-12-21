package app.finlet.android.ui.avatar

import android.content.Context
import app.finlet.android.R
import app.finlet.core.avatar.AvatarCatalog

/**
 * Maps manifest image icon ids (`storybook.fox`, `november.maple-leaf`, …) to
 * bundled `R.drawable.avatar_*` resources directly so R8 resource shrinking
 * keeps every icon and Compose never pays for reflection lookups.
 */
object AvatarAssets {

    private val drawables: Map<String, Int> = mapOf(
        "storybook.fox" to R.drawable.avatar_storybook_fox,
        "storybook.owl" to R.drawable.avatar_storybook_owl,
        "storybook.bunny" to R.drawable.avatar_storybook_bunny,
        "storybook.bear" to R.drawable.avatar_storybook_bear,
        "storybook.otter" to R.drawable.avatar_storybook_otter,
        "storybook.hedgehog" to R.drawable.avatar_storybook_hedgehog,
        "storybook.penguin" to R.drawable.avatar_storybook_penguin,
        "storybook.elephant" to R.drawable.avatar_storybook_elephant,
        "storybook.turtle" to R.drawable.avatar_storybook_turtle,
        "storybook.dragon" to R.drawable.avatar_storybook_dragon,
        "storybook.unicorn" to R.drawable.avatar_storybook_unicorn,
        "storybook.whale" to R.drawable.avatar_storybook_whale,
        "november.turkey" to R.drawable.avatar_november_turkey,
        "november.squirrel" to R.drawable.avatar_november_squirrel,
        "november.pumpkin" to R.drawable.avatar_november_pumpkin,
        "november.maple-leaf" to R.drawable.avatar_november_maple_leaf,
        "november.acorn" to R.drawable.avatar_november_acorn,
        "november.pie" to R.drawable.avatar_november_pie,
        "november.mushroom" to R.drawable.avatar_november_mushroom,
        "november.raccoon" to R.drawable.avatar_november_raccoon,
        "december.snowman" to R.drawable.avatar_december_snowman,
        "december.reindeer" to R.drawable.avatar_december_reindeer,
        "december.polar-bear" to R.drawable.avatar_december_polar_bear,
        "december.gingerbread" to R.drawable.avatar_december_gingerbread,
        "december.tree" to R.drawable.avatar_december_tree,
        "december.present" to R.drawable.avatar_december_present,
        "december.mitten" to R.drawable.avatar_december_mitten,
        "december.cocoa" to R.drawable.avatar_december_cocoa,
    )

    fun drawableFor(iconId: String): Int? = drawables[iconId]

    fun isAvailable(iconId: String): Boolean = iconId in drawables

    val allIconIds: Set<String> get() = drawables.keys

    /** The bundled manifest; empty (legacy emoji still draw) if it can't be read. */
    fun loadCatalog(context: Context): AvatarCatalog = runCatching {
        context.assets.open("avatars.json").bufferedReader().use { AvatarCatalog.decode(it.readText()) }
    }.getOrDefault(AvatarCatalog())
}

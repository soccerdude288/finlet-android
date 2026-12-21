package app.finlet.android.ui.store

import androidx.compose.material.icons.materialIcon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import app.finlet.android.ui.ActionListItem

/** The switch on a TV that can't: there to be read, with nothing to press. */
@Composable
internal fun StoreUnavailableRow(setting: VideoStoreSetting, modifier: Modifier) {
    ActionListItem(
        modifier = modifier.semantics { disabled() }.alpha(0.6f),
        onClick = {},
        headlineContent = { Text(VideoStoreSetting.TITLE) },
        supportingContent = setting.availability.reason?.let { { Text(it) } },
        trailingContent = { Switch(checked = false, onCheckedChange = null, enabled = false) },
    )
}

internal object StoreIcons {
    /** Material "Science", copied like FinletIcons (Apache 2.0). */
    val Science: ImageVector by lazy {
        materialIcon(name = "Filled.Science") {
            addPath(
                pathData = addPathNodes(
                    "M19.8,18.4L14,10.67V6.5l1.35,-1.69C15.61,4.48 15.38,4 14.96,4H9.04C8.62,4 8.39,4.48 8.65,4.81" +
                        "L10,6.5v4.17L4.2,18.4C3.71,19.06 4.18,20 5,20h14C19.82,20 20.29,19.06 19.8,18.4z",
                ),
                fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
            )
        }
    }
}

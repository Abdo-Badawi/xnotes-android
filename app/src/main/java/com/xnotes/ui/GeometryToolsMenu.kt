package com.xnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xnotes.R
import com.xnotes.canvas.GeometryToolKind
import com.xnotes.ui.icons.XnotesIcons
import com.xnotes.ui.theme.LocalPalette
import com.xnotes.ui.theme.toComposeColor

/** The Geometry Tools toolbar button: one icon that opens the four drawing aids. */
@Composable
fun GeometryToolsButton(
    active: (GeometryToolKind) -> Boolean,
    onToggle: (GeometryToolKind) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val anyActive = GeometryToolKind.entries.any(active)
    androidx.compose.foundation.layout.Box {
        ToolbarIcon(
            XnotesIcons.geometry,
            stringResource(R.string.tool_geometry_tools),
            active = anyActive,
        ) { open = true }
        if (open) {
            DropdownMenu(expanded = true, onDismissRequest = { open = false }) {
                GeometryToolsMenu(active, onToggle)
            }
        }
    }
}

/** The four aids as checkable rows; the menu stays open so several guides can be turned on. */
@Composable
private fun GeometryToolsMenu(
    active: (GeometryToolKind) -> Boolean,
    onToggle: (GeometryToolKind) -> Unit,
) {
    val palette = LocalPalette.current
    Column(Modifier.width(228.dp).padding(horizontal = 8.dp, vertical = 6.dp)) {
        PopupTitle(stringResource(R.string.tool_geometry_tools))
        GeometryToolKind.entries.forEach { kind ->
            val on = active(kind)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onToggle(kind) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    geometryIcon(kind),
                    contentDescription = null,
                    tint = (if (on) palette.accent else palette.textDim).toComposeColor(),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(kind.labelRes),
                    color = (if (on) palette.accent else palette.text).toComposeColor(),
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                if (on) {
                    Icon(
                        XnotesIcons.check,
                        contentDescription = null,
                        tint = palette.accent.toComposeColor(),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun geometryIcon(kind: GeometryToolKind): ImageVector = when (kind) {
    GeometryToolKind.RULER -> XnotesIcons.ruler
    GeometryToolKind.COMPASS -> XnotesIcons.compass
    GeometryToolKind.PROTRACTOR -> XnotesIcons.protractor
    GeometryToolKind.SET_SQUARE -> XnotesIcons.setSquare
}

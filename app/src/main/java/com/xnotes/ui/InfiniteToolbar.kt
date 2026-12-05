package com.xnotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.xnotes.R
import com.xnotes.core.tools.Tool
import com.xnotes.core.tools.ToolbarItem
import com.xnotes.ui.icons.XnotesIcons
import com.xnotes.ui.theme.toComposeColor

/** Which tool a toolbar item arms, for the items that are simply a tool button. */
private val CANVAS_TOOL_OF: Map<ToolbarItem, Tool> = mapOf(
    ToolbarItem.PEN to Tool.PEN,
    ToolbarItem.BALLPOINT to Tool.BALLPOINT,
    ToolbarItem.DASHED to Tool.DASHED,
    ToolbarItem.CALLIGRAPHY to Tool.CALLIGRAPHY,
    ToolbarItem.SPEED to Tool.SPEED,
    ToolbarItem.TAPER to Tool.TAPER,
    ToolbarItem.HIGHLIGHTER to Tool.HIGHLIGHTER,
    ToolbarItem.ERASER to Tool.ERASER,
    ToolbarItem.PAN to Tool.PAN,
    ToolbarItem.SELECT to Tool.SELECT,
    ToolbarItem.LASSO to Tool.LASSO,
    ToolbarItem.SHAPE to Tool.SHAPE,
    ToolbarItem.TAPE to Tool.TAPE,
)

/**
 * The infinite canvas's chrome. A separate bar from the paged [Toolbar] because most of that one
 * addresses pages, viewing modes, pagination and text, none of which exist here; but it is built
 * from the same pieces, so the two look like one app rather than two.
 *
 * It draws from its own [com.xnotes.core.tools.ToolbarLayout], arranged in Preferences exactly as
 * the paged bar is. Its own, not the paged one: page navigation means nothing here and a waypoint
 * means nothing there, so the two layouts hold different items and are stored apart.
 */
@Composable
fun InfiniteToolbar(
    editor: InfiniteEditor,
    host: Editor,
    layout: com.xnotes.core.tools.ToolbarLayout = host.canvasToolbarLayout,
    onOpenBackstage: () -> Unit,
    onInsertImage: () -> Unit = {},
    onClosePane: (() -> Unit)? = null,
    onInsertAudio: () -> Unit = {},
    onRecordAudio: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
) {
    // The stroke tools use the same designed drawables the paged toolbar does, so a pen looks like
    // a pen on either canvas rather than like a generic glyph.
    val toolIcons: Map<Tool, ImageVector> = mapOf(
        Tool.PEN to ImageVector.vectorResource(R.drawable.ic_stroke_regular),
        Tool.BALLPOINT to ImageVector.vectorResource(R.drawable.ic_stroke_ballpoint),
        Tool.DASHED to ImageVector.vectorResource(R.drawable.ic_stroke_dashed),
        Tool.CALLIGRAPHY to ImageVector.vectorResource(R.drawable.ic_stroke_calligraphy),
        Tool.SPEED to ImageVector.vectorResource(R.drawable.ic_stroke_speed),
        Tool.TAPER to ImageVector.vectorResource(R.drawable.ic_stroke_taper),
        Tool.HIGHLIGHTER to ImageVector.vectorResource(R.drawable.ic_stroke_highlighter),
        Tool.PAN to XnotesIcons.pan,
        Tool.ERASER to XnotesIcons.eraser,
        Tool.SHAPE to XnotesIcons.shape,
        Tool.SELECT to XnotesIcons.select,
        Tool.LASSO to XnotesIcons.lasso,
        Tool.TAPE to XnotesIcons.tape,
    )
    var stylesOpen by remember { mutableStateOf(false) }
    var eraserOpen by remember { mutableStateOf(false) }
    var shapeOpen by remember { mutableStateOf(false) }
    var waypointsOpen by remember { mutableStateOf(false) }
    var penOpen by remember { mutableStateOf<Tool?>(null) }
    var selectOpen by remember { mutableStateOf(false) }
    var tapeOpen by remember { mutableStateOf(false) }
    // Which swatch has the colour picker open, as on the paged bar: tapping the armed swatch again
    // opens it, so the five colours are both the ink and the way to change it.
    var switcherIndex by remember { mutableStateOf<Int?>(null) }
    // Read the update counters so the Geometry Tools button's active state follows guide changes.
    @Suppress("UNUSED_VARIABLE")
    val geometryTick = editor.geometryTick

    // The three-state host supplies these; a docked bar leaves them null and looks unchanged.
    val onExpand = LocalToolbarExpand.current
    val onCollapse = LocalToolbarCollapse.current
    val trailing: (@Composable () -> Unit)? =
        if (onExpand == null && onCollapse == null && onClosePane == null) null else {
            {
                onExpand?.let {
                    ToolbarIcon(XnotesIcons.more, stringResource(R.string.toolbar_expand)) { it() }
                    if (onCollapse != null || onClosePane != null) Separator()
                }
                onCollapse?.let {
                    ToolbarIcon(XnotesIcons.chevronDown, stringResource(R.string.toolbar_compact)) { it() }
                    if (onClosePane != null) Separator()
                }
                onClosePane?.let { ClosePaneButton(it) }
            }
        }

    // Pinned outside the scrolling strip so closing a split pane is always one tap away.
    ToolbarFrame(armed = editor.tool, trailing = trailing) {
        val sections = layout.visibleSections
        sections.forEachIndexed { index, section ->
            if (index > 0) Separator()
            ToolbarGroup {
            for (entry in section.visibleEntries) {
                when (val item = entry.item) {
                    ToolbarItem.HOME -> ToolbarIcon(XnotesIcons.prev, stringResource(R.string.toolbar_home)) { onOpenBackstage() }
                    // A name has no room down a side rail.
                    ToolbarItem.TITLE -> if (!LocalBar.current.vertical) Label(if (editor.document.displayName == null && editor.document.path == null) stringResource(R.string.untitled) else editor.title, Modifier.padding(end = 4.dp))

                    in CANVAS_TOOL_OF -> {
                        val tool = CANVAS_TOOL_OF.getValue(item)
                        val icon = toolIcons[tool]
                        if (icon != null) {
                            Box {
                                // Tapping the armed tool again opens its settings, as the paged bar does.
                                val armed = editor.tool == tool
                                val configurable = tool.isStroke || tool == Tool.ERASER || tool == Tool.SHAPE || tool == Tool.SELECT || tool == Tool.TAPE
                                ToolbarIcon(
                                    icon,
                                    stringResource(tool.labelRes),
                                    active = armed,
                                    activeLabel = stringResource(tool.labelRes),
                                    glideKey = tool,
                                    hint = if (armed && configurable) stringResource(R.string.tip_tap_for_settings) else null,
                                ) {
                                    when {
                                        tool == Tool.ERASER && editor.tool == tool -> eraserOpen = true
                                        tool == Tool.SHAPE && editor.tool == tool -> shapeOpen = true
                                        tool == Tool.SELECT && editor.tool == tool -> selectOpen = true
                                        tool == Tool.TAPE && editor.tool == tool -> tapeOpen = true
                                        tool.isStroke && editor.tool == tool -> penOpen = tool
                                        else -> editor.armTool(tool)
                                    }
                                }
                                // The very popups the paged toolbar opens, not lookalikes: same
                                // controls, same wording, same ranges, and they cannot drift apart.
                                if (tool == Tool.ERASER && eraserOpen) EraserConfigPopup(editor) { eraserOpen = false }
                                if (tool == Tool.SHAPE && shapeOpen) ShapeConfigPopup(editor) { shapeOpen = false }
                                if (tool == Tool.SELECT && selectOpen) SelectConfigPopup(editor) { selectOpen = false }
                                if (tool == Tool.TAPE && tapeOpen) TapeConfigPopup(editor) { tapeOpen = false }
                                if (penOpen == tool) ToolConfigPopup(editor, tool) { penOpen = null }
                            }
                        }
                    }

                    ToolbarItem.CLEAR_WRITINGS -> {
                        var confirm by remember { mutableStateOf(false) }
                        ToolbarIcon(XnotesIcons.clearWritings, stringResource(R.string.clear_writings)) { confirm = true }
                        if (confirm) {
                            AlertDialog(
                                onDismissRequest = { confirm = false },
                                title = { Text(stringResource(R.string.clear_writings)) },
                                text = { Text(stringResource(R.string.clear_writings_help)) },
                                confirmButton = {
                                    TextButton(onClick = { confirm = false; editor.clearCanvasWritings() }) {
                                        Text(stringResource(R.string.clear))
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) }
                                },
                            )
                        }
                    }

                    ToolbarItem.WAND -> ToolbarIcon(
                        XnotesIcons.magicWand,
                        stringResource(R.string.tool_wand),
                        active = editor.wandEnabled,
                    ) { editor.toggleWand() }

                    ToolbarItem.GEOMETRY_TOOLS -> GeometryToolsButton(
                        active = { editor.geometryVisible(it) },
                        onToggle = { editor.toggleGeometryTool(it) },
                    )

                    ToolbarItem.CALCULATOR -> ToolbarIcon(
                        XnotesIcons.calculator,
                        stringResource(R.string.calculator),
                        active = host.calculatorOpen,
                    ) { host.toggleCalculator() }

                    ToolbarItem.INPUT_CUSTOM -> ToolbarIcon(
                        XnotesIcons.inputCustom,
                        stringResource(R.string.input_customization),
                        active = host.inputCustomization.open,
                    ) { host.inputCustomization.toggleOpen() }

                    ToolbarItem.FULLSCREEN -> ToolbarIcon(
                        XnotesIcons.fullscreen,
                        stringResource(R.string.toolbar_fullscreen),
                    ) { host.toggleFullscreen() }

                    ToolbarItem.ORIENTATION -> ToolbarIcon(
                        if (host.toolbarLook.position.vertical) XnotesIcons.rotateLeft else XnotesIcons.rotateRight,
                        stringResource(R.string.toolbar_orientation),
                    ) { host.toggleToolbarOrientation() }

                    ToolbarItem.IMAGE -> InsertButton(
                        owner = editor,
                        imageRows = listOf(
                            InsertRow(XnotesIcons.image, stringResource(R.string.insert_image_ellipsis)) { onInsertImage() },
                            InsertRow(XnotesIcons.camera, stringResource(R.string.take_photo)) { onTakePhoto() },
                        ),
                        onAudioFromFile = onInsertAudio,
                        onRecord = onRecordAudio,
                    )

                    ToolbarItem.COLORS ->
                        editor.toolbarColors.take(editor.toolbarColorCount).forEachIndexed { i, color ->
                            Box {
                                Swatch(color.toComposeColor(), active = editor.activeColorIndex == i, drag = editor, ink = color) {
                                    if (editor.activeColorIndex == i) switcherIndex = i else editor.pickColor(i)
                                }
                                if (switcherIndex == i) ColorSwitcherPopup(editor, i) { switcherIndex = null }
                            }
                        }
                    ToolbarItem.SECOND_COLOR ->
                        if (host.preferences.inputCustomization.altColorEnabled) AltSecondColorButton(host)

                    ToolbarItem.UNDO ->
                        ToolbarIcon(XnotesIcons.undo, stringResource(R.string.undo), enabled = editor.canUndo, shortcut = Keys.UNDO) { editor.undo() }
                    ToolbarItem.REDO ->
                        ToolbarIcon(XnotesIcons.redo, stringResource(R.string.redo), enabled = editor.canRedo, shortcut = Keys.REDO) { editor.redo() }

                    // Where the paged bar keeps its page, styles and view menus. Waypoints take the
                    // place of pagination: on an unbounded canvas, a saved view is what a page
                    // number was.
                    ToolbarItem.STYLES -> Box {
                        ToolbarIcon(XnotesIcons.sliders, stringResource(R.string.toolbar_styles), active = stylesOpen) { stylesOpen = true }
                        if (stylesOpen) CanvasStylesPopup(editor) { stylesOpen = false }
                    }
                    ToolbarItem.WAYPOINTS -> Box {
                        ToolbarIcon(XnotesIcons.bookmark, stringResource(R.string.toolbar_waypoints), active = waypointsOpen) { waypointsOpen = true }
                        if (waypointsOpen) CanvasWaypointsPopup(editor) { waypointsOpen = false }
                    }
                    ToolbarItem.MINIMAP ->
                        ToolbarIcon(XnotesIcons.map, stringResource(R.string.toolbar_minimap), active = editor.minimapVisible) {
                            editor.toggleMinimap()
                        }

                    ToolbarItem.ZOOM -> {
                        ToolbarIcon(XnotesIcons.zoomOut, stringResource(R.string.zoom_out), enabled = !editor.zoomLocked, shortcut = Keys.ZOOM_OUT) {
                            editor.zoomBy(1.0 / InfiniteEditor.ZOOM_STEP)
                        }
                        Label("${editor.zoomPercent}%")
                        ToolbarIcon(XnotesIcons.zoomIn, stringResource(R.string.zoom_in), enabled = !editor.zoomLocked, shortcut = Keys.ZOOM_IN) {
                            editor.zoomBy(InfiniteEditor.ZOOM_STEP)
                        }
                    }
                    ToolbarItem.FIT ->
                        ToolbarIcon(XnotesIcons.fit, stringResource(R.string.fit_all), enabled = !editor.zoomLocked, shortcut = Keys.FIT_ALL) { editor.zoomToFit() }

                    ToolbarItem.ZOOM_LOCK -> ToolbarIcon(
                        if (editor.zoomLocked) XnotesIcons.lock else XnotesIcons.unlock,
                        stringResource(if (editor.zoomLocked) R.string.unlock_zoom else R.string.lock_zoom),
                        active = editor.zoomLocked,
                    ) { editor.toggleZoomLock() }

                    // Everything else belongs to the paged bar; a canvas layout never holds one.
                    else -> Unit
                }
            }
            }
        }

        if (!LocalBar.current.vertical) editor.renderFailure?.let {
            Separator()
            Label(stringResource(R.string.gl_unavailable))
        }
        if (!LocalBar.current.vertical && editor.outOfMemory) {
            Separator()
            Label(stringResource(R.string.canvas_out_of_memory))
        }
        Spacer(Modifier.padding(horizontal = 2.dp))
    }
}

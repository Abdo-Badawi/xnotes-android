package com.xnotes.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xnotes.R
import com.xnotes.platform.JsonStore
import com.xnotes.ui.icons.XnotesIcons
import com.xnotes.ui.theme.LocalPalette
import com.xnotes.ui.theme.toComposeColor
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.roundToInt

/** The largest the calculator grows, however wide the pane or tablet is. */
private val MAX_WINDOW_WIDTH = 460.dp
private val MAX_WINDOW_HEIGHT = 760.dp

/**
 * The floating calculator over a note. It is a WebView running the bundled fx-calc build, with a
 * title bar to drag, a corner to resize and a button that drops the current result on the page as a
 * text box. There is no scrim: the page around it still takes ink, so a result can be worked out and
 * placed without putting the calculator away.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CalculatorWindow(editor: Editor) {
    BackHandler { editor.closeCalculator() }

    val palette = LocalPalette.current
    val density = LocalDensity.current
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        // No practical floor: the page is a scaled design canvas, so it stays readable very small.
        val minW = with(density) { 120.dp.toPx() }
        val minH = with(density) { 160.dp.toPx() }

        fun fit(value: Float, low: Float, high: Float) =
            value.coerceIn(minOf(low, high), high.coerceAtLeast(0f))

        // Where the user last left the window, so closing and reopening it puts it back.
        val memory = remember { CalcWindowMemory(JsonStore.calculatorWindow(context.applicationContext)) }
        val saved = remember(maxW) { memory.read() }

        var size by remember(maxW) {
            mutableStateOf(
                saved?.let {
                    Offset(
                        fit(it.widthDp * density.density, minW, maxW),
                        fit(it.heightDp * density.density, minH, maxH),
                    )
                } ?: Offset(
                    fit(minOf(maxW * 0.92f, with(density) { MAX_WINDOW_WIDTH.toPx() }), minW, maxW),
                    fit(minOf(maxH * 0.86f, with(density) { MAX_WINDOW_HEIGHT.toPx() }), minH, maxH),
                ),
            )
        }
        var offset by remember(maxW) {
            val freeX = (maxW - size.x).coerceAtLeast(0f)
            val freeY = (maxH - size.y).coerceAtLeast(0f)
            mutableStateOf(
                saved?.let { Offset(freeX * it.leftFraction, freeY * it.topFraction) }
                    ?: Offset(freeX / 2f, freeY / 2f),
            )
        }

        // The keyboard changes maxH without changing maxW, which must not reset the window; just keep
        // it inside the pane as that room comes and goes.
        LaunchedEffect(maxW, maxH) {
            val w = fit(size.x, minW, maxW)
            val h = fit(size.y, minH, maxH)
            if (w != size.x || h != size.y) size = Offset(w, h)
            offset = Offset(
                offset.x.coerceIn(0f, (maxW - w).coerceAtLeast(0f)),
                offset.y.coerceIn(0f, (maxH - h).coerceAtLeast(0f)),
            )
        }

        Box(
            Modifier
                .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                .size(with(density) { size.x.toDp() }, with(density) { size.y.toDp() })
                .shadow(20.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(palette.panel.toComposeColor())
                .border(1.dp, palette.border.toComposeColor(), RoundedCornerShape(16.dp)),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .background(palette.surfaceHi.toComposeColor())
                        .pointerInput(maxW, maxH, size) {
                            detectDragGestures(
                                onDragEnd = { memory.write(size, offset, maxW, maxH, density) },
                                onDragCancel = { memory.write(size, offset, maxW, maxH, density) },
                            ) { change, drag ->
                                change.consume()
                                offset = Offset(
                                    (offset.x + drag.x).coerceIn(0f, (maxW - size.x).coerceAtLeast(0f)),
                                    (offset.y + drag.y).coerceIn(0f, (maxH - size.y).coerceAtLeast(0f)),
                                )
                            }
                        }
                        .padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.calculator),
                        color = palette.text.toComposeColor(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { editor.closeCalculator() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            XnotesIcons.minus,
                            contentDescription = stringResource(R.string.calculator_minimize),
                            tint = palette.textDim.toComposeColor(),
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(AndroidColor.rgb(17, 19, 23))
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.setSupportZoom(false)
                            settings.builtInZoomControls = false
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                        Log.e("Calculator", "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                                    }
                                    return true
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    Log.e("Calculator", "Failed ${request.url}: ${error.description}")
                                }
                            }
                            loadUrl("file:///android_asset/calculator/index.html")
                            webView = this
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onRelease = { web ->
                        web.loadUrl("about:blank")
                        web.destroy()
                    },
                )

                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .padding(start = 10.dp, end = 28.dp, top = 1.dp, bottom = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(7.dp))
                            .background(palette.accent.toComposeColor())
                            .clickable {
                                val web = webView ?: return@clickable
                                web.evaluateJavascript("(window.__fxResultText ? window.__fxResultText() : '')") { raw ->
                                    val text = runCatching {
                                        JSONTokener(raw).nextValue() as? String
                                    }.getOrNull().orEmpty()
                                    if (text.isBlank()) {
                                        editor.message = context.getString(R.string.calculator_no_result)
                                    } else {
                                        editor.insertCalculatorResult(text)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.calculator_send),
                            color = palette.onAccent.toComposeColor(),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(24.dp)
                    .pointerInput(maxW, maxH, offset) {
                        detectDragGestures(
                            onDragEnd = { memory.write(size, offset, maxW, maxH, density) },
                            onDragCancel = { memory.write(size, offset, maxW, maxH, density) },
                        ) { change, drag ->
                            change.consume()
                            size = Offset(
                                fit(size.x + drag.x, minW, maxW - offset.x),
                                fit(size.y + drag.y, minH, maxH - offset.y),
                            )
                        }
                    },
                contentAlignment = Alignment.BottomCenter,
            ) {
                Canvas(Modifier.size(11.dp)) {
                    val drawSize = this.size
                    val tint = palette.textDim.toComposeColor()
                    val stroke = 1.5.dp.toPx()
                    val inset = 2.dp.toPx()
                    drawLine(
                        tint,
                        Offset(inset, drawSize.height - inset),
                        Offset(drawSize.width - inset, inset),
                        stroke,
                    )
                    drawLine(
                        tint,
                        Offset(drawSize.width * 0.5f, drawSize.height - inset),
                        Offset(drawSize.width - inset, drawSize.height * 0.5f),
                        stroke,
                    )
                }
            }
        }
    }
}

/**
 * Remembers where the floating calculator was left — its size and its position relative to the room
 * left around it — so closing and reopening the window, or restarting the app, puts it back exactly
 * as the user sized and placed it.
 *
 * The size is kept in dp so it does not change physical size between densities; the position is a
 * fraction of the free space so it keeps its relative spot when the pane changes shape. Restored
 * values are clamped to the current pane, so a window from a bigger screen always lands on-screen.
 */
private class CalcWindowMemory(private val store: JsonStore) {

    class Saved(
        val widthDp: Float,
        val heightDp: Float,
        val leftFraction: Float,
        val topFraction: Float,
    )

    fun read(): Saved? {
        val o = store.read()
        val w = o.optDouble("widthDp", 0.0).toFloat()
        val h = o.optDouble("heightDp", 0.0).toFloat()
        if (w <= 0f || h <= 0f) return null
        return Saved(
            widthDp = w,
            heightDp = h,
            leftFraction = o.optDouble("left", 0.5).toFloat().coerceIn(0f, 1f),
            topFraction = o.optDouble("top", 0.5).toFloat().coerceIn(0f, 1f),
        )
    }

    fun write(
        size: Offset,
        offset: Offset,
        paneW: Float,
        paneH: Float,
        density: Density,
    ) {
        val freeX = (paneW - size.x).coerceAtLeast(0f)
        val freeY = (paneH - size.y).coerceAtLeast(0f)
        store.write(
            JSONObject()
                .put("widthDp", (size.x / density.density).toDouble())
                .put("heightDp", (size.y / density.density).toDouble())
                .put("left", (if (freeX > 0f) offset.x / freeX else 0.5f).toDouble())
                .put("top", (if (freeY > 0f) offset.y / freeY else 0.5f).toDouble()),
        )
    }
}

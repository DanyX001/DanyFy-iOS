/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 * DanyFy copy taken from BitChord's vendored tree (github.com/kushagrasinghx/BitChord,
 * app/src/main/java/com/music/bitchord/ui/components/backdrop at edc1e6f), which adds
 * backdropScale and exportedBackdrop to drawBackdrop. Package renamed again for DanyFy.
 */
package com.music.spotui.ui.immersive.shell.backdrop.backdrops

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import com.danyfy.power.PerformanceMode
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.shell.backdrop.Backdrop
import com.music.spotui.ui.immersive.shell.backdrop.internal.InverseLayerScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val DefaultOnDraw: ContentDrawScope.() -> Unit = { drawContent() }

/**
 * The opacity a page recording into a backdrop has on screen right now (its fade during a page
 * transition), provided by the navigation around each page: the glass draws the page with it.
 */
val LocalBackdropSourceAlpha = androidx.compose.runtime.staticCompositionLocalOf<() -> Float> { { 1f } }

/** Relative stacking z-order for pages recording simultaneously into [LayerBackdrop] during transitions. */
val LocalBackdropSourceZIndex = androidx.compose.runtime.staticCompositionLocalOf<() -> Float> { { 0f } }

@Composable
fun rememberLayerBackdrop(
    graphicsLayer: GraphicsLayer = rememberGraphicsLayer(),
    opaqueBackground: Boolean = false,
    autoRefreshOnDraw: Boolean = true,
    onDraw: ContentDrawScope.() -> Unit = DefaultOnDraw
): LayerBackdrop {
    return remember(graphicsLayer, onDraw, opaqueBackground, autoRefreshOnDraw) {
        LayerBackdrop(graphicsLayer, onDraw, opaqueBackground, autoRefreshOnDraw)
    }
}

@Stable
class LayerBackdrop internal constructor(
    val graphicsLayer: GraphicsLayer,
    internal val onDraw: ContentDrawScope.() -> Unit,
    internal val opaqueBackground: Boolean = false,
    internal val autoRefreshOnDraw: Boolean = true,
) : Backdrop {

    override val isCoordinatesDependent: Boolean = true

    internal var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)

    /**
     * The nodes recording into this backdrop, oldest first. During a page transition two pages
     * record at once; the newest one (the page arriving) owns [layerCoordinates], so the one
     * leaving can neither overwrite it with its own position nor blank it when it detaches.
     */
    internal class Source {
        var coordinates: LayoutCoordinates? = null
        /** This source's own recording: every page keeps its own, so two pages in a transition are both sampled. */
        var layer: GraphicsLayer? = null
        /** Its opacity on screen now ([LocalBackdropSourceAlpha]); read while drawing, so a fade redraws the glass. */
        var alpha: () -> Float = { 1f }
        /** Stacking priority ([LocalBackdropSourceZIndex]) so sliding top pages occlude underneath pages in blur. */
        var zIndex: () -> Float = { 0f }
    }
    internal val sources = ArrayList<Source>()

    private val refreshLock = Any()
    private var refreshScheduled = false
    private var pendingRefresh = false
    private val activeCallers = ArrayList<CoroutineScope>(2)
    private val pendingScopes = ArrayList<CoroutineScope>(2)
    private var lastRefreshMs = 0L

    /**
     * Bumped whenever a page records in, leaves or moves. The glass reads it while drawing: a page
     * sliding in does not redraw its content, and the same LayoutCoordinates object would not
     * invalidate [layerCoordinates], so without it the glass kept the page's old place until the
     * transition ended, then jumped.
     */
    internal var moves by androidx.compose.runtime.mutableIntStateOf(0)

    internal fun requestRefresh(scope: CoroutineScope) {
        if (!scope.isActive) return
        val shouldLaunch = synchronized(refreshLock) {
            if (refreshScheduled) {
                pendingRefresh = true
                addUniqueActiveLocked(pendingScopes, scope)
                false
            } else {
                refreshScheduled = true
                pendingRefresh = false
                activeCallers.clear()
                pendingScopes.clear()
                true
            }
        }
        if (shouldLaunch) launchRefresh(scope)
    }

    private fun addUniqueActiveLocked(list: ArrayList<CoroutineScope>, scope: CoroutineScope) {
        list.removeAll { it === scope || !it.isActive }
        if (scope.isActive) list.add(scope)
    }

    private fun popNextActiveLocked(list: ArrayList<CoroutineScope>): CoroutineScope? {
        while (list.isNotEmpty()) {
            val candidate = list.removeAt(list.lastIndex)
            if (candidate.isActive) return candidate
        }
        return null
    }

    private fun nextScopeAfterCompletionLocked(scope: CoroutineScope, succeeded: Boolean): CoroutineScope? {
        if (succeeded) {
            activeCallers.clear()
            if (!pendingRefresh) {
                pendingScopes.clear()
                refreshScheduled = false
                return null
            }
            pendingRefresh = false
            for (i in 0 until pendingScopes.size) {
                addUniqueActiveLocked(activeCallers, pendingScopes[i])
            }
            pendingScopes.clear()
            val next = popNextActiveLocked(activeCallers)
                ?: scope.takeIf { it.isActive }
            if (next == null) refreshScheduled = false
            return next
        } else {
            pendingRefresh = false
            for (i in 0 until pendingScopes.size) {
                addUniqueActiveLocked(activeCallers, pendingScopes[i])
            }
            pendingScopes.clear()
            val next = popNextActiveLocked(activeCallers)
            if (next == null) refreshScheduled = false
            return next
        }
    }

    private fun launchRefresh(initialScope: CoroutineScope) {
        var currentScope: CoroutineScope? = initialScope
        while (currentScope != null) {
            val scope = currentScope
            currentScope = null
            val job = try {
                if (!scope.isActive) null else scope.launch {
                    val interval = PerformanceMode.backdropRefreshMs
                    val wait = lastRefreshMs + interval - SystemClock.uptimeMillis()
                    if (wait > 0L) delay(wait)
                    androidx.compose.runtime.withFrameNanos { }
                    lastRefreshMs = SystemClock.uptimeMillis()
                    moves++
                }
            } catch (t: Throwable) {
                synchronized(refreshLock) {
                    refreshScheduled = false
                    pendingRefresh = false
                    activeCallers.clear()
                    pendingScopes.clear()
                }
                throw t
            }
            if (job == null) {
                currentScope = synchronized(refreshLock) {
                    nextScopeAfterCompletionLocked(scope, succeeded = false)
                }
                continue
            }
            job.invokeOnCompletion { cause ->
                val nextScope = synchronized(refreshLock) {
                    nextScopeAfterCompletionLocked(scope, succeeded = cause == null)
                }
                if (nextScope != null) {
                    launchRefresh(nextScope)
                }
            }
        }
    }

    internal fun publish(source: Source) {
        // Only the newest page owns the coordinates; one not laid out yet leaves them as they are (#172).
        if (sources.lastOrNull() === source) source.coordinates?.let { layerCoordinates = it }
        moves++
    }

    internal fun retire(source: Source) {
        sources.remove(source)
        // Keep the latest valid coordinates when an outgoing source detaches during a tab transition (#172).
        val remaining = sources.lastOrNull { it.coordinates != null }?.coordinates
        if (remaining != null) layerCoordinates = remaining
        moves++
    }

    private var inverseLayerScope: InverseLayerScope? = null
    private val fadePaint = androidx.compose.ui.graphics.Paint()
    private val sortedSources = ArrayList<Source>(4)

    /** Size of the largest recording (0x0 when no page has recorded yet). */
    internal fun recordedSize(): androidx.compose.ui.unit.IntSize =
        sources.mapNotNull { it.layer?.size }.maxByOrNull { it.width.toLong() * it.height } ?: androidx.compose.ui.unit.IntSize.Zero

    /** Whether [c] sits inside one of the recorded pages (it would then draw itself into itself). */
    internal fun isInsideSource(c: LayoutCoordinates): Boolean = sources.any { s ->
        var n: LayoutCoordinates? = c
        var inside = false
        while (n != null) { if (n === s.coordinates) { inside = true; break }; n = n.parentCoordinates }
        inside
    }

    private fun DrawScope.drawSourceLayer(c: LayoutCoordinates, layer: GraphicsLayer, a: Float, o: Offset) {
        val layerSize = androidx.compose.ui.geometry.Size(layer.size.width.toFloat(), layer.size.height.toFloat())
        withTransform({ translate(-o.x, -o.y) }) {
            if (a >= 1f) {
                if (opaqueBackground) drawRect(color = Immersive.Page, size = layerSize)
                drawLayer(layer)
            } else {
                drawContext.canvas.let { canvas ->
                    // The page's fade, as on screen (the recording itself is always opaque).
                    fadePaint.alpha = a
                    canvas.saveLayer(
                        androidx.compose.ui.geometry.Rect(Offset.Zero, layerSize),
                        fadePaint,
                    )
                    if (opaqueBackground) drawRect(color = Immersive.Page, size = layerSize)
                    drawLayer(layer)
                    canvas.restore()
                }
            }
        }
    }

    private fun relativeOffset(src: LayoutCoordinates, target: LayoutCoordinates): Offset =
        try {
            src.localPositionOf(target)
        } catch (_: Exception) {
            target.positionInWindow() - src.positionInWindow()
        }

    /**
     * Draws every attached page's recording, oldest first, each at its page's current position
     * ([offsetOf] maps the page's coordinates to the offset of the surface inside it). During a
     * transition both pages are drawn where they are this frame, so the glass sees what is on screen.
     */
    internal fun DrawScope.drawSources(offsetOf: (LayoutCoordinates) -> Offset) {
        drawSourcesInternal(target = null, offsetOf = offsetOf)
    }

    private fun DrawScope.drawSourcesFor(target: LayoutCoordinates) {
        drawSourcesInternal(target = target, offsetOf = null)
    }

    private fun DrawScope.drawSourcesInternal(
        target: LayoutCoordinates?,
        offsetOf: ((LayoutCoordinates) -> Offset)?,
    ) {
        var drew = false
        var holdoverC: LayoutCoordinates? = null
        var holdoverLayer: GraphicsLayer? = null

        val count = sources.size
        val ordered: List<Source> = when (count) {
            0 -> return
            1 -> sources
            2 -> {
                val s0 = sources[0]
                val s1 = sources[1]
                if (s0.zIndex() <= s1.zIndex()) {
                    sources
                } else {
                    sortedSources.clear()
                    sortedSources.add(s1)
                    sortedSources.add(s0)
                    sortedSources
                }
            }
            else -> {
                sortedSources.clear()
                sortedSources.addAll(sources)
                sortedSources.sortBy { it.zIndex() }
                sortedSources
            }
        }

        for (i in 0 until ordered.size) {
            val s = ordered[i]
            val c = s.coordinates ?: continue
            val layer = s.layer ?: continue
            if (layer.isReleased) {
                com.danyfy.host.android.Logbook.log("glass: backdrop source sampled after release, skipped")
                continue
            }
            if (!c.isAttached || layer.size.width <= 0) continue
            val a = s.alpha().coerceIn(0f, 1f)
            if (a <= 0f) {
                holdoverC = c
                holdoverLayer = layer
                continue
            }
            drew = true
            val o = if (target != null) relativeOffset(c, target) else offsetOf!!.invoke(c)
            drawSourceLayer(c, layer, a, o)
        }
        if (ordered === sortedSources) sortedSources.clear()

        if (!drew && holdoverC != null && holdoverLayer != null) {
            // Draw the last valid frame if all sources are zero-alpha or unrecorded during cross-fade (#172).
            val c = holdoverC
            val layer = holdoverLayer
            val o = if (target != null) relativeOffset(c, target) else offsetOf!!.invoke(c)
            drawSourceLayer(c, layer, 1f, o)
        }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        val coordinates = coordinates ?: return
        moves // read: a page moving or arriving redraws the glass
        withTransform({
            if (layerBlock != null) {
                with(obtainInverseLayerScope()) { inverseTransform(density, layerBlock) }
            }
        }) {
            if (sources.isNotEmpty()) drawSourcesFor(coordinates) else drawExportedFor(coordinates)
        }
    }

    /**
     * A glass exported here (drawBackdrop's exportedBackdrop: the tab bar's glass, for its
     * selection lens) records into [graphicsLayer] and sets [layerCoordinates], with no page source.
     * Reported: a tap or a drag on the Liquid Glass tab bar left the selection pill fully see-through
     * (the bare page, no glass) until it landed and the flat pill took over with a jump: only the
     * page sources were drawn here, so the lens refracted the page, the fill and the tabs, never
     * the bar's glass under them.
     */
    private fun DrawScope.drawExportedFor(target: LayoutCoordinates) {
        val c = layerCoordinates ?: return
        if (!c.isAttached || graphicsLayer.isReleased || graphicsLayer.size.width <= 0) return
        val o = relativeOffset(c, target)
        withTransform({ translate(-o.x, -o.y) }) { drawLayer(graphicsLayer) }
    }

    private fun obtainInverseLayerScope(): InverseLayerScope {
        return inverseLayerScope?.apply { reset() }
            ?: InverseLayerScope().also { inverseLayerScope = it }
    }
}

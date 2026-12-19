/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/components/Common.kt (SignInBanner's press spring) at edc1e6f.
 * Modified for DanyFy, 2026-10.
 */
package com.music.spotui.ui.immersive.components

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.traverseAncestors
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.look.LocalReduceMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A neutral press/focus/hover shade for Immersive controls, drawn inside their clipped surface. */
internal object ImmersivePressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressBackground(interactionSource)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = javaClass.hashCode()
}

private class PressBackground(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private val presses = mutableSetOf<PressInteraction.Press>()
    private var focused = false
    private var hovered = false
    private var shade = 0f

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses.add(interaction)
                    is PressInteraction.Release -> presses.remove(interaction.press)
                    is PressInteraction.Cancel -> presses.remove(interaction.press)
                    is FocusInteraction.Focus -> focused = true
                    is FocusInteraction.Unfocus -> focused = false
                    is HoverInteraction.Enter -> hovered = true
                    is HoverInteraction.Exit -> hovered = false
                }
                val nextShade = when {
                    presses.isNotEmpty() -> 0.14f
                    focused -> 0.08f
                    hovered -> 0.04f
                    else -> 0f
                }
                if (shade != nextShade) {
                    shade = nextShade
                    invalidateDraw()
                }
            }
        }
    }

    override fun onDetach() {
        presses.clear()
        focused = false
        hovered = false
        shade = 0f
    }

    override fun ContentDrawScope.draw() {
        if (shade > 0f) drawRect(Color.Gray, alpha = shade)
        drawContent()
    }
}

/**
 * Tactile spring press scale applied cleanly via [ModifierNodeElement]: zero `composed` overhead
 * and zero GPU layer at rest (allocates its [Animatable] and attaches a layer only while scaling).
 * Place BEFORE `.clip(...)` / `.background(...)` so the entire button container shrinks under the
 * finger and springs back on release. Cancels cleanly when a scroll takes over past touch slop.
 *
 * When [mirrorInteraction] is provided, press/release/cancel interactions are forwarded to that
 * parent source (e.g. a top-bar glass pill containing action buttons).
 */
fun Modifier.immersivePressScale(
    pressedScale: Float = 0.96f,
    enabled: Boolean = true,
    mirrorInteraction: MutableInteractionSource? = null,
): Modifier = this then ImmersivePressScaleElement(pressedScale, enabled, mirrorInteraction)

private object PressScaleTraverseKey

private data class ImmersivePressScaleElement(
    val pressedScale: Float,
    val enabled: Boolean,
    val mirrorInteraction: MutableInteractionSource?,
) : ModifierNodeElement<ImmersivePressScaleNode>() {
    override fun create() = ImmersivePressScaleNode(pressedScale, enabled, mirrorInteraction)

    override fun update(node: ImmersivePressScaleNode) {
        if (node.mirrorInteraction != mirrorInteraction) {
            node.cancelMirroredPress()
            node.mirrorInteraction = mirrorInteraction
        }
        if (node.pressedScale != pressedScale) {
            node.pressedScale = pressedScale
            if (pressedScale == 1f) node.resetScaleImmediately()
        }
        if (node.enabled != enabled) {
            node.enabled = enabled
            if (!enabled) node.cancelActivePress()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "immersivePressScale"
        properties["pressedScale"] = pressedScale
        properties["enabled"] = enabled
    }
}

private class ImmersivePressScaleNode(
    var pressedScale: Float,
    var enabled: Boolean,
    var mirrorInteraction: MutableInteractionSource?,
) : Modifier.Node(), LayoutModifierNode, PointerInputModifierNode, CompositionLocalConsumerModifierNode, TraversableNode {

    override val traverseKey: Any = PressScaleTraverseKey

    private var anim: Animatable<Float, AnimationVector1D>? = null
    private var hasActiveLayer: Boolean = false
    private var needsPlacementReset: Boolean = false
    private var scaleJob: Job? = null
    private var activePointerId: Long? = null
    private var yieldedPointerId: Long? = null
    private var downPos: Offset = Offset.Zero
    private var isPressed: Boolean = false
    private var mirroredPress: PressInteraction.Press? = null
    private var fallbackReduceMotion: Boolean? = null

    private fun yieldPointer(pointerId: Long) {
        if (activePointerId == pointerId) {
            yieldedPointerId = pointerId
            if (isPressed) {
                activePointerId = null
                setPressed(pressed = false, position = downPos, cancelled = true)
            }
        }
    }

    private fun reduceMotion(): Boolean {
        currentValueOf(LocalReduceMotion)?.let { return it }
        fallbackReduceMotion?.let { return it }
        val reduced = runCatching {
            val ctx = currentValueOf(LocalContext)
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        fallbackReduceMotion = reduced
        return reduced
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (!enabled) return
        when (pass) {
            PointerEventPass.Initial -> {
                val activeId = activePointerId
                if (activeId == null) {
                    val down = pointerEvent.changes.firstOrNull { it.pressed && !it.previousPressed && !it.isConsumed } ?: return
                    val id = down.id.value
                    activePointerId = id
                    yieldedPointerId = null
                    downPos = down.position
                    // Inner pressable controls (e.g. More button inside a clickable row) take
                    // ownership so the outer row does not falsely shrink alongside the child.
                    traverseAncestors(PressScaleTraverseKey) { ancestor ->
                        (ancestor as? ImmersivePressScaleNode)?.yieldPointer(id)
                        true
                    }
                } else {
                    val change = pointerEvent.changes.firstOrNull { it.id.value == activeId }
                    if (change == null) {
                        activePointerId = null
                        yieldedPointerId = null
                        setPressed(pressed = false, position = downPos, cancelled = true)
                    } else if (!change.pressed) {
                        activePointerId = null
                        yieldedPointerId = null
                        setPressed(pressed = false, position = change.position, cancelled = false)
                    } else {
                        val slop = currentValueOf(LocalViewConfiguration).touchSlop
                        if ((change.position - downPos).getDistance() > slop) {
                            activePointerId = null
                            yieldedPointerId = null
                            setPressed(pressed = false, position = change.position, cancelled = true)
                        }
                    }
                }
            }
            PointerEventPass.Final -> {
                val activeId = activePointerId ?: return
                if (yieldedPointerId == activeId) {
                    activePointerId = null
                    yieldedPointerId = null
                    return
                }
                val change = pointerEvent.changes.firstOrNull { it.id.value == activeId } ?: return
                if (!isPressed) {
                    if (change.pressed) {
                        setPressed(pressed = true, position = downPos, cancelled = false)
                    }
                } else if (change.pressed && change.previousPressed && change.isConsumed) {
                    // A scroll, swipe-back, or drag-to-reorder gesture claimed this drag before slop.
                    activePointerId = null
                    yieldedPointerId = null
                    setPressed(pressed = false, position = change.position, cancelled = true)
                }
            }
            else -> Unit
        }
    }

    override fun onCancelPointerInput() {
        cancelActivePress()
    }

    override fun onAttach() {
        if (needsPlacementReset) {
            needsPlacementReset = false
            invalidatePlacement()
        }
    }

    override fun onReset() {
        resetOnDeactivateOrDetach()
    }

    override fun onDetach() {
        resetOnDeactivateOrDetach()
    }

    private fun resetOnDeactivateOrDetach() {
        activePointerId = null
        yieldedPointerId = null
        cancelMirroredPress()
        scaleJob?.cancel()
        scaleJob = null
        isPressed = false
        val hadLayer = hasActiveLayer || anim != null
        anim = null
        if (hasActiveLayer) hasActiveLayer = false
        if (hadLayer) {
            needsPlacementReset = true
            if (isAttached) invalidatePlacement()
        }
        fallbackReduceMotion = null
    }

    fun resetScaleImmediately() {
        scaleJob?.cancel()
        scaleJob = null
        anim = null
        if (hasActiveLayer) {
            hasActiveLayer = false
            if (isAttached) invalidatePlacement() else needsPlacementReset = true
        }
    }

    fun cancelActivePress() {
        activePointerId = null
        yieldedPointerId = null
        setPressed(pressed = false, position = downPos, cancelled = true)
    }

    fun cancelMirroredPress() {
        mirroredPress?.let { mirrorInteraction?.tryEmit(PressInteraction.Cancel(it)) }
        mirroredPress = null
    }

    private fun setPressed(pressed: Boolean, position: Offset, cancelled: Boolean) {
        if (pressed) {
            if (mirroredPress == null && mirrorInteraction != null) {
                mirroredPress = PressInteraction.Press(position).also { mirrorInteraction?.tryEmit(it) }
            }
        } else {
            mirroredPress?.let {
                mirrorInteraction?.tryEmit(
                    if (cancelled) PressInteraction.Cancel(it) else PressInteraction.Release(it),
                )
            }
            mirroredPress = null
        }

        if (isPressed == pressed) return
        isPressed = pressed

        if (pressedScale == 1f) return
        if (reduceMotion()) {
            if (hasActiveLayer && isAttached) {
                scaleJob?.cancel()
                scaleJob = null
                anim = null
                hasActiveLayer = false
                invalidatePlacement()
            }
            return
        }
        if (!isAttached) return
        if (pressed) {
            val a = anim ?: Animatable(1f).also { anim = it }
            scaleJob?.cancel()
            if (!hasActiveLayer) {
                hasActiveLayer = true
                invalidatePlacement()
            }
            scaleJob = coroutineScope.launch {
                a.animateTo(pressedScale, ImmersiveMotion.pressSpring())
            }
        } else {
            val a = anim ?: return
            scaleJob?.cancel()
            scaleJob = coroutineScope.launch {
                a.animateTo(1f, ImmersiveMotion.releaseSpring())
                if (!isPressed && a.value == 1f && hasActiveLayer) {
                    hasActiveLayer = false
                    invalidatePlacement()
                }
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            if (!hasActiveLayer) {
                placeable.place(0, 0)
            } else {
                // Read anim.value ONLY inside layerBlock so animation frames update the GPU layer
                // directly with zero per-frame placement/layout invalidations.
                placeable.placeWithLayer(0, 0) {
                    val s = if (hasActiveLayer) (anim?.value ?: 1f) else 1f
                    scaleX = s
                    scaleY = s
                }
            }
        }
    }
}

/**
 * Tap and long-press for Immersive cards, buttons and rows with a press spring.
 * Uses [indication] = null by default so unclipped cards and covers do not flash an unclipped
 * rectangular shade; pass [ImmersivePressIndication] when placed inside a clipped container.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.immersiveClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    pressedScale: Float = 0.97f,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    indication: Indication? = null,
): Modifier {
    val base = this
        .immersivePressScale(pressedScale = pressedScale, enabled = enabled)
        // A mouse's right click opens the same menu as the long press (DeX, tablets).
        .secondaryClick(if (enabled) onLongClick else null)
    if (onLongClick == null) {
        return base.combinedClickable(
            interactionSource = null,
            indication = indication,
            enabled = enabled,
            role = role,
            onClick = onClick,
            onLongClick = null,
        )
    }
    return base.composed {
        val haptics = LocalHapticFeedback.current
        combinedClickable(
            interactionSource = null,
            indication = indication,
            enabled = enabled,
            role = role,
            onClick = onClick,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
        )
    }
}

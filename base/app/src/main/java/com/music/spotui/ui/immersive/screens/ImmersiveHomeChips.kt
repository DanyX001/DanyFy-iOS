/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/SearchScreen.kt (SearchFilterTabs) at edc1e6f.
 * Modified for DanyFy, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersivePressIndication
import com.music.spotui.ui.immersive.components.immersivePressScale
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.look.rememberReduceMotion

private val ChipUnselectedFill = Color.White.copy(alpha = 0.10f)
private val ChipUnselectedRim = Color.White.copy(alpha = 0.12f)
private val FilterTabShape = RoundedCornerShape(10.dp)
private val ChipFadeSpec = tween<Color>(ImmersiveMotion.FADE_MS)
private val ChipSnapSpec = snap<Color>()

/** High-contrast foreground colour for text/icons on a filled [Immersive.Accent] capsule. */
internal fun accentContentColor(accent: Color): Color =
    if (accent.luminance() > 0.42f) Color.Black else Color.White

/**
 * Immersive filter capsules: translucent glass-veil pills at rest, luminous accent or inverted
 * capsules when selected. They scroll sideways so a long label set never squeezes the text, and
 * the gutter padding sits inside the scroll so it scrolls with them. Shared by the Home facets,
 * the Search filters and the Library kinds.
 */
@Composable
internal fun ImmersiveChipRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(PaddingValues(horizontal = Immersive.Gutter, vertical = 6.dp)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** One capsule pill of an [ImmersiveChipRow]. */
@Composable
internal fun ImmersiveChip(
    label: String,
    selected: Boolean,
    shape: Shape = CircleShape,
    accented: Boolean = false,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val reduce = rememberReduceMotion()
    val spec = if (reduce) ChipSnapSpec else ChipFadeSpec
    val accentColor = Immersive.Accent
    val accentContent = accentContentColor(accentColor)
    val fillState = animateColorAsState(
        targetValue = when {
            selected && accented -> accentColor
            selected -> Immersive.Text
            else -> ChipUnselectedFill
        },
        animationSpec = spec,
        label = "chipFill",
    )
    val rimState = animateColorAsState(
        targetValue = if (selected) Color.Transparent else ChipUnselectedRim,
        animationSpec = spec,
        label = "chipRim",
    )
    val textColorState = animateColorAsState(
        targetValue = when {
            selected && accented -> accentContent
            selected -> Immersive.Page
            else -> Immersive.Text
        },
        animationSpec = spec,
        label = "chipText",
    )
    val subhead = Immersive.Subhead
    val textStyle = remember(subhead, selected) {
        subhead.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
    val textColor = remember(textColorState) { ColorProducer { textColorState.value } }
    Box(
        modifier = Modifier
            .immersivePressScale(pressedScale = 0.94f)
            .heightIn(min = 34.dp)
            .clip(shape)
            .drawWithCache {
                val strokeWidth = minOf(kotlin.math.ceil(0.5.dp.toPx()), size.minDimension / 2f)
                val halfStroke = strokeWidth / 2f
                val topLeft = Offset(halfStroke, halfStroke)
                val borderSize = Size(
                    (size.width - strokeWidth).coerceAtLeast(0f),
                    (size.height - strokeWidth).coerceAtLeast(0f),
                )
                val stroke = Stroke(width = strokeWidth)
                val outline = shape.createOutline(size, layoutDirection, this)
                val simpleCornerRadius = (outline as? Outline.Rounded)?.roundRect
                    ?.takeIf { it.isSimple }
                    ?.topLeftCornerRadius
                    ?.let { r ->
                        CornerRadius(
                            (r.x - halfStroke).coerceAtLeast(0f),
                            (r.y - halfStroke).coerceAtLeast(0f),
                        )
                    }
                val genericStroke = if (outline !is Outline.Rectangle && simpleCornerRadius == null) {
                    Stroke(width = strokeWidth * 2f)
                } else {
                    null
                }
                onDrawWithContent {
                    val fill = fillState.value
                    if (fill.alpha > 0f) drawRect(fill)
                    drawContent()
                    val rim = rimState.value
                    if (rim.alpha > 0.005f) {
                        when {
                            simpleCornerRadius != null -> drawRoundRect(
                                color = rim,
                                topLeft = topLeft,
                                size = borderSize,
                                cornerRadius = simpleCornerRadius,
                                style = stroke,
                            )
                            outline is Outline.Rectangle -> drawRect(
                                color = rim,
                                topLeft = topLeft,
                                size = borderSize,
                                style = stroke,
                            )
                            else -> drawOutline(
                                outline = outline,
                                color = rim,
                                style = genericStroke!!,
                            )
                        }
                    }
                }
            }
            .semantics { this.selected = selected }
            // Only a pill that is not already selected has anything to report: re-tapping the
            // current one changes nothing, so buzzing for it would be feedback for a no-op.
            .clickable(interactionSource = null, indication = ImmersivePressIndication, role = Role.Button) {
                if (!selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = textStyle,
            color = textColor,
            maxLines = 1,
        )
    }
}

/** The catalogue filters, with optional subcategories underneath. */
@Composable
internal fun ImmersiveHomeFacets(
    facet: String,
    labels: Map<String, String>,
    podcasts: Boolean,
    select: (String) -> Unit,
) {
    val parent = com.music.spotui.data.entity.HomeSubChips.parentOf(facet) ?: facet
    val subs = com.music.spotui.data.entity.HomeSubChips.byParent[parent].orEmpty()
    ImmersiveChipRow {
        labels.forEach { (id, label) ->
            if (podcasts || id.isEmpty() || id == "music-chip") {
                HomeFilterTab(label, selected = parent == id) {
                    if (facet != id) select(id)
                }
            }
        }
    }
    if (subs.isNotEmpty()) {
        ImmersiveChipRow {
            subs.forEach { (id, label) ->
                ImmersiveChip(label, selected = facet == id) { select(if (facet == id) parent else id) }
            }
        }
    }
}

@Composable
private fun HomeFilterTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val subhead = Immersive.Subhead
    val labelStyle = remember(subhead, selected) {
        subhead.copy(
            color = if (selected) Immersive.Text else Immersive.TextSecondary,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
    Box(
        modifier = Modifier
            .immersivePressScale(pressedScale = 0.93f)
            .heightIn(min = 40.dp)
            .clip(FilterTabShape)
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = ImmersivePressIndication,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp)
            .then(if (selected) Modifier.drawBehind {
                val width = 2.dp.toPx()
                val bottom = size.height - width / 2
                drawLine(Immersive.Accent, Offset(0f, bottom), Offset(size.width, bottom), width)
            } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = labelStyle,
            maxLines = 1,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

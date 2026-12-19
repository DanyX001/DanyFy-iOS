/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/ExploreScreen.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.danyfy.api.Category
import com.danyfy.engine.R
import com.danyfy.host.android.DanyFyRuntime
import com.danyfy.power.PerformanceMode
import com.music.spotui.data.api.Features
import com.music.spotui.ui.components.spotifyImageUrl
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveThumbnailBorder
import kotlinx.coroutines.CancellationException

/** Genre key of the "New releases" tile, opened in its own screen (same key as the Classic screen). */
internal const val ImmersiveNewReleasesGenre = "new-releases"

/** One "Browse all" tile: a category's title, colour and artwork. */
internal data class BrowseTile(val key: String, val title: String, val color: Color, val image: String)

/** The catalogue's categories. New releases is available while the categories load. */
@Composable
internal fun rememberBrowseTiles(): List<BrowseTile> {
    val newReleases = stringResource(R.string.browse_new_releases)
    val accent = Immersive.Accent
    val categories by produceState(initialValue = emptyList<Category>()) {
        value = try {
            DanyFyRuntime.api.home.categories()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    return remember(categories, newReleases, accent) {
        listOf(BrowseTile(ImmersiveNewReleasesGenre, newReleases, accent, "")) +
            categories
                .filter { Features.PODCASTS || !it.title.contains("odcast", ignoreCase = true) }
                .map { c ->
                    val color = runCatching { Color(android.graphics.Color.parseColor(c.color ?: "#333333")) }
                        .getOrDefault(Color(0xFF333333))
                    BrowseTile(c.uri, c.title, color, c.images.firstOrNull()?.url.orEmpty())
                }
    }
}

/** A row of [columns] browse tiles; a short last row keeps its tiles the size of a full row's. */
@Composable
internal fun BrowseTileRow(
    row: List<BrowseTile>,
    columns: Int,
    onClick: (BrowseTile) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(TileSpacing),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter).padding(bottom = TileSpacing),
    ) {
        row.forEach { tile ->
            BrowseTileCard(
                tile = tile,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 94.dp)
                    .aspectRatio(TileAspect)
                    .immersiveClickable(onClick = { onClick(tile) })
                    .clip(Immersive.CoverLarge),
            )
        }
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** The category's artwork and colour, with an opaque lower edge for its name. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun BrowseTileCard(tile: BrowseTile, modifier: Modifier = Modifier) {
    val scrim = remember(tile.color) {
        val shade = lerp(tile.color, Color.Black, 0.81f)
        Brush.verticalGradient(
            0.12f to shade.copy(alpha = 0.08f),
            0.52f to shade.copy(alpha = 0.55f),
            0.82f to shade.copy(alpha = 0.94f),
            1f to shade,
        )
    }
    val artwork = spotifyImageUrl(tile.image)
    Box(modifier = modifier.background(tile.color).immersiveThumbnailBorder(Immersive.CoverLarge)) {
        if (artwork != null) {
            val decodePx = if (PerformanceMode.low) 256 else 384
            val resize = remember(decodePx) {
                { request: com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> -> request.override(decodePx) }
            }
            GlideImage(
                model = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = resize,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                imageVector = if (tile.key == ImmersiveNewReleasesGenre) Icons.Rounded.NewReleases else Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.52f),
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(32.dp),
            )
        }
        Box(Modifier.matchParentSize().background(scrim))
        Text(
            text = tile.title,
            style = Immersive.BodyStrong.copy(fontWeight = FontWeight.Bold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 13.dp, vertical = 12.dp),
        )
    }
}

/** Gap between tiles, in both directions. */
private val TileSpacing = 12.dp

/** Width over height; two 411 dp phone columns leave about 118 dp of height per tile. */
private const val TileAspect = 1.52f

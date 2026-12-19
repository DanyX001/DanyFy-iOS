// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.music.spotui.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import com.danyfy.power.PerformanceMode
import kotlinx.coroutines.delay

/**
 * Give the first shelves a head start. After one short delay the lazy list can compose more
 * shelves as needed. Read this state inside shelf items so the whole feed stays out of the update.
 */
@Composable
fun rememberHomeReveal(facet: String, count: Int): State<Int> {
    val low = PerformanceMode.low
    val initial = if (low) 1 else 2
    val revealed = remember(facet, low) { mutableIntStateOf(initial) }
    LaunchedEffect(revealed, count) {
        if (count <= revealed.intValue) return@LaunchedEffect
        delay(if (low) 90L else 55L)
        revealed.intValue = Int.MAX_VALUE
    }
    return revealed
}

/** Keep each shelf's horizontal lookahead while the vertical list stays in charge of when it starts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberHomeShelfState(): LazyListState {
    val prefetch = remember {
        object : LazyListPrefetchStrategy by LazyListPrefetchStrategy() {
            override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) = Unit
        }
    }
    return rememberLazyListState(prefetchStrategy = prefetch)
}

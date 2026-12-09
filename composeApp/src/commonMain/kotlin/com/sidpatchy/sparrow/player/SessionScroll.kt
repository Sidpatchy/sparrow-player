package com.sidpatchy.sparrow.player

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*

@Composable
internal fun rememberSessionList(c: PlayerController, location: String): LazyListState {
    val initial = remember(location) { c.savedScroll(location) }
    val state = key(location) { rememberLazyListState(initial.index, initial.offset) }
    LaunchedEffect(c, location, state) {
        snapshotFlow {
                SavedScroll(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
            }
            .collect { c.saveScroll(location, it) }
    }
    return state
}

@Composable
internal fun rememberSessionGrid(c: PlayerController, location: String): LazyGridState {
    val initial = remember(location) { c.savedScroll(location) }
    val state = key(location) { rememberLazyGridState(initial.index, initial.offset) }
    LaunchedEffect(c, location, state) {
        snapshotFlow {
                SavedScroll(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
            }
            .collect { c.saveScroll(location, it) }
    }
    return state
}

@Composable
internal fun rememberSessionScroll(c: PlayerController, location: String): ScrollState {
    val initial = remember(location) { c.savedScroll(location).offset }
    val state = key(location) { rememberScrollState(initial) }
    LaunchedEffect(c, location, state) {
        snapshotFlow { SavedScroll(offset = state.value) }.collect { c.saveScroll(location, it) }
    }
    return state
}

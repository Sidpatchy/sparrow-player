package com.sidpatchy.sparrow.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.sidpatchy.sparrow.opensubsonic.Artist
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Track

internal val LocalRomanizedArtists = staticCompositionLocalOf { false }

internal fun Artist.displayName(romanized: Boolean): String =
    if (romanized) sparrowRomanizedName ?: name else name

internal fun Track.displayArtist(romanized: Boolean): String =
    if (romanized) sparrowRomanizedArtist ?: artist else artist

internal fun Album.displayArtist(romanized: Boolean): String =
    if (romanized) sparrowRomanizedArtist ?: artist else artist

internal val Artist.displayName: String
    @Composable get() = displayName(LocalRomanizedArtists.current)

internal val Track.displayArtist: String
    @Composable get() = displayArtist(LocalRomanizedArtists.current)

internal val Album.displayArtist: String
    @Composable get() = displayArtist(LocalRomanizedArtists.current)

internal val Album.displayVersion: String?
    get() = version?.takeUnless { it.isBlank() || it.equals(name, ignoreCase = true) }

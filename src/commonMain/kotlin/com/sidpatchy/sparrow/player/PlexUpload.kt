package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.PlexImportStatus
import com.sidpatchy.sparrow.extensions.SparrowClient

internal expect suspend fun uploadLocalPlexSnapshot(
    api: SparrowClient,
    source: String,
): PlexImportStatus?

// ForbiddenImport: data-layer self-imports are legitimate; Phase 0 com.clibeats.data.* pattern is over-broad.
@file:Suppress("ForbiddenImport", "MaxLineLength")

package com.clibeats.data.local.mapper

import com.clibeats.data.local.entity.SongEntity
import com.clibeats.domain.model.Track

fun SongEntity.toDomain(): Track =
    Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
        streamUrl = streamUrl,
        providerId = providerId,
        addedAt = cachedAt ?: 0L,
    )

fun Track.toEntity(
    existingLocalPath: String? = null,
    existingCachedAt: Long? = null,
): SongEntity =
    SongEntity(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
        streamUrl = streamUrl,
        providerId = providerId,
        localPath = existingLocalPath,
        cachedAt = existingCachedAt,
    )

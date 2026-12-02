package dev.jordond.filmstrip.ffmpeg.internal.probe

import kotlin.time.Duration

internal expect suspend fun movieLengthAt(path: String): Duration?

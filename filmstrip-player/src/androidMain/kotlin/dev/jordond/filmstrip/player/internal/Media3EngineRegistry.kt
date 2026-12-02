package dev.jordond.filmstrip.player.internal

import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.CompositionPlayer
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(ExperimentalApi::class)
internal fun engineFor(player: CompositionPlayer): Media3PlayerEngine? = engines[player]

internal val engines = ConcurrentHashMap<CompositionPlayer, Media3PlayerEngine>()

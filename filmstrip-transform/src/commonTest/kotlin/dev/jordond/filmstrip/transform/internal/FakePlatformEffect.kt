package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.audio.PlatformAudioEffect
import dev.jordond.filmstrip.effect.PlatformEffect

internal expect fun fakePlatformEffect(): PlatformEffect

internal expect fun fakePlatformAudioEffect(): PlatformAudioEffect

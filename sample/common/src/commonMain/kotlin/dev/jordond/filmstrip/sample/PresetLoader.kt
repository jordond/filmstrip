package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.media.MediaSource

public expect suspend fun loadPreset(preset: SamplePreset): MediaSource

public expect val presetsAvailable: Boolean

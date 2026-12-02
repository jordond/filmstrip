package dev.jordond.filmstrip.sample.stories

internal enum class InputMode { Touch, Pointer }

internal expect fun inputMode(): InputMode

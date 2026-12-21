package dev.jordond.filmstrip.filekit.compose

import dev.jordond.filmstrip.filekit.toPlatformFileOrNull
import dev.jordond.filmstrip.media.MediaOutput
import io.github.vinceglb.filekit.PlatformFile

internal actual fun MediaOutput.sharedFile(): PlatformFile? = toPlatformFileOrNull()

package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.filePathOf
import io.github.vinceglb.filekit.PlatformFile
import java.io.File

public actual fun PlatformFile.toMediaSource(): MediaSource = MediaSource.ofPath(file.absolutePath)

public actual fun PlatformFile.toImageSource(): ImageSource = ImageSource.ofPath(file.absolutePath)

public actual fun PlatformFile.toMediaSink(): MediaSink = MediaSink.ofPath(file.absolutePath)

internal actual fun platformFileAt(path: String): PlatformFile = PlatformFile(File(path))

internal actual fun platformFileOf(uri: String): PlatformFile? = filePathOf(uri)?.let { PlatformFile(File(it)) }

internal actual fun unparseableUriMessage(uri: String): String = "$uri is not a local file: URL."

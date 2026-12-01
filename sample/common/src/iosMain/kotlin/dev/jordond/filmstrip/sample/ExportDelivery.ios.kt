package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink

public actual fun exportSink(): MediaSink = MediaSink.temporary()

public actual fun saveExport(output: MediaOutput): Unit = Unit

public actual fun releaseExport(output: MediaOutput): Unit = Unit

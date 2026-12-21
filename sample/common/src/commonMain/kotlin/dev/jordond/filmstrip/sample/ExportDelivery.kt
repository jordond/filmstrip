package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink

public expect fun exportSink(): MediaSink

public expect fun saveExport(output: MediaOutput)

public expect fun releaseExport(output: MediaOutput)

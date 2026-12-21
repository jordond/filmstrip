package dev.jordond.filmstrip.media3.internal.failure

import androidx.media3.common.PlaybackException
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.diagnostics.chainOf
import java.util.concurrent.TimeoutException

/**
 * Tells whether media3 failed processing video frames because its GL thread did not answer in time.
 *
 * media3 waits a fixed time for the GL thread when a surface changes or a seek flushes the effect chain, and fails
 * playback with [PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED] when it runs out. The [TimeoutException]
 * it gave up with sits somewhere under it. The same source plays when it is prepared again.
 *
 * @return True when the code is frame processing and any level of the chain is a [TimeoutException].
 */
@InternalFilmstripApi
public fun PlaybackException.timedOutProcessingFrames(): Boolean =
  errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED &&
    chainOf<Throwable>(this) { it.cause }.any { it is TimeoutException }

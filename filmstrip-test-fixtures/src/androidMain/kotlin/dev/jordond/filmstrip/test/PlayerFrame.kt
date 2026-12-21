package dev.jordond.filmstrip.test

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.inspector.frame.FrameExtractor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

private const val FRAME_TIMEOUT_SECONDS = 60L

public fun eightBitFrameThroughPlayerAt(
  video: File,
  at: Duration,
): Bitmap {
  val context = InstrumentationRegistry.getInstrumentation().targetContext
  val extractor =
    FrameExtractor
      .Builder(context, MediaItem.fromUri(Uri.fromFile(video)))
      .setSeekParameters(SeekParameters.EXACT)
      .build()
  return try {
    val frame = extractor.getFrame(at.inWholeMilliseconds).get(FRAME_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    check(frame.bitmap.config == Bitmap.Config.ARGB_8888) {
      "the frame at $at came back as ${frame.bitmap.config}, not ARGB_8888"
    }
    frame.bitmap
  } finally {
    extractor.close()
  }
}

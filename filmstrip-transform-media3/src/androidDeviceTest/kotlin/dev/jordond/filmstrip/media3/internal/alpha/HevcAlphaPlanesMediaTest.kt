package dev.jordond.filmstrip.media3.internal.alpha

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test

@UnstableApi
class HevcAlphaPlanesMediaTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun thePlanesReadTheRampExactlyAtEveryStopIncludingBackwards() {
    planes { planes ->
      for (frame in listOf(0, 7, 22, 29, 3)) assertPlane(planes.planeAt(frame * FRAME_US), frame)
    }
  }

  @Test
  fun thePlanesReadTheRampExactlyFrameByFrame() {
    planes { planes ->
      for (frame in 0 until WebmAlphaClips.RAMP_FRAMES) assertPlane(planes.planeAt(frame * FRAME_US), frame)
    }
  }

  @Test
  fun aTimeBetweenFramesReadsOpaqueAndTheFrameAfterItReadsItsOwn() {
    planes { planes ->
      val between = planes.planeAt(7 * FRAME_US + FRAME_US * 3 / 10)
      between.codes.all { it.toInt() and 0xFF == OPAQUE_CODE } shouldBe true
      assertPlane(planes.planeAt(8 * FRAME_US), 8)
    }
  }

  private fun assertPlane(
    plane: AlphaPlane,
    frame: Int,
  ) {
    plane.width shouldBe HevcAlphaClips.RAMP_WIDTH
    plane.height shouldBe HevcAlphaClips.RAMP_HEIGHT
    plane.timeUs shouldBe frame * FRAME_US
    for ((row, expected) in listOf(
      TOP_ROW to WebmAlphaClips.alphaAt(frame),
      BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(frame),
    )) {
      for (column in listOf(LEFT_COLUMN, RIGHT_COLUMN)) {
        withClue("frame $frame at row $row column $column") {
          plane.codes[row * plane.width + column].toInt() and 0xFF shouldBe expected
        }
      }
    }
  }

  private fun planes(read: (AlphaPlanes) -> Unit) {
    val file = File(context.cacheDir, NAME).apply { writeBytes(Base64.decode(HevcAlphaClips.RAMP)) }
    val planes = AlphaPlanes(DefaultDataSource.Factory(context), Uri.fromFile(file), HevcAlphaSamples(), NAME)
    try {
      read(planes)
    } finally {
      planes.close()
    }
  }

  private companion object {
    const val NAME = "planes-ramp.mov"
    const val OPAQUE_CODE = 255
    const val FRAME_US = 100_000L
    const val TOP_ROW = 20
    const val BOTTOM_ROW = 120
    const val LEFT_COLUMN = 10
    const val RIGHT_COLUMN = 180
  }
}

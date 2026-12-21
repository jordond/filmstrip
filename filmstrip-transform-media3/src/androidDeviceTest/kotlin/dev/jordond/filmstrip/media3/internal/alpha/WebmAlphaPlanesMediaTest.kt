package dev.jordond.filmstrip.media3.internal.alpha

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test

@UnstableApi
@OptIn(ExperimentalEncodingApi::class)
class WebmAlphaPlanesMediaTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun theVp9PlanesReadTheRampExactlyAtEveryStopIncludingBackwards() {
    open("ramp9.webm", WebmAlphaClips.RAMP_VP9, CodecKind.Vp9).use { planes ->
      for (frame in listOf(0, 7, 22, 3, 29, 12)) {
        assertPlane(planes.planeAt(frame * FRAME_US), frame, tolerance = 0)
      }
    }
  }

  @Test
  fun theVp8PlanesReadTheRampWithinThreeCodes() {
    open("ramp8.webm", WebmAlphaClips.RAMP_VP8, CodecKind.Vp8).use { planes ->
      for (frame in listOf(0, 7, 22, 3)) {
        assertPlane(planes.planeAt(frame * FRAME_US), frame, tolerance = VP8_TOLERANCE)
      }
    }
  }

  @Test
  fun aTimeBetweenFramesReadsOpaqueAndAFrameJustAfterItReadsItsOwnPayload() {
    open("ramp9-between.webm", WebmAlphaClips.RAMP_VP9, CodecKind.Vp9).use { planes ->
      val between = planes.planeAt(7 * FRAME_US + FRAME_US * 3 / 10)
      between.codes.all { it.toInt() and 0xFF == OPAQUE_CODE } shouldBe true
      assertPlane(planes.planeAt(8 * FRAME_US), 8, tolerance = 0)
    }
  }

  private fun assertPlane(
    plane: AlphaPlane,
    frame: Int,
    tolerance: Int,
  ) {
    plane.width shouldBe WebmAlphaClips.RAMP_WIDTH
    plane.height shouldBe WebmAlphaClips.RAMP_HEIGHT
    plane.timeUs shouldBe frame * FRAME_US
    for ((row, expected) in listOf(
      TOP_ROW to WebmAlphaClips.alphaAt(frame),
      BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(frame),
    )) {
      for (column in listOf(LEFT_COLUMN, RIGHT_COLUMN)) {
        val code = plane.codes[row * plane.width + column].toInt() and 0xFF
        withClue("frame $frame at row $row column $column") {
          code shouldBeInRange (expected - tolerance)..(expected + tolerance)
        }
      }
    }
  }

  private fun open(
    name: String,
    clip: String,
    codec: CodecKind,
  ): AlphaPlanes {
    val file = File(context.cacheDir, name).apply { writeBytes(Base64.decode(clip)) }

    return AlphaPlanes(DefaultDataSource.Factory(context), Uri.fromFile(file), WebmAlphaSamples(codec), name)
  }

  private inline fun <T> AlphaPlanes.use(block: (AlphaPlanes) -> T): T =
    try {
      block(this)
    } finally {
      close()
    }

  private companion object {
    const val OPAQUE_CODE = 255
    const val FRAME_US = 100_000L
    const val VP8_TOLERANCE = 3
    const val TOP_ROW = 5
    const val BOTTOM_ROW = 40
    const val LEFT_COLUMN = 10
    const val RIGHT_COLUMN = 50
  }
}

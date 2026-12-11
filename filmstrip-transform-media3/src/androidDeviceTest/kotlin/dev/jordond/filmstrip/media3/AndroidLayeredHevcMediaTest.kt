package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class AndroidLayeredHevcMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aLayeredHevcClipThatNeverSaysItsLayerIsAlphaExportsOpaque() =
    runTest(timeout = TIMEOUT) {
      assertPicture("exported", probe.frame(probe.export(composition(), SMALLER), MIDDLE))
    }

  @Test
  fun aLayeredHevcClipThatNeverSaysItsLayerIsAlphaReadsBackOpaque() =
    runTest(timeout = TIMEOUT) {
      assertPicture("read back", RenderedFrames(probe.context).frameAt(composition(), at = MIDDLE))
    }

  private fun composition(): Composition {
    val file = File(probe.context.cacheDir, "layered-unsaid.mov")
    file.writeAtomically { it.write(unsaid(Base64.decode(HevcAlphaClips.RAMP))) }
    return Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(file.path))))))
  }

  private fun unsaid(clip: ByteArray): ByteArray {
    val at =
      (0..clip.size - ALPHA_SEI.size).single { start ->
        ALPHA_SEI.indices.all { clip[start + it] == ALPHA_SEI[it] }
      }
    return clip.copyOf().also { it[at + 2] = OTHER_MESSAGE }
  }

  private fun assertPicture(
    context: String,
    frame: Bitmap,
  ) {
    for ((row, colour) in listOf(TOP_ROW to TOP_COLOUR, BOTTOM_ROW to BOTTOM_COLOUR)) {
      val pixel = frame.getPixel(frame.width / 2, (frame.height * row).toInt())
      val read = listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
      withClue("$context, row $row, read $read, expected $colour") {
        read.zip(colour) { one, other -> abs(one - other) }.max().toDouble() shouldBeLessThanOrEqual
          WRITTEN_COLOUR_CODES
      }
    }
  }

  private companion object {
    val ALPHA_SEI = byteArrayOf(0x4E, 0x01, 0xA5.toByte(), 0x04)
    const val OTHER_MESSAGE = 0xA6.toByte()
    val SMALLER = ExportSpec(heightPx = 96)
    val MIDDLE = 1_400.milliseconds
    const val TOP_ROW = 0.25
    const val BOTTOM_ROW = 0.75
    val TOP_COLOUR = listOf(199, 39, 39)
    val BOTTOM_COLOUR = listOf(40, 39, 199)
  }
}

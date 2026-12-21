package dev.jordond.filmstrip.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.MediaItem
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import dev.jordond.filmstrip.media3.internal.preview.Media3Span
import dev.jordond.filmstrip.media3.internal.route.FIRST_LANE
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.player.internal.Media3StillFrames
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration

class AndroidStillOwnershipTest {
  @Test
  fun aPhotoTheChainDrewIsFreed() =
    runTest {
      val source = flatPhoto()
      val drawn = Media3StillFrames(contractContext(), StillLimits()).draw(source, emptyList(), Duration.ZERO)
      drawn.recycle()

      withClue("a photo the chain drew still holds its pixels") { source.isRecycled.shouldBeTrue() }
    }

  @Test
  fun aPhotoTheChainCouldNotDrawIsFreedToo() =
    runTest {
      val source = flatPhoto()
      assertFailsWith<VideoFrameProcessingException> {
        Media3StillFrames(contractContext(), StillLimits()).draw(source, listOf(BrokenEffect), Duration.ZERO)
      }

      withClue("a chain that failed stranded the photo it was handed") { source.isRecycled.shouldBeTrue() }
    }

  @Test
  fun aPositionThatFailedLeavesTheRunsPictureAlone() =
    runTest {
      val picture = flatPhoto()
      try {
        assertFailsWith<VideoFrameProcessingException> {
          Media3StillFrames(contractContext(), StillLimits()).drawAt(picture, brokenReadback(), Duration.ZERO)
        }

        withClue("one failed position emptied the decode the whole run reads") { picture.isRecycled.shouldBeFalse() }
      } finally {
        picture.recycle()
      }
    }
}

private fun flatPhoto(): Bitmap =
  Bitmap.createBitmap(PHOTO_EDGE, PHOTO_EDGE, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

private fun brokenReadback(): Media3Readback =
  Media3Readback(
    span =
      Media3Span(
        start = Duration.ZERO,
        end = PHOTO_LENGTH,
        item = MediaItem.EMPTY,
        effects = emptyList(),
        still = true,
        shown = emptyList(),
        speed = steadySpeedSteps(1.0, Duration.ZERO),
        lane = FIRST_LANE,
      ),
    effects = listOf(BrokenEffect),
    mixedIn = emptyList(),
  )

private object BrokenEffect : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = throw VideoFrameProcessingException(BROKEN)
}

private const val BROKEN = "the test's own effect refuses to build"
private const val PHOTO_EDGE = 64

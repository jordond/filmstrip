package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class AndroidSubBlackHlgMediaTest {
  private val readback = RouteReadback(1, Int.MAX_VALUE)
  private val probe = Media3ExportProbe(Media3RoutePicker.Device) { addEffectResolver(readback.resolver) }

  @BeforeTest
  fun needsTheRoute() {
    if (Build.VERSION.SDK_INT < MEDIA3_TWO_LANE_MIN_SDK) throw AssumptionViolatedException("needs the compositor")
    assumeDecodesTenBitHevc()
  }

  @Test
  fun aCopyThroughTheCompositorReadsTheSameCodesAsTheDirectRouteAcrossSubBlack() =
    runTest(timeout = TIMEOUT) {
      probe.filmstrip.assumeEncodesHdr()
      val direct = read(composition(withLayer = false))
      val composed = read(composition(withLayer = true))

      val darkest = direct.pictures.getValue(SLOT)
      var black = 0
      for (pixel in 0 until darkest.width * darkest.height) if (darkest.codeAt(pixel, 0) == 0) black++
      withClue("the ramp must reach black for this test to mean anything") {
        black.toDouble() / (darkest.width * darkest.height) shouldBeGreaterThan SUB_BLACK_SHARE
      }
      listOf(SLOT, LATER_SLOT).forEach { slot ->
        withClue("slot $slot") {
          composed.pictures
            .getValue(slot)
            .differences(direct.pictures.getValue(slot))
            .worst shouldBe
            0
        }
      }
      withClue("negative samples reach the compositor") {
        composed.below.values.sumOf { it.first } shouldBe direct.below.values.sumOf { it.first }
      }
    }

  private class Read(
    val pictures: Map<Long, ReadPicture>,
    val below: Map<Long, Pair<Int, Float>>,
  )

  private suspend fun read(composition: Composition): Read {
    readback.clear()
    probe.export(composition, KEPT)
    return Read(
      readback.read().pictures.mapKeys { (time, _) -> outputSlotOf(time.microseconds, RATE) },
      readback.lightBelowZero.toMap().filterKeys { it >= 0 }.mapKeys { (time, _) ->
        outputSlotOf(time.microseconds, RATE)
      },
    )
  }

  private fun composition(withLayer: Boolean): Composition =
    compositionOf {
      clip(probe.fixture(SUB_BLACK)) { trim(0.seconds, 1.seconds) }
      if (withLayer) {
        track {
          placement(RECT, 0f)
          clip(probe.fixture(SUB_BLACK)) { trim(0.seconds, 1.seconds) }
        }
      }
      effects(listOf(readback.spec))
    }

  private companion object {
    const val SLOT = 8L
    const val LATER_SLOT = 20L
    const val SUB_BLACK_SHARE = 0.1
    const val SUB_BLACK = "android_export_hdr_hlg_subblack.mp4"
    val RATE = FrameRate.of(30)
    val RECT = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val KEPT =
      ExportSpec(heightPx = 180, frameRate = RATE, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
        .withHdr(HdrMode.KeepHdr)
  }
}

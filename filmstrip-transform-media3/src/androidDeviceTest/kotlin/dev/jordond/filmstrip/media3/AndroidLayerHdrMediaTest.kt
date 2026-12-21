package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class AndroidLayerHdrMediaTest {
  private val readback = RouteReadback(1, Int.MAX_VALUE)
  private val probe = Media3ExportProbe(Media3RoutePicker.Device) { addEffectResolver(readback.resolver) }

  @BeforeTest
  fun needsTheRoute() {
    if (Build.VERSION.SDK_INT < MEDIA3_TWO_LANE_MIN_SDK) {
      throw AssumptionViolatedException("a layer mixes on its own lane from API $MEDIA3_TWO_LANE_MIN_SDK")
    }
    assumeDecodesTenBitHevc()
  }

  @Test
  fun aHalfOpaqueLayerOnAKeptHlgGradeMixesInLightLikeTheSharedCodes() =
    runTest(timeout = TIMEOUT) {
      val under = slotsOf(layered(video = true, opacity = null))
      val over = slotsOf(alone(video = true))
      val mixed = slotsOf(layered(video = true, opacity = HALF))

      assertMixedInLight(under, over, mixed, layerWeightOf(HALF), "a half opaque HLG layer")
    }

  @Test
  fun aTranslucentSolidLayerOnAKeptHlgGradeMixesByItsAlphaInLight() =
    runTest(timeout = TIMEOUT) {
      val under = slotsOf(layered(video = false, opacity = null))
      val over = slotsOf(alone(video = false))
      val mixed = slotsOf(layered(video = false, opacity = 1f, color = TRANSLUCENT))

      assertMixedInLight(
        under,
        over,
        mixed,
        layerWeightOf(1f, (TRANSLUCENT.argb ushr ALPHA_SHIFT) / BYTE_MAX),
        "a half transparent solid layer",
      )
    }

  @Test
  fun aTranslucentSolidLayerInARectMixesInLightInsideItAndLeavesTheRestPlain() =
    runTest(timeout = TIMEOUT) {
      val under = slotsOf(layered(video = false, opacity = null))
      val over = slotsOf(alone(video = false))
      val mixed = slotsOf(layered(video = false, opacity = 1f, color = TRANSLUCENT, rect = RECT))

      assertMixedInLight(
        under,
        over,
        mixed,
        layerWeightOf(1f, (TRANSLUCENT.argb ushr ALPHA_SHIFT) / BYTE_MAX),
        "a half transparent solid layer in a rect",
        RECT,
      )
    }

  private fun assertMixedInLight(
    under: Map<Long, ReadPicture>,
    over: Map<Long, ReadPicture>,
    mixed: Map<Long, ReadPicture>,
    weight: Double,
    name: String,
    rect: NormalizedRect = FULL,
  ) {
    listOf(SLOT_EARLY, SLOT_MIDDLE).forEach { slot ->
      val inside = rectIn(mixed.getValue(slot), rect)
      val apart = lightApart(mixed.getValue(slot), under.getValue(slot), over.getValue(slot), weight, inside)
      if (rect != FULL) {
        withClue("$name slot $slot: the picture outside the rect") {
          untouchedOutside(mixed.getValue(slot), under.getValue(slot), inside) shouldBeLessThanOrEqual 0
        }
      }
      withClue("$name slot $slot: the mix sits ${apart.worst} codes from the shared one, $worstAt") {
        apart.worst shouldBeLessThanOrEqual MEDIA3_RGB_FRAME_LIGHT_MIX_CODES
      }
      withClue("$name slot $slot: ${apart.share} of the pixels miss the shared codes") {
        apart.share shouldBeLessThanOrEqual MEDIA3_RGB_FRAME_LIGHT_MIX_SHARE
      }
    }
  }

  private fun lightApart(
    read: ReadPicture,
    under: ReadPicture,
    over: ReadPicture,
    weight: Double,
    rect: Inside,
  ): PictureDifference {
    var worst = 0
    var differing = 0
    var counted = 0
    for (y in rect.top + INSET until rect.bottom - INSET) {
      for (x in rect.left + INSET until rect.right - INSET) {
        val pixel = y * read.width + x
        val expected = deviceReadOfMix(under.lightOf(pixel), over.lightOf(pixel), weight)
        val apart = expected.apartFrom(read.planeCodesAt(pixel))
        if (apart > worst) {
          worst = apart
          worstAt = "under ${under.lightOf(pixel).toList()} over ${over.lightOf(pixel).toList()}"
        }
        if (apart > MEDIA3_RGB_FRAME_LIGHT_MIX_CODES) differing++
        counted++
      }
    }
    return PictureDifference(worst, differing.toDouble() / counted)
  }

  private fun untouchedOutside(
    read: ReadPicture,
    under: ReadPicture,
    rect: Inside,
  ): Int {
    var worst = 0
    for (y in 0 until read.height) {
      for (x in 0 until read.width) {
        val outside =
          x < rect.left - INSET || x >= rect.right + INSET || y < rect.top - INSET || y >= rect.bottom + INSET
        if (!outside) continue
        val pixel = y * read.width + x
        for (channel in 0 until ReadPicture.CHANNELS) {
          worst = maxOf(worst, abs(read.codeAt(pixel, channel) - under.codeAt(pixel, channel)))
        }
      }
    }
    return worst
  }

  private var worstAt = ""

  private fun ReadPicture.lightOf(pixel: Int): FloatArray = FloatArray(ReadPicture.CHANNELS) { lightAt(pixel, it) }

  private fun rectIn(
    read: ReadPicture,
    rect: NormalizedRect,
  ): Inside =
    Inside(
      (rect.left * read.width).toInt(),
      (rect.top * read.height).toInt(),
      (rect.right * read.width).toInt(),
      (rect.bottom * read.height).toInt(),
    )

  private fun ReadPicture.planeCodesAt(pixel: Int): IntArray =
    tenBitCodesFromSignal(FloatArray(ReadPicture.CHANNELS) { codeAt(pixel, it) / TEN_BIT_MAX })

  private suspend fun slotsOf(composition: Composition): Map<Long, ReadPicture> {
    probe.filmstrip.assumeEncodesHdr()
    readback.clear()
    val verdict = probe.filmstrip.plan(composition, KEPT)
    if (verdict is Verdict.Incapable) {
      throw AssumptionViolatedException("this device refuses a kept HLG layer: ${verdict.reasons.map { it.message }}")
    }
    probe.export(composition, KEPT)
    return readback.read().pictures.mapKeys { (time, _) -> outputSlotOf(time.microseconds, RATE) }
  }

  private fun alone(video: Boolean): Composition =
    compositionOf {
      if (video) clip(probe.fixture(HLG_CLIP)) { trim(LAYER_FROM, LAYER_FROM + LENGTH) } else solid(SOLID, LENGTH)
      effects(listOf(readback.spec))
    }

  private fun layered(
    video: Boolean,
    opacity: Float?,
    color: ArgbColor = SOLID,
    rect: NormalizedRect = FULL,
  ): Composition =
    compositionOf {
      clip(probe.fixture(HLG_CLIP)) { trim(0.seconds, LENGTH) }
      if (opacity != null) {
        track {
          placement(rect, opacity)
          if (video) clip(probe.fixture(HLG_CLIP)) { trim(LAYER_FROM, LAYER_FROM + LENGTH) } else solid(color, LENGTH)
        }
      }
      effects(listOf(readback.spec))
    }

  private class Inside(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
  )

  private companion object {
    val RATE = FrameRate.of(30)
    val LENGTH = 1.seconds
    val LAYER_FROM = 1.seconds
    val FULL = NormalizedRect(0f, 0f, 1f, 1f)
    val RECT = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val SOLID = ArgbColor(0xFF3070A0.toInt())
    val TRANSLUCENT = ArgbColor(0x803070A0.toInt())
    const val HALF = 0.5f
    const val ALPHA_SHIFT = 24
    const val BYTE_MAX = 255.0
    const val TEN_BIT_MAX = 1023f
    const val HEIGHT = 180
    const val INSET = 6
    const val SLOT_EARLY = 8L
    const val SLOT_MIDDLE = 15L
    val KEPT =
      ExportSpec(heightPx = HEIGHT, frameRate = RATE, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
        .withHdr(HdrMode.KeepHdr)
  }
}

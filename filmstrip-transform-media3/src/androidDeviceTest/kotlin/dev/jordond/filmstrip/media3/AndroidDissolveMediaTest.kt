package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidDissolveMediaTest {
  private val readback = RouteReadback(1, Int.MAX_VALUE)
  private val probe = Media3ExportProbe(Media3RoutePicker.Device) { addEffectResolver(readback.resolver) }

  @BeforeTest
  fun needsTheRoute() {
    if (Build.VERSION.SDK_INT < MEDIA3_TWO_LANE_MIN_SDK) {
      throw AssumptionViolatedException("two pictures mix on two lanes from API $MEDIA3_TWO_LANE_MIN_SDK")
    }
  }

  @Test
  fun twoStillsMixLikeTheSharedCodeOnEverySlotOfBothWindows() =
    runTest(timeout = TIMEOUT) {
      val first = picture("dissolve_rising.png") { x, y -> ramp(x, y, rising = true) }
      val second = picture("dissolve_falling.png") { x, y -> ramp(x, y, rising = false) }
      val sides = List(CLIPS) { if (it % 2 == 0) first else second }

      assertDissolved("two stills", sides, everySlot = true)
    }

  @Test
  fun twoVideosMixLikeTheSharedCodeFromEachLane() =
    runTest(timeout = TIMEOUT) {
      assertDissolved("two videos", listOf(video(CLIP), video(CLIP_B), video(CLIP)))
    }

  @Test
  fun aVideoAndAStillMixLikeTheSharedCodeFromEachLane() =
    runTest(timeout = TIMEOUT) {
      val still = picture("dissolve_rising.png") { x, y -> ramp(x, y, rising = true) }

      assertDissolved("video and still", listOf(video(CLIP), still, video(CLIP_B)))
    }

  @Test
  fun aVideoAndASolidThatDidNotFoldMixLikeTheSharedCodeFromEachLane() =
    runTest(timeout = TIMEOUT) {
      val solid = Side(MediaSource.Solid(SOLID, LENGTH), listOf(Invert()))

      assertDissolved("video and effected solid", listOf(video(CLIP), solid, video(CLIP_B)))
    }

  @Test
  fun aToneMappedDissolveMixesLikeTheSharedCode() =
    runTest(timeout = TIMEOUT) {
      assumeDecodesTenBitHevc()

      assertDissolved(
        "tone mapped",
        listOf(video(HLG_CLIP, SECOND_HALF), video(CLIP), video(HLG_CLIP, SECOND_HALF)),
        spec = TONE_MAPPED,
      )
    }

  @Test
  fun aKeptHlgDissolveMixesInLightLikeTheSharedCodes() =
    runTest(timeout = TIMEOUT) {
      assumeDecodesTenBitHevc()
      probe.filmstrip.assumeEncodesHdr()

      assertDissolved(
        "kept HLG",
        listOf(video(HLG_CLIP, SECOND_HALF), video(HLG_CLIP, SECOND_HALF)),
        spec = KEPT,
        hlg = true,
      )
    }

  @Test
  fun aWipeASlideAndAPushBetweenClipsPlacePixelsByTheSharedEdgeFromEachLane() =
    runTest(timeout = TIMEOUT) {
      val sides = listOf(video(CLIP), video(CLIP_B), video(CLIP))
      val plain = slotsOf(sides, null)
      listOf(TransitionEdge.Start, TransitionEdge.Bottom).forEach { from ->
        listOf(TransitionKind.Wipe(from), TransitionKind.Slide(from), TransitionKind.Push(from)).forEach { kind ->
          val moved = slotsOf(sides, kind)
          WINDOWS.forEachIndexed { index, window ->
            val slot = window.first + (window.last - window.first + 1) / 2 - 1
            val progress = transitionProgressAt(slot, window, EASING)
            val outgoing = plain.getValue(slot + index * WINDOW_SLOTS)
            val incoming = plain.getValue(slot + (index + 1) * WINDOW_SLOTS)
            val read = moved.getValue(slot)
            val apart = placedApart(read, outgoing, incoming, kind, progress)
            withClue("$kind window $index slot $slot: ${apart.first} codes at ${apart.second}") {
              apart.first shouldBe 0
            }
          }
        }
      }
    }

  private suspend fun assertDissolved(
    name: String,
    sides: List<Side>,
    everySlot: Boolean = false,
    spec: ExportSpec = SPEC,
    hlg: Boolean = false,
  ) {
    val plain = slotsOf(sides, null, spec)
    val mixed = slotsOf(sides, TransitionKind.Dissolve, spec)
    val windows = WINDOWS.take(sides.size - 1)
    withClue("$name: the dissolve lays every slot of the plain edit less each window") {
      mixed.size shouldBe plain.size - windows.size * WINDOW_SLOTS
    }
    windows.forEachIndexed { index, window ->
      val shift = index * WINDOW_SLOTS
      withClue("$name: the slot before window $index is the outgoing clip alone") {
        mixed.getValue(window.first - 1).differences(plain.getValue(window.first - 1 + shift)).worst shouldBe 0
      }
      withClue("$name: the slot after window $index is the incoming clip alone") {
        mixed
          .getValue(
            window.last + 1,
          ).differences(plain.getValue(window.last + 1 + shift + WINDOW_SLOTS))
          .worst shouldBe
          0
      }
      val slots = if (everySlot) window.toList() else quarters(window)
      val aparts =
        slots.associateWith { slot ->
          val progress = transitionProgressAt(slot, window, EASING)
          val outgoing = plain.getValue(slot + shift)
          val incoming = plain.getValue(slot + shift + WINDOW_SLOTS)
          val apart =
            if (hlg) {
              lightApart(mixed.getValue(slot), outgoing, incoming, progress)
            } else {
              codesApart(mixed.getValue(slot), outgoing, incoming, progress)
            }
          Log.i(TAG, "$name window $index slot $slot progress $progress: worst ${apart.worst} share ${apart.share}")
          apart
        }
      aparts.forEach { (slot, apart) ->
        withClue("$name window $index slot $slot: the mix sits ${apart.worst} codes from the shared one") {
          apart.worst shouldBeLessThanOrEqual if (hlg) MEDIA3_RGB_FRAME_LIGHT_MIX_CODES else 0
        }
        withClue("$name window $index slot $slot: ${apart.share} of the pixels miss the shared codes") {
          apart.share shouldBeLessThanOrEqual if (hlg) MEDIA3_RGB_FRAME_LIGHT_MIX_SHARE else 0.0
        }
      }
    }
  }

  private fun codesApart(
    read: ReadPicture,
    outgoing: ReadPicture,
    incoming: ReadPicture,
    progress: Double,
  ): PictureDifference {
    var worst = 0
    var differing = 0
    val pixels = read.width * read.height
    for (pixel in 0 until pixels) {
      var apart = 0
      for (channel in 0 until ReadPicture.CHANNELS) {
        val expected = dissolvedCode(outgoing.codeAt(pixel, channel), incoming.codeAt(pixel, channel), progress)
        apart = max(apart, abs(read.codeAt(pixel, channel) - expected))
      }
      worst = max(worst, apart)
      if (apart > 0) differing++
    }
    return PictureDifference(worst, differing.toDouble() / pixels)
  }

  private fun lightApart(
    read: ReadPicture,
    outgoing: ReadPicture,
    incoming: ReadPicture,
    progress: Double,
  ): PictureDifference {
    var worst = 0
    var differing = 0
    val pixels = read.width * read.height
    for (pixel in 0 until pixels) {
      val expected =
        dissolvedHdrCodes(outgoing.planeCodesAt(pixel), incoming.planeCodesAt(pixel), progress, HdrTransfer.Hlg)
      val got = read.planeCodesAt(pixel)
      var apart = 0
      for (channel in 0 until ReadPicture.CHANNELS) apart = max(apart, abs(got[channel] - expected[channel]))
      worst = max(worst, apart)
      if (apart > 0) differing++
    }
    return PictureDifference(worst, differing.toDouble() / pixels)
  }

  private fun ReadPicture.planeCodesAt(pixel: Int): IntArray =
    tenBitCodesFromSignal(FloatArray(ReadPicture.CHANNELS) { codeAt(pixel, it) / TEN_BIT_MAX })

  private fun placedApart(
    read: ReadPicture,
    outgoing: ReadPicture,
    incoming: ReadPicture,
    kind: TransitionKind,
    progress: Double,
  ): Pair<Int, String> {
    val from =
      (kind as? TransitionKind.Wipe)?.from ?: (kind as? TransitionKind.Slide)?.from
        ?: (kind as TransitionKind.Push).from
    val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
    val reversed = from == TransitionEdge.End || from == TransitionEdge.Bottom
    val extent = if (vertical) read.height else read.width
    val edge = if (kind is TransitionKind.Wipe) wipeEdgePx(progress, extent) else slideOffsetPx(progress, extent)
    var worst = 0
    var where = ""
    for (bottomUp in 0 until read.height) {
      val row = read.height - 1 - bottomUp
      for (x in 0 until read.width) {
        val along = if (vertical) row else x
        val d = if (reversed) extent - 1 - along else along
        val later = d < edge
        val sourceD =
          when {
            later && kind !is TransitionKind.Wipe -> d + extent - edge
            !later && kind is TransitionKind.Push -> d - edge
            else -> d
          }
        val sourceAlong = if (reversed) extent - 1 - sourceD else sourceD
        val sourceX = if (vertical) x else sourceAlong
        val sourceRow = if (vertical) sourceAlong else row
        val source = if (later) incoming else outgoing
        val pixel = bottomUp * read.width + x
        val sourcePixel = (read.height - 1 - sourceRow) * read.width + sourceX
        for (channel in 0 until ReadPicture.CHANNELS) {
          val apart = abs(read.codeAt(pixel, channel) - source.codeAt(sourcePixel, channel))
          if (apart > worst) {
            worst = apart
            where = "$x,$row edge $edge"
          }
        }
      }
    }
    return worst to where
  }

  private suspend fun slotsOf(
    sides: List<Side>,
    kind: TransitionKind?,
    spec: ExportSpec = SPEC,
  ): Map<Long, ReadPicture> {
    readback.clear()
    probe.export(edit(sides, kind), spec)
    val slots = readback.read().pictures.mapKeys { (time, _) -> outputSlotOf(time.microseconds, RATE) }
    val missing = (0L until (slots.keys.maxOrNull() ?: 0L)).filter { it !in slots }
    withClue("$kind ${spec.hdr}: the export lays every slot up to its last") { missing shouldBe emptyList() }
    return slots
  }

  private fun edit(
    sides: List<Side>,
    kind: TransitionKind?,
  ): Composition =
    compositionOf {
      sides.forEachIndexed { index, side ->
        clip(side.source) {
          side.trim?.let { trim(it.first, it.second) }
          effects(side.effects)
          if (index > 0 && kind != null) transitionIn(Transition(kind, WINDOW, EASING))
        }
      }
      effects(listOf(readback.spec))
    }

  private fun quarters(window: LongRange): List<Long> {
    val count = window.last - window.first + 1
    return listOf(count / 4, count / 2, count * 3 / 4).map { window.first + it - 1 }
  }

  private fun video(
    name: String,
    from: Duration = Duration.ZERO,
  ): Side = Side(probe.fixture(name), trim = from to from + LENGTH)

  private fun picture(
    name: String,
    colourAt: (Int, Int) -> Int,
  ): Side {
    val file = File(probe.context.cacheDir, name)
    if (!file.exists()) {
      val pixels = IntArray(WIDTH * HEIGHT) { colourAt(it % WIDTH, it / WIDTH) }
      val bitmap = Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }
    return Side(MediaSource.Image(ImageSource.ofPath(file.path), LENGTH))
  }

  private class Side(
    val source: MediaSource,
    val effects: List<EffectSpec> = emptyList(),
    val trim: Pair<Duration, Duration>? = null,
  )

  private companion object {
    const val TAG = "DissolveMix"

    val MEDIA3_RGB_FRAME_LIGHT_MIX_CODES = 1
    val MEDIA3_RGB_FRAME_LIGHT_MIX_SHARE = 0.001

    const val CLIPS = 3
    const val WIDTH = 320
    const val HEIGHT = 180
    const val PNG_QUALITY = 100
    const val OPAQUE = 0xFF shl 24
    const val LOW_CODE = 24
    const val CODE_SPAN = 208
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val TEN_BIT_MAX = 1023f

    val RATE = FrameRate.of(30)
    val LENGTH = 1.seconds
    val SECOND_HALF = 1.seconds
    val WINDOW = 400.milliseconds
    const val WINDOW_SLOTS = 12
    val WINDOWS = listOf(18L..29L, 36L..47L)
    val EASING = Easing.EaseInOut
    val SOLID = ArgbColor(0xFF3070A0.toInt())

    val SPEC =
      ExportSpec(heightPx = HEIGHT, frameRate = RATE, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
    val KEPT = SPEC.withHdr(HdrMode.KeepHdr)
    val TONE_MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)

    fun ramp(
      x: Int,
      y: Int,
      rising: Boolean,
    ): Int {
      val across = LOW_CODE + x * CODE_SPAN / (WIDTH - 1)
      val down = LOW_CODE + y * CODE_SPAN / (HEIGHT - 1)
      val red = if (rising) across else LOW_CODE + CODE_SPAN - (across - LOW_CODE)
      val green = if (rising) down else across
      val blue = if (rising) (across + down) / 2 else down
      return OPAQUE or (red shl RED_SHIFT) or (green shl GREEN_SHIFT) or blue
    }
  }
}

package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidShutterMediaTest {
  private val readback = RouteReadback(keepEvery = 1, keepAtMost = KEPT)
  private val probe =
    Media3ExportProbe {
      addEffectResolver(readback.resolver)
      addEffectResolver(SmearResolver)
    }

  @Test
  fun aFrameSmearsAlongItsMotion() =
    runTest(timeout = TIMEOUT) {
      val source = movingClip(FrameRate.of(30))
      val sharp = picturesOf(Clip(source))
      val smeared = picturesOf(Clip(source, effects = listOf(Smear)))

      assertSmears(sharp, smeared, SLOT, SLOT - 1)
    }

  @Test
  fun aFastSourceSmearsFromTheFrameShownBefore() =
    runTest(timeout = TIMEOUT) {
      val source = movingClip(FrameRate.of(60))
      val sharp = picturesOf(Clip(source))
      val smeared = picturesOf(Clip(source, effects = listOf(Smear)))

      assertSmears(sharp, smeared, SLOT, SLOT - 1)
    }

  @Test
  fun aHeldFrameKeepsItsSmear() =
    runTest(timeout = TIMEOUT) {
      val source = movingClip(FrameRate.of(15))
      val sharp = picturesOf(Clip(source))
      val smeared = picturesOf(Clip(source, effects = listOf(Smear)))

      val spacing = outputSlotTime(2, RATE)
      assertSmears(sharp, smeared, HELD_SLOT, HELD_SLOT - 2, spacing)
      assertSmears(sharp, smeared, HELD_SLOT + 1, HELD_SLOT - 2, spacing)
    }

  @Test
  fun aClipOpensSharp() =
    runTest(timeout = TIMEOUT) {
      val source = movingClip(FrameRate.of(30))
      val trim = TimeRange.of(200.milliseconds, 800.milliseconds)
      val sharp = picturesOf(Clip(source, trim))
      val smeared = picturesOf(Clip(source, trim, effects = listOf(Smear)))

      smeared.first().differenceFrom(sharp.first()) shouldBeLessThan CLOSE
      assertSmears(sharp, smeared, 1, 0)
    }

  @Test
  fun aCutDoesNotSmearFromTheClipBeforeIt() =
    runTest(timeout = TIMEOUT) {
      val source = movingClip(FrameRate.of(30))
      val first = TimeRange.of(Duration.ZERO, CUT)
      val second = TimeRange.of(500.milliseconds, 900.milliseconds)
      val sharp = picturesOf(Clip(source, first), Clip(source, second))
      val smeared = picturesOf(Clip(source, first, effects = SMEARED), Clip(source, second, effects = SMEARED))

      smeared[CUT_SLOT].differenceFrom(sharp[CUT_SLOT]) shouldBeLessThan CLOSE
      assertSmears(sharp, smeared, CUT_SLOT + 1, CUT_SLOT)
    }

  @Test
  fun aSlowerSourceSmearsAlongItsOwnFrames() =
    runTest(timeout = TIMEOUT) { assertSmearsAlong(FrameRate.of(24), ClipSpeed.Normal, 4 until KEPT) }

  @Test
  fun aSlowedClipSmearsAlongItsSourceTime() =
    runTest(timeout = TIMEOUT) { assertSmearsAlong(FrameRate.of(60), ClipSpeed.Constant(0.5), 4 until KEPT) }

  @Test
  fun aRampedClipSmearsAlongItsSourceTime() =
    runTest(timeout = TIMEOUT) {
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(100.milliseconds, 0.5), SpeedPoint(400.milliseconds, 1.75)))

      assertSmearsAlong(FrameRate.of(30), ramp, 4 until KEPT)
    }

  @Test
  fun aStillPannedAcrossStaysSharp() =
    runTest(timeout = TIMEOUT) {
      val still = panned()
      val sharp = picturesOf(Clip(still, effects = listOf(PAN)))
      val smeared = picturesOf(Clip(still, effects = listOf(PAN, Smear)))

      withClue("a pan that moves") { sharp[SLOT].differenceFrom(sharp[SLOT - 1]) shouldBeGreaterThan TOLD_APART }
      sharp.zip(smeared) { plain, blurred -> blurred.differenceFrom(plain) shouldBeLessThan CLOSE }
    }

  private fun assertSmears(
    sharp: List<ReadPicture>,
    smeared: List<ReadPicture>,
    slot: Int,
    reference: Int,
    spacing: Duration = outputSlotTime(1, RATE),
  ) {
    val expected = smearedAs(sharp[reference], sharp[slot], shutterScale(FULL_SHUTTER, spacing, Duration.ZERO))

    withClue("slot $slot of a fixture that has to smear to be read") {
      sharp[slot].differenceFrom(expected) shouldBeGreaterThan TOLD_APART
    }
    withClue("slot $slot") { smeared[slot].differenceFrom(expected) shouldBeLessThan CLOSE }
  }

  private suspend fun assertSmearsAlong(
    rate: FrameRate,
    speed: ClipSpeed,
    slots: IntRange,
  ) {
    val source = movingClip(rate)
    val sharp = picturesOf(Clip(source, speed = speed))
    val smeared = picturesOf(Clip(source, effects = SMEARED, speed = speed))
    val times = List(rate.numerator / rate.denominator) { outputSlotTime(it.toLong(), rate) }
    val steps = speedStepsOf(speed, Duration.ZERO, 1.seconds, RATE)
    val shown =
      List(KEPT) { slot ->
        times[checkNotNull(nearestSourceFrame(times, steps.sourceOffsetAt(outputSlotTime(slot.toLong(), RATE))))]
      }
    val handed = shown.distinct()

    slots.forEach { slot ->
      val reference = handed[checkNotNull(shutterReference(handed, handed.indexOf(shown[slot]), Duration.ZERO))]
      assertSmears(sharp, smeared, slot, shown.indexOf(reference), shown[slot] - reference)
    }
  }

  private suspend fun picturesOf(vararg clips: Clip): List<ReadPicture> {
    readback.clear()
    probe.export(Composition(listOf(Track(clips.toList())), listOf(readback.spec)), SPEC)
    return readback
      .read()
      .pictures
      .toSortedMap()
      .values
      .toList()
  }

  private suspend fun movingClip(rate: FrameRate): MediaSource {
    val spec = SPEC.withFrameRate(rate).withVideoRate(VideoRate.Fixed(Bitrate.mbps(20)))
    val file = probe.export(Composition(listOf(Track(listOf(Clip(panned(), effects = listOf(PAN)))))), spec)
    val kept = File(probe.context.cacheDir, "shutter-${rate.numerator}.mp4")
    file.copyTo(kept, overwrite = true)
    return MediaSource.ofPath(kept.path)
  }

  private fun panned(): MediaSource {
    val picture = File(probe.context.cacheDir, "shutter-picture.png")
    picture.writeAtomically { texture().compress(Bitmap.CompressFormat.PNG, 100, it) }
    return MediaSource.Image(ImageSource.ofPath(picture.path), 1.seconds)
  }

  private fun texture(): Bitmap {
    val random = Random(1)
    val fine = DoubleArray(GRID * GRID) { random.nextDouble() }
    val pixels =
      IntArray(PICTURE.width * PICTURE.height) { index ->
        val x = index % PICTURE.width
        val y = index / PICTURE.width
        val code = (40 + 170 * (0.4 * octave(fine, x / 12.0, y / 12.0) + 0.6 * octave(fine, x / 4.0, y / 4.0))).toInt()
        Color.rgb(code, code, code)
      }
    return Bitmap.createBitmap(pixels, PICTURE.width, PICTURE.height, Bitmap.Config.ARGB_8888)
  }

  private fun octave(
    grid: DoubleArray,
    x: Double,
    y: Double,
  ): Double {
    val left = floor(x).toInt()
    val top = floor(y).toInt()

    fun knot(
      column: Int,
      row: Int,
    ): Double = grid[row.mod(GRID) * GRID + column.mod(GRID)]
    val upper = knot(left, top) * (1 - (x - left)) + knot(left + 1, top) * (x - left)
    val lower = knot(left, top + 1) * (1 - (x - left)) + knot(left + 1, top + 1) * (x - left)
    return upper * (1 - (y - top)) + lower * (y - top)
  }

  private data object Smear : EffectSpec {
    override val id: EffectId get() = EffectId("test.smear")

    override fun motionShutter(): Duration = FULL_SHUTTER
  }

  private companion object {
    val SmearResolver =
      EffectResolver { spec, _, _ ->
        val still = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        if (spec is Smear) EffectResolution.Resolved(PlatformEffect(RgbMatrix { _, _ -> still })) else null
      }
    val SMEARED = listOf(Smear)
    val RATE = FrameRate.of(30)
    val SPEC = ExportSpec(heightPx = 216, frameRate = RATE)
    val PICTURE = Size(800, 450)
    val CUT = 200.milliseconds
    val PAN =
      KenBurns(
        NormalizedRect(0f, 0f, SHOWN, SHOWN),
        NormalizedRect(ACROSS, DOWN, ACROSS + SHOWN, DOWN + SHOWN),
        Easing.Linear,
      )
    const val CUT_SLOT = 6
    const val SHOWN = 0.48f
    const val ACROSS = 0.26f
    const val DOWN = 0.2f
    const val SLOT = 6
    const val HELD_SLOT = 6
    const val KEPT = 14
    const val GRID = 64
    const val TOLD_APART = 2.0
    const val CLOSE = 0.6
  }
}

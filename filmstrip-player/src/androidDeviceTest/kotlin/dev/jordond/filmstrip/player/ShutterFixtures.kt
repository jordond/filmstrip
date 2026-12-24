package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.floor
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal suspend fun movingClip(
  rate: Int = FIXTURE_FRAME_RATE,
  length: Duration = MOVING_LENGTH,
): MediaSource {
  val picture = File(contractContext().cacheDir, "shutter-picture.png")
  picture.writeAtomically { texture().compress(Bitmap.CompressFormat.PNG, 100, it) }
  val pan =
    KenBurns(
      NormalizedRect(0f, 0f, SHOWN, SHOWN),
      NormalizedRect(ACROSS, DOWN, ACROSS + SHOWN, DOWN + SHOWN),
      Easing.Linear,
    )
  val still = MediaSource.Image(ImageSource.ofPath(picture.path), length)
  val spec =
    ExportSpec(
      heightPx = FIXTURE_FRAME.height,
      frameRate = FrameRate.of(rate),
      videoRate = VideoRate.Fixed(Bitrate.mbps(20)),
    )
  val file = export(Composition(listOf(Track(listOf(Clip(still, effects = listOf(pan)))))), spec)
  return MediaSource.ofPath(file.path)
}

private fun texture(): Bitmap {
  val random = Random(1)
  val fine = DoubleArray(GRID * GRID) { random.nextDouble() }
  val pixels =
    IntArray(PICTURE.width * PICTURE.height) { index ->
      val x = index % PICTURE.width
      val y = index / PICTURE.width
      val shade = 0.4 * octave(fine, x / 12.0, y / 12.0) + 0.6 * octave(fine, x / 4.0, y / 4.0)
      val code = (128 + CONTRAST * (shade - 0.5)).toInt().coerceIn(16, 235)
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

internal data class Smear(
  val shutter: Duration?,
) : EffectSpec {
  override val id: EffectId get() = EffectId("test.smear")

  override fun motionShutter(): Duration? = shutter
}

internal val SmearResolver =
  EffectResolver { spec, _, _ ->
    if (spec is Smear) EffectResolution.Resolved(PlatformEffect(RgbMatrix { _, _ -> IDENTITY })) else null
  }

internal class Stall(
  private val blocks: Boolean = true,
) : EffectSpec {
  @Volatile
  private var fromUs: Long? = null

  private val stamps = CopyOnWriteArrayList<Long>()

  @Volatile
  private var stalled = false

  override val id: EffectId get() = EffectId("test.stall")

  val drawn: List<Duration> get() = stamps.map { it.microseconds }

  @Volatile
  private var onLost: ((Duration) -> Unit)? = null

  fun arm(
    from: Duration,
    onLost: ((Duration) -> Unit)? = null,
  ) {
    this.onLost = onLost
    stamps.clear()
    stalled = false
    fromUs = from.inWholeMicroseconds
  }

  fun disarm() {
    fromUs = null
  }

  fun draws(timeUs: Long) {
    val from = fromUs ?: return
    val before = stamps.lastOrNull()
    if (before == timeUs) return
    stamps += timeUs
    if (!blocks || before == null) return
    if ((timeUs - before).microseconds > SHUTTER_REACH) {
      onLost?.invoke(timeUs.microseconds)
      onLost = null
      return
    }
    if (stalled || timeUs < from - 1) return
    stalled = true
    Thread.sleep(STALL.inWholeMilliseconds)
  }
}

internal val StallResolver =
  EffectResolver { spec, _, _ ->
    if (spec is Stall) {
      EffectResolution.Resolved(
        PlatformEffect(
          RgbMatrix { timeUs, _ ->
            spec.draws(timeUs)
            IDENTITY
          },
        ),
      )
    } else {
      null
    }
  }

internal val MOVING_LENGTH = 2.seconds
internal val STALL = 300.milliseconds
private val IDENTITY = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
private val PICTURE = Size(800, 450)
private const val SHOWN = 0.48f
private const val ACROSS = 0.52f
private const val DOWN = 0.4f
private const val GRID = 64
private const val CONTRAST = 170.0

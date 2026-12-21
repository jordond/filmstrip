package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import java.io.File
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun androidPhotoComposition(effects: List<EffectSpec> = emptyList()): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(MediaSource.Image(ImageSource.ofPath(androidPhotoFile().path), PHOTO_LENGTH)),
          ),
        ),
      ),
    effects = effects,
  )

internal fun androidSandwichComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(MediaSource.Image(ImageSource.ofPath(androidPhotoFile().path), PHOTO_LENGTH)),
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
          ),
        ),
      ),
  )

internal fun androidPannedPhotoComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(
              MediaSource.Image(ImageSource.ofPath(androidSplitPhotoFile().path), PHOTO_LENGTH),
              effects = listOf(FIXTURE_PAN),
            ),
          ),
        ),
      ),
  )

internal fun androidSplitPhotoFile(): File {
  val file = File(contractContext().cacheDir, SPLIT_PHOTO_NAME)
  if (file.exists()) return file

  val bitmap = Bitmap.createBitmap(FIXTURE_FRAME.width, FIXTURE_FRAME.height, Bitmap.Config.ARGB_8888)
  val canvas = Canvas(bitmap)
  val paint = Paint()
  val edge = FIXTURE_FRAME.width * PHOTO_BOUNDARY
  paint.color = Color.RED
  canvas.drawRect(0f, 0f, edge, FIXTURE_FRAME.height.toFloat(), paint)
  paint.color = Color.BLUE
  canvas.drawRect(edge, 0f, FIXTURE_FRAME.width.toFloat(), FIXTURE_FRAME.height.toFloat(), paint)
  file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
  bitmap.recycle()
  return file
}

internal const val PHOTO_BOUNDARY: Float = 0.5f

internal fun androidPhotoOnlyComposition(effects: List<EffectSpec> = emptyList()): Composition =
  Composition(
    tracks = listOf(Track(listOf(Clip(MediaSource.Image(ImageSource.ofPath(androidPhotoFile().path), PHOTO_LENGTH))))),
    effects = effects,
  )

internal fun androidPhotoFile(): File {
  val file = File(contractContext().cacheDir, PHOTO_NAME)
  if (file.exists()) return file

  val bitmap = Bitmap.createBitmap(FIXTURE_FRAME.width, FIXTURE_FRAME.height, Bitmap.Config.ARGB_8888)
  bitmap.eraseColor(Color.rgb(PHOTO_COLOR.first, PHOTO_COLOR.second, PHOTO_COLOR.third))
  file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
  bitmap.recycle()
  return file
}

internal val PHOTO_LENGTH: Duration = 1000.milliseconds

internal const val PHOTO_FRACTION: Double = 0.4

internal val PHOTO_START: Duration = CLIP_LENGTH

internal val PHOTO_PROBE: Duration = PHOTO_START + PHOTO_LENGTH * PHOTO_FRACTION

internal val PHOTO_COLOR: Triple<Int, Int, Int> = Triple(0x11, 0xC2, 0xAA)

internal fun TestFrame.centre(): Triple<Int, Int, Int> {
  val offset = ((size.height / 2) * size.width + size.width / 2) * CHANNELS
  return Triple(
    pixels[offset].toInt() and BYTE_MASK,
    pixels[offset + 1].toInt() and BYTE_MASK,
    pixels[offset + 2].toInt() and BYTE_MASK,
  )
}

internal infix fun Triple<Int, Int, Int>.shouldBeCloseTo(expected: Triple<Int, Int, Int>) {
  val distance = abs(first - expected.first) + abs(second - expected.second) + abs(third - expected.third)
  withClue("expected a color near $expected, got $this") { (distance <= COLOR_TOLERANCE).shouldBeTrue() }
}

internal infix fun Triple<Int, Int, Int>.shouldBeNothingLike(other: Triple<Int, Int, Int>) {
  val distance = abs(first - other.first) + abs(second - other.second) + abs(third - other.third)
  withClue("expected a color well away from $other, got $this") { (distance > COLOR_SEPARATION).shouldBeTrue() }
}

private const val PHOTO_NAME = "filmstrip-player-photo.png"
private const val SPLIT_PHOTO_NAME = "filmstrip-player-split-photo.png"
private const val PNG_QUALITY = 100
private const val CHANNELS = 4
private const val BYTE_MASK = 0xFF
private const val COLOR_TOLERANCE = 24

private const val COLOR_SEPARATION = 96

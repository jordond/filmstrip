package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.avfoundation.MovingTexture
import dev.jordond.filmstrip.avfoundation.ShutterPicture
import dev.jordond.filmstrip.avfoundation.shutterPicture
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import kotlin.test.Test

class ShutterKernelHardwareTest {
  @Test
  fun `the metal luma is the average of what each cell covers`() {
    SIZES.forEach { size ->
      val shown = textureFor(size).picture(size.width, size.height)
      val reference = textureFor(size).picture(size.width, size.height, 9f, 5f)
      val grid = motionSizeOf(size)
      val drawn = shown.image().motionLumas(reference.image(), grid).shutterPicture(grid.width, grid.height)

      listOf(shown.luma(), reference.luma()).forEachIndexed { channel, wanted ->
        withClue("$size channel $channel") {
          wanted.codes.indices
            .maxOf { cell -> abs(drawn.cell(cell, channel) - wanted.codes[cell]) } shouldBeLessThan LUMA_CODES
        }
      }
    }
  }

  @Test
  fun `the metal motion is the shared motion field`() {
    SIZES.forEach { size ->
      val texture = textureFor(size)
      val cell = size.width.toFloat() / motionSizeOf(size).width
      val reference = texture.picture(size.width, size.height)
      SHIFTS.forEach { (dx, dy) ->
        assertMotion(reference, texture.picture(size.width, size.height, dx * cell, dy * cell), "$size by $dx, $dy")
      }
    }
  }

  @Test
  fun `the metal motion follows two halves moving apart`() {
    val texture = textureFor(WIDE)
    val left = texture.picture(WIDE.width, WIDE.height, dx = -16f)
    val right = texture.picture(WIDE.width, WIDE.height, dx = 16f)
    val apart =
      ShutterPicture(
        WIDE.width,
        WIDE.height,
        FloatArray(left.rgba.size) {
          if (it / ShutterPicture.CHANNELS % WIDE.width < WIDE.width / 2) left.rgba[it] else right.rgba[it]
        },
      )

    assertMotion(texture.picture(WIDE.width, WIDE.height), apart, "halves")
  }

  @Test
  fun `the metal motion stands still over noise and a flat picture and across a cut`() {
    val reference = textureFor(WIDE).picture(WIDE.width, WIDE.height)
    val noise = Random(4)
    val noisy =
      ShutterPicture(
        WIDE.width,
        WIDE.height,
        FloatArray(reference.rgba.size) { reference.rgba[it] + (noise.nextFloat() - 0.5f) / 64f },
      )
    val flat = ShutterPicture(WIDE.width, WIDE.height, FloatArray(reference.rgba.size) { 0.4f })
    val other = textureFor(WIDE, seed = 9).picture(WIDE.width, WIDE.height)

    assertMotion(reference, noisy, "noise", moves = false)
    assertMotion(flat, flat, "flat", moves = false)
    largestOf(assertMotion(reference, other, "cut", moves = false)) shouldBe 0f
  }

  @Test
  fun `the metal blur averages the taps along the motion`() {
    SIZES.forEach { size ->
      val texture = textureFor(size)
      val shown = texture.picture(size.width, size.height, dx = 21f, dy = -9f)
      val reference = texture.picture(size.width, size.height)
      val blurred = shown.blurred(shown.motionFrom(reference), SCALE)
      val drawn =
        shown
          .image()
          .blurredAlong(shown.image().motionSince(reference.image()), SCALE)
          .shutterPicture(size.width, size.height)

      withClue("$size") {
        blurred.codesFrom(shown) shouldBeGreaterThan VISIBLE_CODES
        drawn.codesFrom(blurred) shouldBeLessThan BLUR_CODES
      }
    }
  }

  @Test
  fun `a see-through picture blurs its alpha with its colour`() {
    val texture = textureFor(WIDE)
    val shown = holed(texture.picture(WIDE.width, WIDE.height, dx = 24f))
    val reference = holed(texture.picture(WIDE.width, WIDE.height))
    val blurred = shown.blurred(shown.motionFrom(reference), 1.0)
    val drawn =
      shown
        .image()
        .blurredAlong(shown.image().motionSince(reference.image()), 1.0)
        .shutterPicture(WIDE.width, WIDE.height)

    blurred.codesFrom(shown) shouldBeGreaterThan VISIBLE_CODES
    drawn.codesFrom(blurred) shouldBeLessThan BLUR_CODES
  }

  @Test
  fun `a still picture is left as it was`() {
    val picture = textureFor(WIDE).picture(WIDE.width, WIDE.height)

    picture
      .image()
      .blurredAlong(picture.image().motionSince(picture.image()), 1.0)
      .shutterPicture(WIDE.width, WIDE.height)
      .codesFrom(picture) shouldBeLessThan STILL_CODES
  }

  @Test
  fun `a device with no metal kernels is named`() {
    shutterKernelLimit().shouldBeNull()
    shutterKernelLimit(kernelsExist = false) shouldBe SHUTTER_KERNEL_LIMIT
    shutterKernelLimit(compiles = { false }) shouldBe SHUTTER_KERNEL_LIMIT
  }

  private fun assertMotion(
    reference: ShutterPicture,
    shown: ShutterPicture,
    clue: String,
    moves: Boolean = true,
  ): MotionField {
    val wanted = shown.motionFrom(reference)
    val drawn =
      shown
        .image()
        .motionSince(reference.image())
        .shutterPicture(wanted.width, wanted.height)
    withClue(clue) {
      if (moves) largestOf(wanted) shouldBeGreaterThan MOVED_CELLS
      val misses =
        wanted.x.indices
          .map { cell ->
            max(
              abs(drawn.cell(cell, 0) - wanted.x[cell]) * wanted.width,
              abs(drawn.cell(cell, 1) - wanted.y[cell]) * wanted.height,
            )
          }.sorted()
      misses[misses.size / 2] shouldBeLessThan MIDDLE_CELLS
      misses[misses.size * 95 / 100] shouldBeLessThan MOTION_CELLS
    }
    return wanted
  }

  private fun ShutterPicture.cell(
    index: Int,
    channel: Int,
  ): Float = rgba[((height - 1 - index / width) * width + index % width) * ShutterPicture.CHANNELS + channel]

  private fun largestOf(field: MotionField): Float =
    field.x.indices.maxOf { max(abs(field.x[it]) * field.width, abs(field.y[it]) * field.height) }

  private fun textureFor(
    size: Size,
    seed: Int = 1,
  ): MovingTexture = MovingTexture(size.width.toFloat() / motionSizeOf(size).width, seed)

  private fun holed(picture: ShutterPicture): ShutterPicture =
    ShutterPicture(
      picture.width,
      picture.height,
      FloatArray(picture.rgba.size) {
        val column = it / ShutterPicture.CHANNELS % picture.width
        picture.rgba[it] * if (column in picture.width / 4 until picture.width / 2) 0.25f else 1f
      },
    )

  private companion object {
    val WIDE = Size(640, 360)
    val SIZES = listOf(WIDE, Size(250, 444), Size(960, 540))
    val SHIFTS = listOf(0.6f to 0f, 3.5f to -1.2f, -11f to 6f)
    const val SCALE = 0.5
    const val MOVED_CELLS = 0.5f
    const val MIDDLE_CELLS = 0.02f
    const val MOTION_CELLS = 0.15f
    const val LUMA_CODES = 0.3f
    const val VISIBLE_CODES = 1.5
    const val BLUR_CODES = 0.1
    const val STILL_CODES = 0.1
  }
}

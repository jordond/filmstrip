package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.photoFixture
import dev.jordond.filmstrip.avfoundation.readBytes
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class CoreImageStillsTest {
  @Test
  fun `a path is opened once and handed back on every later frame`() {
    val stills = CoreImageStills()
    val path = photo()

    val first = stills.of(held(ImageSource.ofPath(path)), PHOTO, null, ColorSpace.Bt709)

    stills.of(held(ImageSource.ofPath(path)), PHOTO, null, ColorSpace.Bt709) shouldBeSameInstanceAs first
    assertNear(first.rect(), listOf(0.0, 0.0, PHOTO.width.toDouble(), PHOTO.height.toDouble()))
  }

  @Test
  fun `a file uri opens the same photo a path does`() {
    val stills = CoreImageStills()
    val uri = NSURL.fileURLWithPath(photo()).absoluteString.shouldNotBeNull()

    val image = stills.of(held(ImageSource.ofUri(uri)), PHOTO, null, ColorSpace.Bt709)

    stills.of(held(ImageSource.ofUri(uri)), PHOTO, null, ColorSpace.Bt709) shouldBeSameInstanceAs image
    assertNear(image.rect(), listOf(0.0, 0.0, PHOTO.width.toDouble(), PHOTO.height.toDouble()))
  }

  @Test
  fun `a solid opens once per grade it is drawn on`() {
    val stills = CoreImageStills()
    val solid = MediaSource.Solid(ArgbColor(0xFF336699), 1.seconds)

    val sdr = stills.of(solid, PHOTO, null, ColorSpace.Bt709)
    val pq = stills.of(solid, PHOTO, HdrTransfer.Pq, ColorSpace.Bt709)

    pq shouldNotBeSameInstanceAs sdr
    stills.of(solid, PHOTO, HdrTransfer.Hlg, ColorSpace.Bt709) shouldNotBeSameInstanceAs pq
    stills.of(solid, PHOTO, HdrTransfer.Pq, ColorSpace.Bt709) shouldBeSameInstanceAs pq
  }

  @Test
  fun `bytes are looked up by the buffer rather than by what it holds`() {
    val stills = CoreImageStills()
    val bytes = readBytes(photo())

    val source = ImageSource.ofBytes(bytes)
    val first = stills.of(held(source), PHOTO, null, ColorSpace.Bt709)

    stills.of(held(source), PHOTO, null, ColorSpace.Bt709) shouldBeSameInstanceAs first
    stills.of(held(ImageSource.ofBytes(bytes)), PHOTO, null, ColorSpace.Bt709) shouldNotBeSameInstanceAs first
    assertNear(first.rect(), listOf(0.0, 0.0, PHOTO.width.toDouble(), PHOTO.height.toDouble()))
  }

  @Test
  fun `one still under two colour spaces is two images`() {
    val stills = CoreImageStills()
    val source = held(ImageSource.ofPath(photo()))

    val bt709 = stills.of(source, PHOTO, null, ColorSpace.Bt709)

    stills.of(source, PHOTO, null, ColorSpace.Bt2020) shouldNotBeSameInstanceAs bt709
    stills.of(source, PHOTO, null, ColorSpace.Bt709) shouldBeSameInstanceAs bt709
  }

  @Test
  fun `a solid is its colour over the size it was laid at`() {
    val stills = CoreImageStills()
    val solid = MediaSource.Solid(ArgbColor(0xFF336699), 1.seconds)

    val image = stills.of(solid, PHOTO, null, ColorSpace.Bt709)

    stills.of(solid, PHOTO, null, ColorSpace.Bt709) shouldBeSameInstanceAs image
    stills.of(solid, Size(8, 8), null, ColorSpace.Bt709) shouldNotBeSameInstanceAs image
    assertNear(image.rect(), listOf(0.0, 0.0, PHOTO.width.toDouble(), PHOTO.height.toDouble()))
  }

  @Test
  fun `a missing file fails the lowering and names the path`() {
    val failure =
      assertFailsWith<AvLoweringFailure> {
        CoreImageStills().of(held(ImageSource.ofPath(MISSING)), PHOTO, null, ColorSpace.Bt709)
      }

    failure.error.message shouldContain MISSING
  }

  @Test
  fun `empty bytes fail the lowering rather than drawing nothing`() {
    val empty = held(ImageSource.ofBytes(ByteArray(0)))
    val failure = assertFailsWith<AvLoweringFailure> { CoreImageStills().of(empty, PHOTO, null, ColorSpace.Bt709) }

    failure.error.message shouldContain "bytes[0]"
  }

  @Test
  fun `bytes no decoder reads fail the lowering`() {
    val noise = held(ImageSource.ofBytes(ByteArray(64) { it.toByte() }))
    assertFailsWith<AvLoweringFailure> { CoreImageStills().of(noise, PHOTO, null, ColorSpace.Bt709) }
  }

  private fun photo(): String = photoFixture("core-image-stills", PHOTO, Triple(200, 120, 40))

  private companion object {
    val PHOTO = Size(48, 32)
    const val MISSING = "/filmstrip/does-not-exist.png"
  }
}

private fun held(image: ImageSource): MediaSource = MediaSource.Image(image, 1.seconds)

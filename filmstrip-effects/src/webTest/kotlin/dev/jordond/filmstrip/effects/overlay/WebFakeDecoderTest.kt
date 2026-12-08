package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.DeepAvifPictures
import dev.jordond.filmstrip.test.HeicEncodedPictures
import dev.jordond.filmstrip.test.HeifStills
import dev.jordond.filmstrip.test.JxlPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class WebFakeDecoderTest {
  @Test
  fun aHeicFrameLargerThanItDeclaresIsRefusedByNameBeforeAnyCopyAndClosed() =
    runTest {
      val made = ArrayList<FakeHevcDecoder>()
      withFakes(made, first = BIG, rest = BIG) {
        val message = refusedBy(oneTile())

        message.contains("declares $TILE by $TILE") shouldBe true
      }
      val frame =
        made
          .single()
          .frames
          .all()
          .single()
      frame.copies shouldBe 0
      frame.closed shouldBe 1
    }

  @Test
  fun aGridStopsDecodingAfterItsFirstRefusedTile() =
    runTest {
      val made = ArrayList<FakeHevcDecoder>()
      withFakes(made, first = BIG, rest = TILE) { refusedBy(grid()) }
      val frames = made.flatMap { it.frames.all() }

      frames.size shouldBe 4
      frames.forEach { withClue("every frame is closed") { it.closed shouldBe 1 } }
      frames.forEach { withClue("no frame is copied after the refusal") { it.copies shouldBe 0 } }
    }

  @Test
  fun aDecoderThatNeverFinishesAFrameEndsInATimeoutAndClosesIt() =
    runTest {
      val made = ArrayList<FakeHevcDecoder>()
      val patience = hevcDecodeTimeout
      hevcDecodeTimeout = 300.milliseconds
      try {
        withFakes(made, first = TILE, rest = TILE, stall = true) {
          refusedBy(oneTile()).contains("did not finish decoding") shouldBe true
        }
      } finally {
        hevcDecodeTimeout = patience
      }
      made
        .single()
        .frames
        .all()
        .forEach { it.closed shouldBe 1 }
    }

  @Test
  fun aDecoderThatTurnsDownItsSupportedConfigurationRefusesTheHeicByName() =
    runTest {
      val supported = hevcConfigSupported
      val factory = newHevcDecoder
      hevcConfigSupported = { _, _ -> true }
      newHevcDecoder = { init -> decliningHevcDecoder(init) }
      try {
        refusedBy(oneTile()) shouldBe BROWSER_HEVC_DECODER_MISSING
      } finally {
        hevcConfigSupported = supported
        newHevcDecoder = factory
      }
    }

  @Test
  fun aDeepAvifFrameLargerThanItDeclaresIsRefusedBeforeAnyCopyAndClosed() =
    runTest {
      val avif = DeepAvifPictures.OPAQUE.first()
      val made = ArrayList<FakeImageDecoder>()
      val supports = imageDecoderSupports
      val factory = newImageDecoder
      imageDecoderSupports = { true }
      newImageDecoder = { fakeImageDecoder(BIG).also { made += it } }
      try {
        val message = refusedBy(avif.bytes())

        message.contains("declares ${avif.width} by ${avif.height}") shouldBe true
      } finally {
        imageDecoderSupports = supports
        newImageDecoder = factory
      }
      val frame =
        made
          .single()
          .frames
          .all()
          .single()
      frame.copies shouldBe 0
      frame.closed shouldBe 1
    }

  @Test
  fun aJxlFrameLargerThanItDeclaresIsRefusedBeforeAnyCopyAndClosed() =
    runTest {
      val jxl = JxlPictures.RAMP_8
      val made = ArrayList<FakeImageDecoder>()
      val supports = imageDecoderSupports
      val factory = newImageDecoder
      imageDecoderSupports = { true }
      newImageDecoder = { fakeImageDecoder(BIG).also { made += it } }
      try {
        val message = refusedBy(jxl.bytes())

        message.contains("declares ${jxl.width} by ${jxl.height}") shouldBe true
      } finally {
        imageDecoderSupports = supports
        newImageDecoder = factory
      }
      val frame =
        made
          .single()
          .frames
          .all()
          .single()
      frame.copies shouldBe 0
      frame.closed shouldBe 1
    }

  private suspend fun withFakes(
    made: MutableList<FakeHevcDecoder>,
    first: Int,
    rest: Int,
    stall: Boolean = false,
    run: suspend () -> Unit,
  ) {
    val supported = hevcConfigSupported
    val factory = newHevcDecoder
    hevcConfigSupported = { _, _ -> true }
    newHevcDecoder = { init -> fakeHevcDecoder(init, first, rest, stall).also { made += it } }
    try {
      run()
    } finally {
      hevcConfigSupported = supported
      newHevcDecoder = factory
    }
  }

  private fun oneTile(): ByteArray = HeicEncodedPictures.RED.bytes()

  private fun grid(): ByteArray {
    val tiles =
      listOf(HeicEncodedPictures.RED, HeicEncodedPictures.GREEN, HeicEncodedPictures.BLUE, HeicEncodedPictures.YELLOW)
    val first = tiles.first().thumbnail()
    return HeifStills.grid(
      "heic",
      first.itemType,
      first.configuration,
      first.codestream,
      Size(TILE, TILE),
      images = tiles.map { it.thumbnail() },
    )
  }

  private suspend fun refusedBy(bytes: ByteArray): String {
    val source = ImageSource.ofBytes(bytes)
    val images = OverlayImages()
    images.preload(source)
    return images[source].shouldBeInstanceOf<OverlayDecode.Refused>().message
  }

  private companion object {
    const val TILE = 64
    const val BIG = 4096
  }
}

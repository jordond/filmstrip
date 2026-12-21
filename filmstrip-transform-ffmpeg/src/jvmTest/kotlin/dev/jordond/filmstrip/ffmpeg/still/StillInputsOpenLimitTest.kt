package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.picture.FFMPEG_ALL_INPUTS_OPEN_LIMIT
import dev.jordond.filmstrip.ffmpeg.internal.picture.allInputsOpenRefusal
import dev.jordond.filmstrip.ffmpeg.internal.picture.heldOpenSizes
import dev.jordond.filmstrip.ffmpeg.internal.picture.sizedStill
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureOrientation
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class StillInputsOpenLimitTest {
  @Test
  fun `stills holding exactly the ceiling are read and one texel past it is refused by name`() {
    val edge = 16_384
    val atTheCeiling = Size(edge, edge)
    (atTheCeiling.width.toLong() * atTheCeiling.height * TEXEL_BYTES) shouldBe PICTURE_PEAK_CEILING

    allInputsOpenRefusal(listOf(atTheCeiling)).shouldBeNull()
    val refused = allInputsOpenRefusal(listOf(atTheCeiling, Size(1, 1))).shouldNotBeNull()
    refused.shouldBeInstanceOf<FilmstripError.SourceNotExportable>().message shouldBe FFMPEG_ALL_INPUTS_OPEN_LIMIT
  }

  @Test
  fun `many stills each under the ceiling are refused once together they pass it`() {
    val each = Size(10, 10)

    allInputsOpenRefusal(List(2) { each }, ceiling = 2L * each.width * each.height * TEXEL_BYTES).shouldBeNull()
    allInputsOpenRefusal(List(3) { each }, ceiling = 2L * each.width * each.height * TEXEL_BYTES).shouldNotBeNull()
  }

  @Test
  fun `only a still read whole counts as held open, one with a fit is read at the size it is drawn`() {
    val whole = MediaSource.Image(ImageSource.ofOwnedBytes(byteArrayOf(1)), 1.seconds)
    val fitted = MediaSource.Image(ImageSource.ofOwnedBytes(byteArrayOf(2)), 1.seconds)
    val sizes = mapOf(whole to Size(40, 30), fitted to Size(4000, 3000))

    heldOpenSizes(listOf(StillAsk(whole, null), StillAsk(fitted, Size(20, 10)))) { sizes.getValue(it) } shouldBe
      listOf(Size(40, 30))
  }

  @Test
  fun `a still from bytes is written into the private bytes root and never the bare temp directory`() {
    val root = Files.createTempDirectory("filmstrip-still-root")
    val bytes = ByteArray(32) { 3 }
    val tempBefore = strayStills()
    try {
      runCatching {
        sizedStill(
          "/nonexistent/ffmpeg",
          ImageSource.ofOwnedBytes(bytes),
          PictureOrientation.Normal,
          Size(4, 4),
          BytesRoot(root.toString()),
        )
      }

      val written = root.toFile().walkTopDown().single { it.isFile }

      written.readBytes() shouldBe bytes
      PosixFilePermissions.toString(Files.getPosixFilePermissions(written.parentFile.toPath())) shouldBe "rwx------"
      strayStills() shouldBe tempBefore
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  private fun strayStills(): Set<String> =
    File(System.getProperty("java.io.tmpdir"))
      .list()
      .orEmpty()
      .filter {
        it.startsWith("filmstrip-still-") &&
          it.endsWith(".png")
      }.toSet()

  private companion object {
    const val TEXEL_BYTES = 4
  }
}

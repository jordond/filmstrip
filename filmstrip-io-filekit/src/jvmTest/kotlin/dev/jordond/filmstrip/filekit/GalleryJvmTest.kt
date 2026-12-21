package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.media.MediaOutput
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.FileKitUserDirectory
import io.github.vinceglb.filekit.userDirectory
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test

private val BYTES = byteArrayOf(1, 2, 3, 4)

class GalleryJvmTest {
  @Test
  fun `a sink lands in the videos directory`() =
    runTest {
      val written = sourceFile("mp4")

      try {
        val result = FileKit.saveVideoToGallery(MediaOutput.File(written.absolutePath), written.name)
        assertSaved(result, FileKitUserDirectory.Videos, written.name)
      } finally {
        written.delete()
      }
    }

  @Test
  fun `a sink lands in the pictures directory`() =
    runTest {
      val written = sourceFile("png")

      try {
        val result = FileKit.saveImageToGallery(MediaOutput.File(written.absolutePath), written.name)
        assertSaved(result, FileKitUserDirectory.Pictures, written.name)
      } finally {
        written.delete()
      }
    }

  @Test
  fun `no filename keeps the written file's own name`() =
    runTest {
      val written = sourceFile("mp4")

      try {
        val result = FileKit.saveVideoToGallery(MediaOutput.File(written.absolutePath))
        assertSaved(result, FileKitUserDirectory.Videos, written.name)
      } finally {
        written.delete()
      }
    }

  @Test
  fun `a browser output fails the save rather than throwing`() =
    runTest {
      val video = FileKit.saveVideoToGallery(MediaOutput.Download("clip.mp4"))
      val image = FileKit.saveImageToGallery(MediaOutput.ObjectUrl("blob:clip"))

      video.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>().message shouldBe BROWSER_OUTPUT
      image.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>().message shouldBe BROWSER_OUTPUT
    }

  @Test
  fun `a uri that is not a local file fails the save rather than throwing`() =
    runTest {
      val uri = "content://media/external/video/media/42"
      val result = FileKit.saveVideoToGallery(MediaOutput.Uri(uri))

      result.exceptionOrNull().shouldBeInstanceOf<IllegalArgumentException>().message shouldBe
        "$uri is not a local file: URL."
    }

  private fun sourceFile(extension: String): File =
    File.createTempFile("filmstrip-gallery-", ".$extension").apply { writeBytes(BYTES) }

  private fun assertSaved(
    result: Result<Unit>,
    directory: FileKitUserDirectory,
    name: String,
  ) {
    val saved = FileKit.userDirectory(directory).file.resolve(name)

    try {
      result.exceptionOrNull() shouldBe null
      saved.readBytes().toList() shouldBe BYTES.toList()
    } finally {
      saved.delete()
    }
  }
}

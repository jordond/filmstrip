package dev.jordond.filmstrip.filekit

import android.net.Uri
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.github.vinceglb.filekit.AndroidFile
import io.github.vinceglb.filekit.PlatformFile
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.test.Test

class PlatformFilesAndroidTest {
  private val file = File("/data/local/tmp/filmstrip/clip.mp4")
  private val contentUri = Uri.parse(CONTENT)

  @Test
  fun fileWrapperReadsAsPathSource() {
    val picked = PlatformFile(AndroidFile.FileWrapper(file))

    picked.toMediaSource() shouldBe MediaSource.Path(file.absolutePath)
    picked.toImageSource() shouldBe ImageSource.Path(file.absolutePath)
    picked.toMediaSink() shouldBe MediaSink.Path(file.absolutePath)
  }

  @Test
  fun uriWrapperReadsAsUriSource() {
    val picked = PlatformFile(AndroidFile.UriWrapper(contentUri))

    picked.toMediaSource() shouldBe MediaSource.Uri(CONTENT)
    picked.toImageSource() shouldBe ImageSource.Uri(CONTENT)
    picked.toMediaSink() shouldBe MediaSink.Uri(CONTENT)
  }

  @Test
  fun pathSinkComesBackAsAFile() {
    val wrapper =
      MediaOutput
        .File(file.path)
        .toPlatformFileOrNull()
        .shouldNotBeNull()
        .androidFile
        .shouldBeInstanceOf<AndroidFile.FileWrapper>()

    wrapper.file.path shouldBe file.path
  }

  @Test
  fun contentUriSinkComesBackAsAUri() {
    val wrapper =
      MediaOutput
        .Uri(CONTENT)
        .toPlatformFileOrNull()
        .shouldNotBeNull()
        .androidFile
        .shouldBeInstanceOf<AndroidFile.UriWrapper>()

    wrapper.uri shouldBe contentUri
  }

  @Test
  fun browserOutputHasNoFile() {
    MediaOutput.Download("clip.mp4").toPlatformFileOrNull() shouldBe null
  }

  private companion object {
    const val CONTENT = "content://media/external/video/media/42"
  }
}

package dev.jordond.filmstrip.filekit.compose

import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.compose.PickerResultLauncher
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class LaunchersJvmTest {
  @Test
  fun `there is no share sheet on the desktop`() =
    runTest {
      var launcher: ShareLauncher? = null
      val runtime = ComposeRuntime(this)

      try {
        runtime.setContent { launcher = rememberShareLauncher() }

        launcher shouldBe null
      } finally {
        runtime.dispose()
      }
    }

  @Test
  fun `a share of an output that names no file launches nothing and says so`() {
    val shared = mutableListOf<PlatformFile>()
    val launcher = ShareLauncher { shared += it }

    launcher.launch(MediaOutput.Download("clip.mp4")) shouldBe false
    launcher.launch(MediaOutput.ObjectUrl("blob:clip")) shouldBe false
    launcher.launch(MediaOutput.Uri("content://media/external/video/media/42")) shouldBe false
    shared shouldBe emptyList()

    launcher.launch(MediaOutput.File("/tmp/clip.mp4")) shouldBe true
    shared.single().file.path shouldBe "/tmp/clip.mp4"
  }

  @Test
  fun `a media picker composes`() =
    runTest {
      var launcher: PickerResultLauncher? = null
      val runtime = ComposeRuntime(this)

      try {
        runtime.setContent { launcher = rememberMediaPickerLauncher { } }

        (launcher != null) shouldBe true
      } finally {
        runtime.dispose()
      }
    }

  @Test
  fun `an image picker composes`() =
    runTest {
      var launcher: PickerResultLauncher? = null
      val runtime = ComposeRuntime(this)

      try {
        runtime.setContent { launcher = rememberImagePickerLauncher { } }

        (launcher != null) shouldBe true
      } finally {
        runtime.dispose()
      }
    }

  @Test
  fun `an export saver composes`() =
    runTest {
      var launcher: ExportSaverLauncher? = null
      var reported: MediaSink? = null
      val runtime = ComposeRuntime(this)

      try {
        runtime.setContent { launcher = rememberExportSaverLauncher { sink -> reported = sink } }

        (launcher != null) shouldBe true
        reported shouldBe null
      } finally {
        runtime.dispose()
      }
    }
}

package dev.jordond.filmstrip.filekit.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.filekit.toPlatformFile
import dev.jordond.filmstrip.media.MediaOutput
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitDialogException
import io.github.vinceglb.filekit.dialogs.compose.ShareResultLauncher
import io.github.vinceglb.filekit.dialogs.compose.rememberShareFileLauncher

/**
 * Shares whatever an export wrote, on the arm it reported, for a caller already holding FileKit's launcher.
 *
 * @throws IllegalStateException on a [MediaOutput.ObjectUrl] or [MediaOutput.Download], which only a browser
 *   reports.
 * @throws IllegalArgumentException on a [MediaOutput.Uri] this platform cannot parse.
 */
public fun ShareResultLauncher.launch(output: MediaOutput): Unit = launch(output.toPlatformFile())

@Composable
public actual fun rememberShareLauncher(onError: (FileKitDialogException) -> Unit): ShareLauncher? {
  val launcher = rememberShareFileLauncher(onError = onError)

  return remember(launcher) {
    @OptIn(FilmstripImplementation::class)
    object : ShareLauncher {
      override fun launch(file: PlatformFile) = launcher.launch(file)

      override fun launch(output: MediaOutput) = launcher.launch(output)
    }
  }
}

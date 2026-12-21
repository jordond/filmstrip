package dev.jordond.filmstrip.filekit.compose

import androidx.compose.runtime.Composable
import dev.jordond.filmstrip.media.MediaOutput
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitDialogException

/**
 * Hands a file to the platform's share sheet.
 *
 * Takes the output an export reported, so a content uri destination reaches the sheet as the uri it is. Built by
 * [rememberShareLauncher].
 */
public class ShareLauncher internal constructor(
  private val share: (PlatformFile) -> Unit,
) {
  /**
   * Shares a file that is already resolved, such as one a picker or a saver handed back.
   *
   * @param file The file to share.
   */
  public fun launch(file: PlatformFile) {
    share(file)
  }

  /**
   * Shares whatever an export wrote, on the arm it reported.
   *
   * Nothing is shared for a [MediaOutput.ObjectUrl] or a [MediaOutput.Download], which only a browser reports, or for
   * a [MediaOutput.Uri] this platform cannot parse.
   *
   * @param output Where the export wrote.
   * @return Whether the share sheet was launched, false when [output] names no file on this platform.
   */
  public fun launch(output: MediaOutput): Boolean {
    val file = output.sharedFile() ?: return false
    share(file)
    return true
  }
}

/**
 * Remembers the share sheet for this platform.
 *
 * Null on every target FileKit has no share sheet for, which is the JVM and the browser. That is a limit of FileKit,
 * so a caller hides its share control there rather than showing one that cannot do anything.
 *
 * @param onError Called when a share that started cannot finish.
 */
@Composable
public expect fun rememberShareLauncher(onError: (FileKitDialogException) -> Unit = {}): ShareLauncher?

internal expect fun MediaOutput.sharedFile(): PlatformFile?

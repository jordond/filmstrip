package dev.jordond.filmstrip.filekit.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.vinceglb.filekit.dialogs.FileKitDialogException
import io.github.vinceglb.filekit.dialogs.compose.rememberShareFileLauncher

@Composable
public actual fun rememberShareLauncher(onError: (FileKitDialogException) -> Unit): ShareLauncher? {
  val launcher = rememberShareFileLauncher(onError = onError)

  return remember(launcher) { ShareLauncher(launcher::launch) }
}

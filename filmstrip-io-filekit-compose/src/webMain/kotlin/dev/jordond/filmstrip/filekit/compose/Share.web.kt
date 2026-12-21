package dev.jordond.filmstrip.filekit.compose

import androidx.compose.runtime.Composable
import dev.jordond.filmstrip.media.MediaOutput
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitDialogException

@Composable
public actual fun rememberShareLauncher(onError: (FileKitDialogException) -> Unit): ShareLauncher? = null

internal actual fun MediaOutput.sharedFile(): PlatformFile? = null

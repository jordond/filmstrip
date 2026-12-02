package dev.jordond.filmstrip.compose

import androidx.compose.ui.graphics.ImageBitmap
import dev.jordond.filmstrip.player.ReadbackFrame

internal expect fun ReadbackFrame.toImageBitmap(): ImageBitmap?

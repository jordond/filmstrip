package dev.jordond.filmstrip.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.jordond.filmstrip.media.PlatformImage

public actual fun PlatformImage.toImageBitmap(): ImageBitmap? = asBitmap()?.asImageBitmap()

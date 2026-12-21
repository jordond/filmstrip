package dev.jordond.filmstrip.compose.overlay

import androidx.compose.ui.graphics.ImageBitmap

internal expect fun ImageBitmap.encodePng(): ByteArray

package dev.jordond.filmstrip.compose

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.frameAt
import dev.jordond.filmstrip.player.readbackPositions
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun ReadbackSurface(
  player: VideoPlayer,
  modifier: Modifier,
  contentScale: ContentScale,
  alignment: Alignment,
) {
  val info by player.previewInfo.collectAsState()
  var frame by remember(player) { mutableStateOf<ImageBitmap?>(null) }

  LaunchedEffect(player) {
    player.readbackPositions(FRAME_TICK).collectLatest { position ->
      val next = player.frameAt(position)
      frame?.closeSkiaBacking()
      frame = next
    }
  }

  DisposableEffect(player) {
    onDispose { frame?.closeSkiaBacking() }
  }

  Canvas(modifier) {
    drawPreview(frame, info.outputSize, contentScale, alignment)
  }
}

private fun ImageBitmap.closeSkiaBacking() {
  asSkiaBitmap().close()
}

private suspend fun VideoPlayer.frameAt(position: Duration): ImageBitmap? =
  when (val result = readback.frameAt(position)) {
    is ReadbackResult.Success -> result.frame.toImageBitmap()
    is ReadbackResult.Failure -> null
  }

private fun DrawScope.drawPreview(
  frame: ImageBitmap?,
  outputSize: Size,
  contentScale: ContentScale,
  alignment: Alignment,
) {
  if (frame == null || outputSize.width <= 0 || outputSize.height <= 0) return

  val destination = videoContentRect(outputSize, size, contentScale, alignment, layoutDirection)
  clipRect {
    drawImage(
      image = frame,
      dstOffset = IntOffset(destination.left.roundToInt(), destination.top.roundToInt()),
      dstSize = IntSize(destination.width.roundToInt(), destination.height.roundToInt()),
    )
  }
}

private val FRAME_TICK = 33.milliseconds

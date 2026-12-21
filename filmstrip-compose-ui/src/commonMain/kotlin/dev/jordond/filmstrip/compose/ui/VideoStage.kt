package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.compose.VideoSurface
import dev.jordond.filmstrip.compose.VideoSurfaceState
import dev.jordond.filmstrip.compose.VideoSurfaceType
import dev.jordond.filmstrip.compose.overlay.BakeHost
import dev.jordond.filmstrip.compose.overlay.ComposedOverlayState
import dev.jordond.filmstrip.compose.overlay.rememberComposedOverlayState
import dev.jordond.filmstrip.compose.rememberVideoSurfaceState
import dev.jordond.filmstrip.compose.videoContentRect
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.VideoPlayer
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as ComposeSize

/**
 * A box the shape of the composition's output frame, holding the video and whatever is drawn over it.
 *
 * The stage takes the largest rectangle of that shape which fits the space it is given, so give it space to fit into
 * rather than a size to fill: a `Modifier.padding` inside a centred box leaves it room, while a `Modifier.fillMaxSize`
 * pins both axes and leaves it nothing to letterbox with.
 *
 * A live [player] reports the frame it is showing rather than the one it was last asked for, and that wins over
 * [outputAspect], so the stage and the picture in it change shape on the same frame instead of the stage moving a swap
 * ahead of the video. [outputAspect] carries the shape until a player has one, and on its own where there is no player
 * at all.
 *
 * The stage draws a `ComposedOverlay` in its content at [player]'s playhead, hidden outside the element's window and
 * at its animation's frame inside it. The player is only listened to while an element has a window or an animation,
 * and the playhead redraws those elements without recomposing them. With no player, or before it has a duration,
 * every element is drawn still.
 *
 * A null [player] is the whole signal for the [fallback] slot. A host whose preview stopped passes null and draws its
 * own stand-in at the same letterboxed size rather than passing a player it does not want rendered.
 *
 * ```
 * val composition = remember(source) { compositionOf { clip(source) } }
 * val player = rememberVideoPlayer(filmstrip, composition)
 * var previewing by remember { mutableStateOf(true) }
 * var rect by remember(source) { mutableStateOf(NormalizedRect.Full) }
 *
 * Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
 *   VideoStage(
 *     player = player.takeIf { previewing },
 *     outputAspect = info?.video?.displaySize?.aspect ?: 0f,
 *     modifier = Modifier.padding(16.dp),
 *     fallback = { EditSchematic(edit, Modifier.fillMaxSize()) },
 *   ) {
 *     CropBox(rect = rect, onRectChange = { rect = it })
 *   }
 * }
 * ```
 *
 * @param player The player to render, or null to draw [fallback] instead.
 * @param outputAspect Width over height of the frame the composition outputs, which the stage uses until [player]
 * presents one of its own. Anything at or below zero leaves the stage filling whatever space it was given, the way
 * `Modifier.videoAspect` stays inert until an output size arrives.
 * @param modifier Modifier for the stage, applied outside the shape it lays itself out to, so a border or a clip
 * follows the letterboxed frame rather than the surrounding space.
 * @param contentScale How the video fills the stage.
 * @param alignment Where the video sits in the stage when it does not fill it exactly.
 * @param surface The holder the presented size is read from. A host that already keeps one over [player] passes it,
 * so the stage and the host read the same size.
 * @param surfaceType The kind of view the video is drawn into, which only Android reads.
 * @param overlays The state that records the composed overlay elements in [content] and bakes them for an export.
 * Pass one a view model owns to export from there. A state draws on one stage at a time.
 * @param fallback Drawn at the stage's size when [player] is null.
 * @param content Drawn over the video or the fallback, for overlays that address the frame.
 */
@OptIn(InternalFilmstripApi::class)
@Composable
public fun VideoStage(
  player: VideoPlayer?,
  outputAspect: Float,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Fit,
  alignment: Alignment = Alignment.Center,
  surface: VideoSurfaceState = rememberVideoSurfaceState(player),
  surfaceType: VideoSurfaceType = VideoSurfaceType.Default,
  overlays: ComposedOverlayState = rememberComposedOverlayState(),
  fallback: @Composable BoxScope.() -> Unit = { },
  content: @Composable VideoStageScope.() -> Unit = { },
) {
  val presented = surface.outputSize
  val aspect = if (presented.aspect > 0f) presented.aspect else outputAspect
  val shaped =
    if (aspect > 0f) modifier.aspectRatio(aspect.coerceIn(VideoStageDefaults.AspectRange)) else modifier

  BoxWithConstraints(shaped, contentAlignment = Alignment.Center) {
    val available = with(LocalDensity.current) { ComposeSize(maxWidth.toPx(), maxHeight.toPx()) }
    val layoutDirection = LocalLayoutDirection.current
    val source = if (presented.aspect > 0f) presented else sizeOfAspect(aspect, available)
    val frame =
      remember(source, available, contentScale, alignment, layoutDirection) {
        CropFrame(videoContentRect(source, available, contentScale, alignment, layoutDirection))
      }

    if (player == null) {
      fallback()
    } else {
      VideoSurface(player, Modifier.fillMaxSize(), contentScale, alignment, surfaceType)
    }

    val boxScope = this
    overlays.BakeHost()
    val scope = remember(boxScope, frame, aspect, overlays) { VideoStageContent(boxScope, frame, aspect, overlays) }
    val clock = remember { StageClock() }
    StageClockFeed(player, clock)
    CompositionLocalProvider(
      LocalStagePointer provides remember { StagePointer() },
      LocalStageClock provides clock,
    ) { scope.content() }
  }
}

private fun sizeOfAspect(
  aspect: Float,
  available: ComposeSize,
): Size {
  if (aspect <= 0f || available.width <= 0f || available.height <= 0f) return Size(0, 0)
  val width = min(available.width, available.height * aspect)
  return Size(width.roundToInt().coerceAtLeast(1), (width / aspect).roundToInt().coerceAtLeast(1))
}

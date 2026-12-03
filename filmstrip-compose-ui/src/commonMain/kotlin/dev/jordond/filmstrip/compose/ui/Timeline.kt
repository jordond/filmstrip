package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import dev.jordond.filmstrip.compose.FilmstripFramesDefaults
import dev.jordond.filmstrip.compose.PlayheadState
import dev.jordond.filmstrip.compose.ScrubState
import dev.jordond.filmstrip.compose.rememberFilmstripFrames
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.still.FrameRenderer
import kotlin.time.Duration

/**
 * A ruler, a scrolling strip and a playhead, assembled over a hoisted [TimelineState].
 *
 * The ruler carries the scrub gesture and the strip scrolls under a finger, which keeps the two apart: a drag on the
 * ruler moves the playhead, a drag on the strip moves the view. The strip follows the playhead during playback and
 * stops as soon as the user scrolls it. A pinch or a modified scroll wheel over the strip steps [state]'s zoom.
 *
 * One track is drawn. A composition with several renders as the timeline they lay out on, with no clip edges marked.
 *
 * Nothing here needs a player. [position] is read from whatever clock the host runs, so a preview it draws itself keeps
 * a timeline as honest as a `VideoPlayer` does, and a timeline with no [scrub] is simply one a drag on the ruler does
 * not seek.
 *
 * [ruler] and [overlay] are slots drawn with the timeline's [TimelineScope], so the scoped [TimelineRuler],
 * [TimelinePlayhead] and [TimelineTrim] line up with the strip without being told the scale or the scroll. Whatever
 * [ruler] draws carries the scrub gesture, and an empty [ruler] takes no height. Keyboard control does not go through
 * here, since [timelineKeys] needs focus and a component that took it on composition would be stealing it from
 * whatever the host had focused before. A host that wants the keys applies it itself, to the timeline's [modifier] or
 * an element it places in [overlay].
 *
 * Assemble the parts directly for anything this does not lay out the way it is wanted. Nothing here is doing work the
 * public pieces cannot.
 *
 * ```
 * var trimRange by remember(source) { mutableStateOf(TimeRange.from(Duration.ZERO)) }
 * val composition = remember(source) { compositionOf { clip(source) } }
 * val player = rememberVideoPlayer(filmstrip, composition)
 * val playerState by player.state.collectAsState()
 * val playhead = rememberPlayheadState(player)
 * val position = playhead.positionProvider()
 * val timeline = rememberTimelineState(playhead.duration ?: Duration.ZERO)
 *
 * Column {
 *   VideoSurface(player, Modifier.weight(1f))
 *
 *   Timeline(
 *     renderer = filmstrip,
 *     composition = composition,
 *     state = timeline,
 *     position = position,
 *     isPlaying = playerState.isPlaying,
 *     scrub = rememberScrubState(player),
 *     overlay = {
 *       // Confines playback to the window while the tiles keep covering the whole source, so a
 *       // drag does not rebuild the composition the player is running.
 *       TimelineTrim(trimRange, onRangeChange = { trimRange = it; player.setPlaybackRange(it) })
 *       TimelinePlayhead(position)
 *     },
 *   )
 * }
 *
 * // Where the trim finally reaches the edit, on the way to the encoder.
 * compositionOf { clip(source) { trim(trimRange) } }
 * ```
 *
 * @param renderer What renders the tiles, usually the `Filmstrip` itself.
 * @param composition The edit to draw.
 * @param state Where the timeline sits, from [rememberTimelineState]. Its duration is how much source time the strip
 * spans.
 * @param position Where the playhead sits, from [PlayheadState.positionProvider] or from whatever clock the host drives
 * its own transport with.
 * @param isPlaying Whether the player is advancing, from `PlayerState.isPlaying` .
 * @param modifier Modifier for the timeline.
 * @param scrub The protocol the ruler's gestures drive, or null for a timeline a drag on the ruler does not seek.
 * @param colors What the timeline paints with.
 * @param stripHeight How tall the strip of tiles is drawn.
 * @param maxBytes How many bytes of decoded frames the strip holds.
 * @param overscan How many tiles either side of the visible ones are kept ready.
 * @param sourceOffset Where the player's zero sits on the timeline's clock, so
 * `timelineTime == playerTime + sourceOffset()` . The default suits a player that runs over the whole composition the
 * strip draws.
 * @param exportSpec The export the strip stands in for, which renders its tiles at the HDR grade that export resolves
 * to.
 * @param followPlayhead Whether the strip scrolls itself to keep the playhead on screen during playback.
 * @param userZoomEnabled Whether a pinch or a modified scroll wheel over the strip steps the zoom.
 * @param placeholder What fills a tile whose frame has not arrived.
 * @param ruler Drawn above the strip, in the box that carries the scrub gesture.
 * @param overlay Drawn over the tiles, for the playhead, a trim window and chrome that reads the timeline's own state.
 */
@Composable
public fun Timeline(
  renderer: FrameRenderer,
  composition: Composition,
  state: TimelineState,
  position: () -> Duration,
  isPlaying: Boolean,
  modifier: Modifier = Modifier,
  scrub: ScrubState? = null,
  colors: TimelineColors = TimelineDefaults.colors(),
  stripHeight: Dp = TimelineDefaults.StripHeight,
  maxBytes: Long = FilmstripFramesDefaults.MaxBytes,
  overscan: Int = FilmstripFramesDefaults.Overscan,
  sourceOffset: () -> Duration = { Duration.ZERO },
  exportSpec: ExportSpec = ExportSpec(),
  followPlayhead: Boolean = true,
  userZoomEnabled: Boolean = true,
  placeholder: @Composable (index: Int) -> Unit = { },
  ruler: @Composable TimelineScope.() -> Unit = { TimelineRuler() },
  overlay: @Composable TimelineScope.() -> Unit = { TimelinePlayhead(position) },
) {
  BoxWithConstraints(modifier.fillMaxWidth()) {
    val density = LocalDensity.current
    if (constraints.hasBoundedWidth) state.measured(constraints.maxWidth)
    val heightPx = with(density) { stripHeight.roundToPx() }
    val scale = state.scale
    val grid = state.grid
    val listState = state.listState
    val scrollPx = state::scrollPx

    val frames =
      rememberFilmstripFrames(
        renderer = renderer,
        composition = composition,
        positions = grid.positions,
        heightPx = heightPx,
        maxBytes = maxBytes,
        overscan = overscan,
        exportSpec = exportSpec,
      )

    val follow =
      rememberPlayheadFollow(
        position = position,
        grid = grid,
        state = listState,
        isPlaying = isPlaying,
        enabled = followPlayhead,
        sourceOffset = sourceOffset,
      )

    Column(Modifier.fillMaxWidth()) {
      Box(
        Modifier
          .fillMaxWidth()
          .then(if (scrub == null) Modifier else Modifier.scrubTimeline(scrub, scale, scrollPx, sourceOffset)),
      ) {
        val rulerScope = this
        remember(rulerScope, state, follow, colors, sourceOffset) {
          TimelineOverlay(rulerScope, state, follow, colors, sourceOffset)
        }.ruler()
      }

      Box(
        Modifier
          .fillMaxWidth()
          .height(stripHeight)
          .zoomTimeline(state, enabled = userZoomEnabled)
          .wheelZoomTimeline(state, enabled = userZoomEnabled),
      ) {
        TimelineStrip(
          frames = frames,
          grid = grid,
          state = listState,
          tileHeight = stripHeight,
          colors = colors,
          placeholder = placeholder,
        )

        val stripScope = this
        remember(stripScope, state, follow, colors, sourceOffset) {
          TimelineOverlay(stripScope, state, follow, colors, sourceOffset)
        }.overlay()
      }
    }
  }
}

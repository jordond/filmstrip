package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import kotlin.jvm.JvmInline
import kotlin.time.Duration

@JvmInline
public value class TrackId(
  public val value: Int,
)

public enum class TrackKind {
  AudioBed,

  VideoLayer,
}

public class LayerPreset(
  public val name: String,
  public val rect: NormalizedRect,
)

@Stable
public class TrackEdit internal constructor(
  public val id: TrackId,
  public val label: String,
  public val kind: TrackKind,
) {
  private val items: SnapshotStateList<ClipEdit> = mutableStateListOf()

  val clips: List<ClipEdit>
    get() = items

  var startSeconds: Float by mutableStateOf(0f)
  var looping: Boolean by mutableStateOf(false)
  var fadeInSeconds: Float by mutableStateOf(0f)
  var fadeOutSeconds: Float by mutableStateOf(0f)
  var gain: Float by mutableStateOf(1f)
  var rectX: Float by mutableStateOf(DEFAULT_LAYER_RECT.left)
  var rectY: Float by mutableStateOf(DEFAULT_LAYER_RECT.top)
  var rectWidth: Float by mutableStateOf(DEFAULT_LAYER_RECT.width)
  var rectHeight: Float by mutableStateOf(DEFAULT_LAYER_RECT.height)
  var opacity: Float by mutableStateOf(1f)

  val rect: NormalizedRect
    get() = NormalizedRect(rectX, rectY, (rectX + rectWidth).coerceAtMost(1f), (rectY + rectHeight).coerceAtMost(1f))

  val placement: LayerPlacement?
    get() = if (kind == TrackKind.VideoLayer) LayerPlacement(rect, opacity) else null

  val playable: List<ClipEdit>
    get() = items.filter { it.failure == null }

  val level: AudioLevel
    get() = if (gain == 1f) AudioLevel.Inherit else AudioLevel.Volume(gain)

  fun transitionRoom(id: ClipId): Duration = transitionRoomOf(playable, id)

  fun transitionOutRoom(id: ClipId): Duration = transitionOutRoomOf(playable, id)

  internal fun add(clip: ClipEdit) {
    items += clip
  }

  fun place(rect: NormalizedRect) {
    rectX = rect.left
    rectY = rect.top
    rectWidth = rect.width
    rectHeight = rect.height
  }

  fun track(open: Boolean = true): Track? {
    val playing = playable
    if (playing.isEmpty()) return null
    val layer = placement
    return trackOf(if (layer == null) TrackContent.Audio else TrackContent.AudioAndVideo) {
      layer?.let { placement(it) }
      playing.forEach { clip(it.clip(open = open).withEdgesOf(it, last = it === playing.last())) }
      start(startSeconds.asSeconds())
      looping(looping)
      fadeIn(fadeInSeconds.asSeconds())
      fadeOut(fadeOutSeconds.asSeconds())
      audio(level)
    }
  }

  fun reset() {
    startSeconds = 0f
    looping = false
    fadeInSeconds = 0f
    fadeOutSeconds = 0f
    gain = 1f
    place(DEFAULT_LAYER_RECT)
    opacity = 1f
    items.forEach { it.reset() }
  }
}

private const val PIP_SHARE = 1f / 3f
private const val PIP_MARGIN = 0.04f
private const val PIP_FAR = 1f - PIP_MARGIN - PIP_SHARE

private fun pip(
  left: Float,
  top: Float,
): NormalizedRect = NormalizedRect(left, top, left + PIP_SHARE, top + PIP_SHARE)

public val DEFAULT_LAYER_RECT: NormalizedRect = pip(PIP_FAR, PIP_MARGIN)

public val layerPresets: List<LayerPreset> =
  listOf(
    LayerPreset("Full frame", NormalizedRect(0f, 0f, 1f, 1f)),
    LayerPreset("Top left", pip(PIP_MARGIN, PIP_MARGIN)),
    LayerPreset("Top right", DEFAULT_LAYER_RECT),
    LayerPreset("Bottom left", pip(PIP_MARGIN, PIP_FAR)),
    LayerPreset("Bottom right", pip(PIP_FAR, PIP_FAR)),
    LayerPreset("Left half", NormalizedRect(0f, 0f, 0.5f, 1f)),
    LayerPreset("Right half", NormalizedRect(0.5f, 0f, 1f, 1f)),
  )

internal fun Sequence.everyClip(): List<ClipEdit> = clips + tracks.flatMap { it.clips }

internal val Sequence.clipsDuration: Duration
  get() =
    Track(playable.map { built(it, open = false) })
      .clipSpans
      ?.lastOrNull()
      ?.endExclusive
      ?: Duration.ZERO

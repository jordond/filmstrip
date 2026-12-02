@file:OptIn(ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackBuilder
import dev.jordond.filmstrip.edit.TrackContent
import kotlin.jvm.JvmInline
import kotlin.time.Duration

@JvmInline
public value class TrackId(
  public val value: Int,
)

@Stable
public class TrackEdit internal constructor(
  public val id: TrackId,
  public val label: String,
) {
  private val items: SnapshotStateList<ClipEdit> = mutableStateListOf()

  val clips: List<ClipEdit>
    get() = items

  var startSeconds: Float by mutableStateOf(0f)
  var looping: Boolean by mutableStateOf(false)
  var fadeInSeconds: Float by mutableStateOf(0f)
  var fadeOutSeconds: Float by mutableStateOf(0f)
  var gain: Float by mutableStateOf(1f)

  val playable: List<ClipEdit>
    get() = items.filter { it.failure == null }

  val level: AudioLevel
    get() = if (gain == 1f) AudioLevel.Inherit else AudioLevel.Volume(gain)

  internal fun add(clip: ClipEdit) {
    items += clip
  }

  fun track(open: Boolean = true): Track? {
    val playing = playable
    if (playing.isEmpty()) return null
    return TrackBuilder(TrackContent.Audio)
      .apply {
        playing.forEach { addClip(it.clip(open = open)) }
        startAt(startSeconds.asSeconds())
        looping(looping)
        fadeIn(fadeInSeconds.asSeconds())
        fadeOut(fadeOutSeconds.asSeconds())
        audio(level)
      }.build()
  }

  fun reset() {
    startSeconds = 0f
    looping = false
    fadeInSeconds = 0f
    fadeOutSeconds = 0f
    gain = 1f
    items.forEach { it.reset() }
  }
}

internal fun Sequence.everyClip(): List<ClipEdit> = clips + tracks.flatMap { it.clips }

internal val Sequence.clipsDuration: Duration
  get() = clips.fold(Duration.ZERO) { total, clip -> total + (clip.duration ?: Duration.ZERO) }

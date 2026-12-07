@file:OptIn(ExperimentalFilmstripApi::class, InternalFilmstripApi::class)

package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipBuilder
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.effectsOf
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.effect.canonicalOrder
import dev.jordond.filmstrip.effects.geometry.kenBurns
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.motion.Easing
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

@JvmInline
public value class ClipId(
  public val value: Int,
)

public sealed interface ClipContent {
  public class Video(
    public val source: MediaSource,
  ) : ClipContent

  public class Image(
    public val image: ImageSource,
  ) : ClipContent

  public data object Solid : ClipContent
}

@Stable
public class ClipEdit internal constructor(
  public val id: ClipId,
  public val content: ClipContent,
  public val label: String,
  public val preset: SamplePreset? = null,
) {
  var probing: Boolean by mutableStateOf(false)
    internal set
  var probe: ProbeResult? by mutableStateOf(null)
    private set

  var trimEnabled: Boolean by mutableStateOf(false)
  var trimStartSeconds: Float by mutableStateOf(0f)
  var trimEndSeconds: Float by mutableStateOf(0f)
  var snapWithinSeconds: Float by mutableStateOf(0f)
  var speed: Double by mutableStateOf(1.0)
  var easeToSlow: Boolean by mutableStateOf(false)
  var fadeInSeconds: Float by mutableStateOf(0f)
  var fadeOutSeconds: Float by mutableStateOf(0f)
  var transition: Transition? by mutableStateOf(null)
  var transitionOut: Transition? by mutableStateOf(null)
  var audio: AudioLevel by mutableStateOf(AudioLevel.Inherit)
  var audioTrack: AudioTrackId? by mutableStateOf(null)
  var holdSeconds: Float by mutableStateOf(DEFAULT_HOLD_SECONDS)
  var color: ArgbColor by mutableStateOf(EditState.BLACK)
  var panEnabled: Boolean by mutableStateOf(false)
  var panFrom: NormalizedRect by mutableStateOf(NormalizedRect.Full)
  var panTo: NormalizedRect by mutableStateOf(DEFAULT_PAN_TO)
  var panEasing: Easing by mutableStateOf(Easing.EaseInOut)

  val grade: GradeState = GradeState()

  val transform: TransformState = TransformState()

  val info: MediaInfo?
    get() = (probe as? ProbeResult.Success)?.info

  val sourceDuration: Duration?
    get() = info?.duration

  val failure: String?
    get() = (probe as? ProbeResult.Failure)?.error?.message

  val duration: Duration?
    get() = if (failure != null) Duration.ZERO else clip(open = false).duration

  val touched: Boolean
    get() =
      trimEnabled || snapWithinSeconds != 0f || speed != 1.0 || easeToSlow || fadeInSeconds != 0f ||
        fadeOutSeconds != 0f || transition != null || transitionOut != null ||
        audio != AudioLevel.Inherit || audioTrack != null || holdSeconds != DEFAULT_HOLD_SECONDS ||
        color != EditState.BLACK || panEnabled || grade.graded || transform.touched

  val pans: Boolean
    get() = panEnabled && content != ClipContent.Solid

  internal fun probed(result: ProbeResult) {
    probe = result
    trimEndSeconds = wholeSeconds()
  }

  fun trimRange(): TimeRange? {
    val whole = sourceDuration
    if (!trimEnabled || whole == null) return null
    val start = trimStartSeconds.asSeconds().coerceIn(Duration.ZERO, whole)
    val end = trimEndSeconds.asSeconds().coerceIn(start, whole)
    return if (end > start) TimeRange(start, end) else null
  }

  fun trimOffset(): Duration = if (trimEnabled) trimStartSeconds.asSeconds() else Duration.ZERO

  internal fun runOffsetOf(sourceTime: Duration): Duration {
    val run = duration ?: return Duration.ZERO
    if (ramp() == null) return ((sourceTime - keptStart()) / pace()).coerceIn(Duration.ZERO, run)
    val kept = keptRange() ?: return Duration.ZERO
    val to = sourceTime.coerceIn(kept.start, checkNotNull(kept.endExclusive))
    if (to == kept.start) return Duration.ZERO
    return checkNotNull(clip(open = false).withTrim(TimeRange(kept.start, to)).duration).coerceAtMost(run)
  }

  internal fun sourceTimeAt(offset: Duration): Duration {
    val run = duration ?: return keptStart()
    val at = offset.coerceIn(Duration.ZERO, run)
    if (ramp() == null) return keptStart() + at * pace()
    val kept = keptRange() ?: return keptStart()
    var low = kept.start
    var high = checkNotNull(kept.endExclusive)
    while (high - low > 1.nanoseconds) {
      val middle = low + (high - low) / 2
      if (runOffsetOf(middle) < at) low = middle else high = middle
    }
    return high
  }

  private fun keptStart(): Duration = trimRange()?.start ?: Duration.ZERO

  private fun keptRange(): TimeRange? = trimRange() ?: sourceDuration?.let { TimeRange(Duration.ZERO, it) }

  private fun ramp(): ClipSpeed.Ramp? {
    if (!easeToSlow || content !is ClipContent.Video) return null
    val kept = keptRange() ?: return null
    val third = checkNotNull(kept.duration) / 3
    if (third <= Duration.ZERO) return null
    return ClipSpeed.Ramp(
      listOf(
        SpeedPoint(kept.start + third, 1.0, Easing.EaseInOut),
        SpeedPoint(kept.start + third * 3 / 2, EASE_TO_SLOW_FACTOR, Easing.EaseInOut),
        SpeedPoint(kept.start + third * 2, 1.0),
      ),
    )
  }

  private fun pace(): Double = if (content is ClipContent.Video) speed else 1.0

  fun clip(
    trimmed: Boolean = true,
    open: Boolean = true,
    panned: Boolean = true,
  ): Clip =
    when (content) {
      is ClipContent.Video -> {
        clipOf(content.source) {
          val range = if (trimmed) trimRange() else null
          val whole = sourceDuration
          when {
            range != null -> trim(range)
            !open && whole != null -> trim(TimeRange(Duration.ZERO, whole))
          }
          snapWithin(snapWithinSeconds.asSeconds())
          speed(ramp() ?: ClipSpeed.Constant(speed))
          audio(audio)
          audioTrack?.let { audioTrack(it) }
          fades()
          looks(panned)
        }
      }
      is ClipContent.Image -> {
        clipOf(MediaSource.Image(content.image, holdSeconds.asSeconds())) {
          fades()
          looks(panned)
        }
      }
      ClipContent.Solid -> {
        clipOf(MediaSource.Solid(color, holdSeconds.asSeconds())) {
          fades()
          looks(panned)
        }
      }
    }

  private fun ClipBuilder.fades() {
    fadeIn(fadeInSeconds.asSeconds())
    fadeOut(fadeOutSeconds.asSeconds())
  }

  private fun ClipBuilder.looks(panned: Boolean) {
    val own =
      effectsOf {
        addAll(transform.effects)
        addAll(grade.effects)
        if (panned && pans) kenBurns(panFrom, panTo, panEasing)
      }
    if (own.isNotEmpty()) effects { addAll(canonicalOrder(own)) }
  }

  fun reset() {
    trimEnabled = false
    trimStartSeconds = 0f
    trimEndSeconds = wholeSeconds()
    snapWithinSeconds = 0f
    speed = 1.0
    easeToSlow = false
    fadeInSeconds = 0f
    fadeOutSeconds = 0f
    transition = null
    transitionOut = null
    audio = AudioLevel.Inherit
    audioTrack = null
    holdSeconds = DEFAULT_HOLD_SECONDS
    color = EditState.BLACK
    panEnabled = false
    panFrom = NormalizedRect.Full
    panTo = DEFAULT_PAN_TO
    panEasing = Easing.EaseInOut
    grade.reset()
    transform.reset()
  }

  private fun wholeSeconds(): Float = sourceDuration?.let { it.inWholeMilliseconds / 1000f } ?: 0f

  public companion object {
    public const val DEFAULT_HOLD_SECONDS: Float = 2f

    public val DEFAULT_PAN_TO: NormalizedRect = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
  }
}

@Stable
public class Sequence {
  private val items: SnapshotStateList<ClipEdit> = mutableStateListOf()
  private val extras: SnapshotStateList<TrackEdit> = mutableStateListOf()
  private var nextId = 0
  private var nextTrackId = 0

  val clips: List<ClipEdit>
    get() = items

  val tracks: List<TrackEdit>
    get() = extras

  var selected: ClipId? by mutableStateOf(null)
    private set

  val selectedClip: ClipEdit?
    get() = items.firstOrNull { it.id == selected }

  val playable: List<ClipEdit>
    get() = items.filter { it.failure == null }

  val lead: ClipEdit?
    get() = playable.firstOrNull { it.info?.video != null }

  val duration: Duration?
    get() =
      if (playable.isEmpty()) {
        Duration.ZERO
      } else {
        compositionOf {
          playable.forEach { clip(built(it, open = false)) }
          extras.forEach { extra -> extra.track(open = false)?.let { track(it) } }
        }.duration
      }

  fun add(
    content: ClipContent,
    label: String,
    preset: SamplePreset? = null,
    at: Int = items.size,
  ): ClipEdit {
    val clip = ClipEdit(ClipId(nextId++), content, label, preset)
    items.add(at.coerceIn(0, items.size), clip)
    selected = clip.id
    return clip
  }

  fun addTrack(
    label: String,
    kind: TrackKind = TrackKind.AudioBed,
  ): TrackEdit = TrackEdit(TrackId(nextTrackId++), label, kind).also { extras += it }

  fun moveTrack(
    id: TrackId,
    to: Int,
  ) {
    val index = extras.indexOfFirst { it.id == id }
    if (index < 0) return
    val target = to.coerceIn(0, extras.lastIndex)
    if (target != index) extras.add(target, extras.removeAt(index))
  }

  fun addTo(
    track: TrackEdit,
    content: ClipContent,
    label: String,
    preset: SamplePreset? = null,
  ): ClipEdit = ClipEdit(ClipId(nextId++), content, label, preset).also { track.add(it) }

  fun removeTrack(id: TrackId) {
    extras.removeAll { it.id == id }
  }

  fun remove(id: ClipId) {
    val index = items.indexOfFirst { it.id == id }
    if (index < 0) return
    items.removeAt(index)
    if (selected == id) selected = (items.getOrNull(index) ?: items.lastOrNull())?.id
  }

  fun move(
    id: ClipId,
    to: Int,
  ) {
    val index = items.indexOfFirst { it.id == id }
    if (index < 0) return
    val target = to.coerceIn(0, items.lastIndex)
    if (target != index) items.add(target, items.removeAt(index))
  }

  fun select(id: ClipId) {
    if (items.any { it.id == id }) selected = id
  }

  fun clear() {
    items.clear()
    extras.clear()
    selected = null
  }

  internal fun built(
    edit: ClipEdit,
    trimmed: Boolean = true,
    open: Boolean = true,
    panned: Boolean = true,
  ): Clip =
    edit
      .clip(trimmed = trimmed, open = open, panned = panned)
      .withTransitionIn(edit.transition)
      .withTransitionOut(edit.transitionOut.takeIf { edit === playable.lastOrNull() })

  fun clipStarts(): List<Duration> {
    val measured = items.filter { it.failure == null && it.duration != null }
    val spans = Track(measured.map { built(it, open = false) }).clipSpans.orEmpty()
    var cursor = Duration.ZERO
    return items.map { edit ->
      val index = measured.indexOf(edit)
      if (index < 0) {
        cursor
      } else {
        cursor = spans[index].endExclusive ?: cursor
        spans[index].start
      }
    }
  }

  fun transitionRoom(id: ClipId): Duration {
    val clips = playable
    val index = clips.indexOfFirst { it.id == id }
    val length = clips.getOrNull(index)?.duration ?: return Duration.ZERO
    val following = clips.getOrNull(index + 1)
    val tail = transitionLeadOf(if (following == null) clips[index].transitionOut else following.transition)
    val before = clips.getOrNull(index - 1)
    val beforeRoom =
      before?.let { (it.duration ?: Duration.ZERO) - transitionLeadOf(it.transition) } ?: length
    return minOf(length - tail, beforeRoom).coerceAtLeast(Duration.ZERO)
  }

  fun transitionOutRoom(id: ClipId): Duration {
    val clip = playable.firstOrNull { it.id == id } ?: return Duration.ZERO
    val length = clip.duration ?: return Duration.ZERO
    return (length - transitionLeadOf(clip.transition)).coerceAtLeast(Duration.ZERO)
  }

  fun startOf(id: ClipId): Duration? = items.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { clipStarts()[it] }

  fun clipAt(time: Duration): ClipEdit? {
    val starts = clipStarts()
    return items
      .withIndex()
      .lastOrNull { (index, clip) -> starts[index] <= time && (clip.duration ?: Duration.ZERO) > Duration.ZERO }
      ?.value
  }

  fun timeOf(
    id: ClipId,
    sourceTime: Duration,
  ): Duration? {
    val clip = items.firstOrNull { it.id == id } ?: return null
    return startOf(id)?.let { it + clip.runOffsetOf(sourceTime) }
  }

  fun sourceTimeOf(
    id: ClipId,
    time: Duration,
  ): Duration? {
    val clip = items.firstOrNull { it.id == id } ?: return null
    return startOf(id)?.let { clip.sourceTimeAt(time - it) }
  }

  fun reset() {
    items.forEach { it.reset() }
    extras.forEach { it.reset() }
  }
}

private val EASE_TO_SLOW_FACTOR = 0.25

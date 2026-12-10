@file:OptIn(ExperimentalFilmstripApi::class, InternalFilmstripApi::class)

package dev.jordond.filmstrip.sample.ui.screen

import androidx.compose.runtime.Composable
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.sample.ClipEdit
import dev.jordond.filmstrip.sample.SampleAppState
import dev.jordond.filmstrip.sample.TrackEdit
import dev.jordond.filmstrip.sample.asSeconds
import dev.jordond.filmstrip.sample.edge
import dev.jordond.filmstrip.sample.ui.ChipGroup
import dev.jordond.filmstrip.sample.ui.SliderRow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun TransitionSection(
  state: SampleAppState,
  clip: ClipEdit,
  track: TrackEdit? = null,
) {
  val playable = track?.playable ?: state.sequence.playable
  val last = playable.lastOrNull()?.id == clip.id

  ToolSection("Transition") {
    Note(
      if (track == null) {
        "How this clip opens. A dissolve overlaps the clip before it, so the timeline gets shorter"
      } else {
        "How this clip opens. On the layer's first clip it mixes with what is beneath the layer"
      },
    )
    TransitionControls(
      transition = clip.transition,
      room = track?.transitionRoom(clip.id) ?: state.sequence.transitionRoom(clip.id),
      onChange = {
        clip.transition = it
        state.onEditChanged()
      },
    )
    if (last) {
      Note(
        if (track ==
          null
        ) {
          "How the last clip ends, into a colour"
        } else {
          "How the layer's last clip ends, over what is beneath"
        },
      )
      TransitionControls(
        transition = clip.transitionOut,
        room = track?.transitionOutRoom(clip.id) ?: state.sequence.transitionOutRoom(clip.id),
        onChange = {
          clip.transitionOut = it
          state.onEditChanged()
        },
      )
    }
    state.exports.verdict
      .transitionRefusals()
      .forEach { Note(it) }
  }
}

@Composable
private fun TransitionControls(
  transition: Transition?,
  room: Duration,
  onChange: (Transition?) -> Unit,
) {
  val pick = transition.pick()

  ChipGroup(
    options = TransitionPick.entries.map { it.label to it },
    selected = pick,
    onSelect = { next -> onChange(transition.switchedTo(next, room)) },
  )

  val edge = transition?.kind?.edge()
  if (transition != null && edge != null) {
    ChipGroup(
      options = TransitionEdge.entries.map { it.label() to it },
      selected = edge,
      onSelect = { onChange(transition.withKind(pick.kind(it)!!)) },
    )
  }

  if (transition == null) return
  val longest = pick.longest(room)
  if (longest <= MIN_TRANSITION) {
    Note("The clip is too short to leave more room")
    return
  }
  val seconds = transition.duration.coerceAtMost(longest).inWholeMilliseconds / 1000f
  SliderRow(
    label = "Length",
    value = seconds,
    valueLabel = secondsLabel(seconds),
    range = (MIN_TRANSITION.inWholeMilliseconds / 1000f)..(longest.inWholeMilliseconds / 1000f),
    onValueChange = { onChange(transition.withDuration(it.asSeconds().coerceIn(MIN_TRANSITION, longest))) },
    onReset = { onChange(transition.withDuration(DEFAULT_TRANSITION.coerceIn(MIN_TRANSITION, longest))) },
  )
}

internal enum class TransitionPick(
  val label: String,
) {
  None("None"),
  Dissolve("Dissolve"),
  FadeThrough("Fade through"),
  Wipe("Wipe"),
  Slide("Slide"),
  Push("Push"),
  ;

  fun kind(edge: TransitionEdge = TransitionEdge.Start): TransitionKind? =
    when (this) {
      None -> null
      Dissolve -> TransitionKind.Dissolve
      FadeThrough -> TransitionKind.FadeThrough()
      Wipe -> TransitionKind.Wipe(edge)
      Slide -> TransitionKind.Slide(edge)
      Push -> TransitionKind.Push(edge)
    }

  fun longest(room: Duration): Duration {
    val kind = kind() ?: return Duration.ZERO
    val share = transitionLeadOf(Transition(kind, 1.seconds)) / 1.seconds
    return minOf((room / share).inWholeMilliseconds.milliseconds, MAX_TRANSITION)
  }
}

internal fun Transition?.switchedTo(
  next: TransitionPick,
  room: Duration,
): Transition? {
  val longest = next.longest(room)
  return when {
    next == TransitionPick.None -> {
      null
    }
    longest < MIN_TRANSITION -> {
      this
    }
    else -> {
      val edge = this?.kind?.edge() ?: TransitionEdge.Start
      val kept = this?.duration ?: DEFAULT_TRANSITION
      Transition(next.kind(edge)!!, kept.coerceIn(MIN_TRANSITION, longest))
    }
  }
}

private fun TransitionEdge.label(): String =
  when (this) {
    TransitionEdge.Start -> "From start"
    TransitionEdge.Top -> "From top"
    TransitionEdge.End -> "From end"
    TransitionEdge.Bottom -> "From bottom"
  }

internal fun Transition?.pick(): TransitionPick =
  when (this?.kind) {
    null -> TransitionPick.None
    TransitionKind.Dissolve -> TransitionPick.Dissolve
    is TransitionKind.FadeThrough -> TransitionPick.FadeThrough
    is TransitionKind.Wipe -> TransitionPick.Wipe
    is TransitionKind.Slide -> TransitionPick.Slide
    is TransitionKind.Push -> TransitionPick.Push
    else -> TransitionPick.None
  }

private fun Verdict?.transitionRefusals(): List<String> =
  (this as? Verdict.Incapable)
    ?.reasons
    .orEmpty()
    .filterIsInstance<FilmstripError.InvalidComposition>()
    .filter {
      it.problem is CompositionProblem.TransitionsOverlap ||
        it.problem is CompositionProblem.TransitionOutNotLast ||
        it.problem is CompositionProblem.TransitionUnsupported
    }.map { it.message }

private val MIN_TRANSITION = 100.milliseconds
private val MAX_TRANSITION = 5.seconds
private val DEFAULT_TRANSITION = 1.seconds

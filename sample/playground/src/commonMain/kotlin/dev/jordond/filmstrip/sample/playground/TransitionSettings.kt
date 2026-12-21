package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal enum class TransitionChoice(
  val label: String,
  val hasEdge: Boolean,
) {
  FadeThrough("FADE THROUGH", false),
  Dissolve("DISSOLVE", false),
  Wipe("WIPE", true),
  Slide("SLIDE", true),
  Push("PUSH", true),
}

internal val TRANSITION_DURATIONS: List<Duration> = listOf(250.milliseconds, 500.milliseconds, 1.seconds, 2.seconds)

internal data class TransitionSettings(
  val choice: TransitionChoice = TransitionChoice.Dissolve,
  val edge: TransitionEdge = TransitionEdge.Start,
  val duration: Duration = 1.seconds,
)

private val FIRST_START = 0.seconds
private val FIRST_END = 4.seconds
private val SECOND_START = 2.seconds
private val SECOND_END = 6.seconds

@OptIn(ExperimentalFilmstripApi::class)
internal fun transitionOf(settings: TransitionSettings): Transition {
  val kind =
    when (settings.choice) {
      TransitionChoice.FadeThrough -> TransitionKind.FadeThrough(ArgbColor.Black)
      TransitionChoice.Dissolve -> TransitionKind.Dissolve
      TransitionChoice.Wipe -> TransitionKind.Wipe(settings.edge)
      TransitionChoice.Slide -> TransitionKind.Slide(settings.edge)
      TransitionChoice.Push -> TransitionKind.Push(settings.edge)
    }
  return Transition(kind, settings.duration)
}

internal fun transitionsEdit(
  first: MediaSource,
  second: MediaSource,
  settings: TransitionSettings,
): Composition =
  compositionOf {
    clip(first) { trim(FIRST_START..<FIRST_END) }
    clip(second) {
      trim(SECOND_START..<SECOND_END)
      transitionIn(transitionOf(settings))
    }
  }

internal fun transitionCallCode(
  indent: String,
  name: String,
  settings: TransitionSettings,
): List<CodePart> {
  val kind =
    when (settings.choice) {
      TransitionChoice.FadeThrough -> "TransitionKind.FadeThrough(ArgbColor.Black)"
      TransitionChoice.Dissolve -> "TransitionKind.Dissolve"
      else -> "TransitionKind.${settings.choice.name}(TransitionEdge.${settings.edge.name})"
    }
  return listOf(
    CodePart("$indent$name(", CodeKind.Call),
    CodePart(kind, CodeKind.Value),
    CodePart(", ", CodeKind.Call),
    CodePart(durationCode(settings.duration), CodeKind.Value),
    CodePart(")", CodeKind.Call),
  )
}

internal fun transitionsCode(settings: TransitionSettings): List<List<CodePart>> {
  fun trim(
    start: Duration,
    end: Duration,
  ) = listOf(
    CodePart("  trim(", CodeKind.Call),
    CodePart("${durationCode(start)}..<${durationCode(end)}", CodeKind.Value),
    CodePart(")", CodeKind.Call),
  )

  return buildList {
    if (settings.choice != TransitionChoice.FadeThrough) {
      add(listOf(CodePart("// Needs @OptIn(ExperimentalFilmstripApi::class)", CodeKind.Comment)))
    }
    add(listOf(CodePart("clip(beach) {", CodeKind.Frame)))
    add(trim(FIRST_START, FIRST_END))
    add(listOf(CodePart("}", CodeKind.Frame)))
    add(listOf(CodePart("clip(bridge) {", CodeKind.Frame)))
    add(trim(SECOND_START, SECOND_END))
    add(transitionCallCode("  ", "transitionIn", settings))
    add(listOf(CodePart("}", CodeKind.Frame)))
  }
}

internal fun transitionSummary(settings: TransitionSettings): String =
  buildList {
    add(settings.choice.label)
    if (settings.choice.hasEdge) add(settings.edge.name.uppercase())
    add(durationLabel(settings.duration))
  }.joinToString(" · ")

internal fun durationLabel(duration: Duration): String =
  if (duration.inWholeMilliseconds % 1000 == 0L) "${duration.inWholeSeconds}S" else "${duration.inWholeMilliseconds}MS"

private fun durationCode(duration: Duration): String =
  if (duration.inWholeMilliseconds % 1000 == 0L) {
    "${duration.inWholeSeconds}.seconds"
  } else {
    "${duration.inWholeMilliseconds}.milliseconds"
  }

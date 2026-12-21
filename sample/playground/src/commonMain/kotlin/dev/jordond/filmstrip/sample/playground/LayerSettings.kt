package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal enum class LayerSpot(
  val label: String,
  val rect: NormalizedRect,
) {
  TopLeft("TOP LEFT", NormalizedRect(0.04f, 0.04f, 0.37f, 0.37f)),
  TopRight("TOP RIGHT", NormalizedRect(0.63f, 0.04f, 0.96f, 0.37f)),
  BottomLeft("BOTTOM LEFT", NormalizedRect(0.04f, 0.63f, 0.37f, 0.96f)),
  BottomRight("BOTTOM RIGHT", NormalizedRect(0.63f, 0.63f, 0.96f, 0.96f)),
  LeftHalf("LEFT HALF", NormalizedRect(0f, 0f, 0.5f, 1f)),
  RightHalf("RIGHT HALF", NormalizedRect(0.5f, 0f, 1f, 1f)),
  Full("FULL FRAME", NormalizedRect(0f, 0f, 1f, 1f)),
}

internal val LAYER_OPACITIES: List<Float> = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

internal val LAYER_STARTS: List<Duration> = listOf(0.seconds, 1.seconds, 2.seconds)

internal data class LayerSettings(
  val spot: LayerSpot = LayerSpot.TopRight,
  val opacity: Float = 1f,
  val start: Duration = 1.seconds,
  val transitionIn: TransitionSettings? = null,
  val transitionOut: TransitionSettings? = null,
)

private val PRIMARY_END = 6.seconds
private val LAYER_TRIM_START = 2.seconds
private val LAYER_TRIM_END = 5.seconds

internal fun layersEdit(
  primary: MediaSource,
  layer: MediaSource,
  settings: LayerSettings,
): Composition =
  compositionOf {
    clip(primary) { trim(Duration.ZERO..<PRIMARY_END) }
    track(TrackContent.Video) {
      start(settings.start)
      placement(settings.spot.rect, settings.opacity)
      clip(layer) {
        trim(LAYER_TRIM_START..<LAYER_TRIM_END)
        settings.transitionIn?.let { transitionIn(transitionOf(it)) }
        settings.transitionOut?.let { transitionOut(transitionOf(it)) }
      }
    }
  }

internal fun layersCode(settings: LayerSettings): List<List<CodePart>> {
  val rect = settings.spot.rect
  val corners = listOf(rect.left, rect.top, rect.right, rect.bottom).joinToString(", ") { floatLiteral(it) }

  fun trim(
    indent: String,
    start: Duration,
    end: Duration,
  ) = listOf(
    CodePart("${indent}trim(", CodeKind.Call),
    CodePart("${start.inWholeSeconds}.seconds..<${end.inWholeSeconds}.seconds", CodeKind.Value),
    CodePart(")", CodeKind.Call),
  )

  val transitions = listOfNotNull(settings.transitionIn, settings.transitionOut)
  return buildList {
    if (transitions.any { it.choice != TransitionChoice.FadeThrough }) {
      add(listOf(CodePart("// Needs @OptIn(ExperimentalFilmstripApi::class)", CodeKind.Comment)))
    }
    add(listOf(CodePart("clip(beach) {", CodeKind.Frame)))
    add(trim("  ", Duration.ZERO, PRIMARY_END))
    add(listOf(CodePart("}", CodeKind.Frame)))
    add(listOf(CodePart("track(TrackContent.Video) {", CodeKind.Frame)))
    if (settings.start > Duration.ZERO) {
      add(
        listOf(
          CodePart("  start(", CodeKind.Call),
          CodePart("${settings.start.inWholeSeconds}.seconds", CodeKind.Value),
          CodePart(")", CodeKind.Call),
        ),
      )
    }
    add(
      buildList {
        add(CodePart("  placement(", CodeKind.Call))
        add(CodePart("NormalizedRect($corners)", CodeKind.Value))
        if (settings.opacity != 1f) {
          add(CodePart(", opacity = ", CodeKind.Call))
          add(CodePart(floatLiteral(settings.opacity), CodeKind.Value))
        }
        add(CodePart(")", CodeKind.Call))
      },
    )
    add(listOf(CodePart("  clip(bridge) {", CodeKind.Frame)))
    add(trim("    ", LAYER_TRIM_START, LAYER_TRIM_END))
    settings.transitionIn?.let { add(transitionCallCode("    ", "transitionIn", it)) }
    settings.transitionOut?.let { add(transitionCallCode("    ", "transitionOut", it)) }
    add(listOf(CodePart("  }", CodeKind.Frame)))
    add(listOf(CodePart("}", CodeKind.Frame)))
  }
}

internal fun layerSummary(settings: LayerSettings): String =
  listOf(settings.spot.label, "${(settings.opacity * PERCENT).toInt()}%", durationLabel(settings.start))
    .joinToString(" · ")

private const val PERCENT = 100

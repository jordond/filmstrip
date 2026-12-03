package dev.jordond.filmstrip.sample.tryit

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.compose.toArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.contrast
import dev.jordond.filmstrip.effects.color.saturation
import dev.jordond.filmstrip.effects.overlay.textOverlay
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.sample.SamplePreset
import dev.jordond.filmstrip.sample.samplePresets
import dev.jordond.filmstrip.sample.ui.Tokens
import dev.jordond.filmstrip.style.TextStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal data class Steps(
  val trim: Boolean = false,
  val grade: Boolean = false,
  val title: Boolean = false,
)

internal val beachClip: SamplePreset by lazy { samplePresets.first { it.file == "beach-sunset.mp4" } }

internal val TRIM_RANGE: OpenEndRange<Duration> = 2.seconds..<8.seconds

internal const val GRADE_SATURATION: Float = 2f

internal const val GRADE_CONTRAST: Float = 1.15f

internal const val TITLE_TEXT: String = "SUMMER '96"

internal val titleStyle: TextStyle =
  TextStyle(fontSize = 0.05f, resolvedFontFamily = "Rubik Mono One", color = Tokens.titleCream.toArgbColor())

internal val titleAnchor: Anchor = Anchor(0.5f, 0.18f)

internal fun beachEdit(
  source: MediaSource,
  steps: Steps,
): Composition =
  compositionOf {
    clip(source) { if (steps.trim) trim(TRIM_RANGE) }
    effects {
      if (steps.grade) {
        saturation(GRADE_SATURATION)
        contrast(GRADE_CONTRAST)
      }
      if (steps.title) textOverlay(TITLE_TEXT, style = titleStyle, anchor = titleAnchor)
    }
  }

internal fun sourcePosition(
  position: Duration,
  steps: Steps,
): Duration = if (steps.trim) TRIM_RANGE.start + position else position

internal fun editPosition(
  source: Duration,
  steps: Steps,
): Duration =
  if (steps.trim) {
    source.coerceIn(TRIM_RANGE.start, TRIM_RANGE.endExclusive) - TRIM_RANGE.start
  } else {
    source
  }

internal fun writeExport(
  filmstrip: Filmstrip,
  edit: Composition,
  spec: ExportSpec,
  sink: MediaSink,
): Flow<ExportStatus> =
  flow {
    when (val verdict = filmstrip.plan(edit, spec)) {
      is Verdict.Runnable -> emitAll(filmstrip.export(verdict.plan, sink))
      is Verdict.Incapable -> emit(ExportStatus.Failure(verdict.reasons))
    }
  }

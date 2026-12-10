package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
internal object LayerEdgeRig {
  class Edge(
    val transition: ResolvedTransition,
    val sense: LayerEdgeSense,
  ) {
    val middle: Int get() = (transition.slots.first + (transition.slots.last - transition.slots.first) / 4).toInt()

    val progress: Double
      get() = transitionProgressAt(middle.toLong(), transition.slots, transition.easing)
  }

  suspend fun under(): MediaSource = patternClip(DARK, "edge-dark", FRAMES)

  suspend fun layered(
    rect: NormalizedRect,
    layer: MediaSource,
    sense: LayerEdgeSense?,
    kind: TransitionKind?,
  ): Composition {
    val primary = under()
    return compositionOf {
      clip(primary) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(rect)
        clip(layer) {
          trim(Duration.ZERO, 1.seconds)
          if (kind != null && sense == LayerEdgeSense.In) transitionIn(kind, EDGE)
          if (kind != null && sense == LayerEdgeSense.Out) transitionOut(kind, EDGE)
        }
      }
    }
  }

  suspend fun alone(): Composition {
    val primary = under()
    return compositionOf { clip(primary) { trim(Duration.ZERO, 1.seconds) } }
  }

  suspend fun at(
    composition: Composition,
    slot: Int,
  ): Luma {
    val lowered = withContext(Dispatchers.Default) { resolvedOf(composition).toAvComposition() }
    val read = lowered.lumaAt(outputSlotTime(slot.toLong(), RATE))
    lowered.chainFailure().shouldBeNull()
    return read
  }

  suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), WIPE_SIZE).inWholePixelsOf(WIPE_SIZE)

  fun assertCode(
    read: Int,
    expected: Int,
    what: String,
  ) {
    withClue("$what read $read against $expected") { (abs(read - expected) <= RAW_TOLERANCE).shouldBeTrue() }
  }

  const val RATE_FPS = 30
  const val FRAMES = 36
  const val PAIR_SLOT = 8
  const val PASS_ZERO_SLOT = 3
  const val PASS_ONE_SLOT = 9
  const val PASS_TWO_SLOT = 15
  const val PASS_THREE_SLOT = 21
  const val BRIGHT = 140
  const val MIDDLE = 80
  const val DARK = 15
  const val RAW_TOLERANCE = 2
  const val SIMULATOR_TOLERANCE = 3
  const val PROBE = 7
  const val EDGE_MARGIN = 6
  const val EDGE_STEP = 5
  const val MAX_ALPHA = 255.0
  const val MISSES_SHOWN = 8
  val FLAT = Triple(200, 200, 200)
  val STILL_LEFT = Triple(150, 150, 150)
  val STILL_RIGHT = Triple(240, 240, 240)
  val RATE = FrameRate.of(RATE_FPS)
  val EDGE = 400.milliseconds
  val PASS = 200.milliseconds
  val EVEN = NormalizedRect(80f / 320, 36f / 180, 240f / 320, 144f / 180)
  val ODD = NormalizedRect(161f / 320, 91f / 180, 301f / 320, 171f / 180)
  val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
  val CORAL = ArgbColor(0xFFFF7F50L)
  val HALF_GREY = ArgbColor(0x80C0C0C0L)
  val TIMEOUT = 10.minutes
  val SPEC =
    ExportSpec(
      heightPx = 180,
      videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
    ).withFrameRate(RATE)
}

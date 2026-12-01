package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.diagnostics.DiagnosticListener
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.preview.FfmpegPreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_COLOR
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.Color
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What the ffmpeg preview suites share: the compositions they open, and the helpers that read a preview
 * frame and the export frame it has to match.
 */
abstract class FfmpegPreviewCase {
  internal val fixtures = File(System.getProperty("filmstrip.fixtures").orEmpty())
  internal val landscape = File(fixtures, "export_landscape.mp4")
  internal val portrait = File(fixtures, "export_portrait.mp4")

  internal val commands = mutableListOf<DiagnosticEvent>()

  internal val components =
    ComponentRegistry
      .Builder()
      .addEffectResolver(BuiltInEffectResolver())
      .addDiagnosticListener(DiagnosticListener { event -> synchronized(commands) { commands += event } })
      .build()

  internal val engine = FfmpegExportEngine(components, FfmpegRuntime.of(FfmpegConfig()))
  internal val filterFrames = FilterFrames()

  internal suspend fun open(
    composition: Composition,
    at: Duration,
  ): FfmpegPreviewStream {
    val result = engine.openPreview(composition, ExportSpec(), at = at)
    return result.shouldBeInstanceOf<PreviewStreamResult.Opened>().stream.shouldBeInstanceOf<FfmpegPreviewStream>()
  }

  internal suspend fun firstFrame(
    composition: Composition,
    at: Duration,
  ): ByteArray = frames(composition, at, 1).single()

  // The frame on the slot [at] lands on, read forward from the head, which is the frame a scrub
  // landing on the same slot has to agree with.
  internal suspend fun forwardFrame(
    composition: Composition,
    at: Duration,
  ): ByteArray = frames(composition, Duration.ZERO, outputSlotOf(at, FrameRate.of(FIXTURE_RATE)).toInt() + 1).last()

  internal suspend fun frames(
    composition: Composition,
    at: Duration,
    count: Int,
  ): List<ByteArray> {
    val stream = open(composition, at)
    return try {
      buildList {
        repeat(count) { index ->
          add(
            withClue("the pump ran out before frame $index at $at") {
              stream.next().shouldNotBeNull()
            },
          )
        }
      }
    } finally {
      stream.close()
    }
  }

  // A white square in the corner the frame starts at, drawn big enough that what it is drawn at
  // shows on the frame.
  internal fun watermark(
    opacity: Float = 1f,
    visibleDuring: TimeRange? = null,
    animation: OverlayAnimation? = null,
  ): ImageOverlay =
    ImageOverlay(
      image = ImageSource.ofBytes(WHITE_SQUARE),
      corner = Corner.TopStart,
      margin = 0f,
      scale = OVERLAY_SCALE,
      opacity = opacity,
      visibleDuring = visibleDuring,
      animation = animation,
    )

  internal suspend fun resolved(composition: Composition): ResolvedComposition =
    engine.resolve(composition, ExportSpec()).shouldBeInstanceOf<ResolveResult.Resolved>().composition

  internal fun graded(): Composition {
    withClue("the fixture ${landscape.absolutePath} was not downloaded") { landscape.isFile.shouldBeTrue() }
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.of(landscape.absolutePath))))),
      effects = listOf(Brightness(BRIGHTNESS)),
    )
  }

  internal companion object {
    val TIMEOUT = 2.minutes
    val HIGH_BITRATE = Bitrate.mbps(200)

    val FIXTURE_FRAME = Size(640, 360)
    const val CHANNELS = 4
    const val BRIGHTNESS = 1.4f

    // Frame 12 on the fixture's 30fps grid, in the middle of the clip rather than at either end.
    val PROBE_POSITION = 400.milliseconds
    const val PROBE_FRAME = 12

    val FIXTURE_LENGTH = 2.seconds
    const val FIXTURE_RATE = 30
    val FIXTURE_FRAME_STEP = 1.seconds / FIXTURE_RATE
    const val TAIL_FRAMES = 3

    // A quarter of the frame width, so the overlay covers enough of the picture that the opacity it
    // is drawn at cannot round away.
    const val OVERLAY_SCALE = 0.25f

    // A third of the way into a frame period, so the scrub lands on the slot it sits in while the
    // first source frame at or after it is the next one. The fade is steep enough that one frame of
    // it moves the drawn pixels.
    val OFF_GRID_POSITION = 510.milliseconds
    val OFF_GRID_FADE = 1.seconds

    val WHITE_SQUARE: ByteArray = pngOf(Color.WHITE.rgb, OVERLAY_SIZE)
    val OVERLAY_SQUARE: ByteArray = pngOf(OVERLAY_COLOR, OVERLAY_SIZE)
  }
}

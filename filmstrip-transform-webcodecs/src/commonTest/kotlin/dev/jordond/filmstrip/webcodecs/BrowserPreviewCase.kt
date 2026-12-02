package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the browser preview suites share: the compositions they open, and the helpers that draw a preview
 * slot and read back the frame the export writes for it.
 */
abstract class BrowserPreviewCase {
  internal suspend fun heldTailComposition(): Composition {
    val bed = makeClip(width = WIDTH, height = HEIGHT, frames = BED_FRAMES, frameRate = FrameRate.of(FRAME_RATE))
    return Composition(
      tracks =
        listOf(
          Track(listOf(Clip(MediaSource.Bytes(rampClip())))),
          Track(listOf(Clip(MediaSource.Bytes(bed))), content = TrackContent.Audio),
        ),
      audio = AudioSpec.Remove,
    )
  }

  internal suspend fun previewOf(composition: Composition): BrowserPreview =
    resolve(composition).toBrowserPreview(composition)

  internal suspend fun resolve(
    composition: Composition,
    frameRate: FrameRate? = null,
  ) = webCodecsExportEngine(
    components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
    prober = BrowserProber(),
  ).resolve(
    composition,
    ExportSpec(videoCodec = VideoCodec.H264, frameRate = frameRate),
  ).shouldBeInstanceOf<ResolveResult.Resolved>()
    .composition

  internal fun compositionOf(
    source: MediaSource,
    vararg effects: EffectSpec,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(source)))),
      effects = effects.toList(),
      audio = AudioSpec.Remove,
    )

  /**
   * A clip whose every frame is a different flat color, so a frame drawn for the wrong time is a
   * different color rather than an indistinguishable one.
   */
  internal suspend fun rampClip(): ByteArray =
    makeClip(
      width = WIDTH,
      height = HEIGHT,
      frames = FRAMES,
      frameRate = FrameRate.of(FRAME_RATE),
    ) { index, _ -> ramp(index) }

  internal fun frameTime(index: Int): Duration = (index * MILLIS_PER_SECOND / FRAME_RATE).milliseconds

  internal companion object {
    const val WIDTH = 64
    const val HEIGHT = 64
    const val FRAME_RATE = 30
    const val FRAMES = 30
    const val SPARSE_RATE = 20
    val SPEEDS = listOf(0.7, 1.5)
    const val MILLIS_PER_SECOND = 1_000

    // One inside the look-ahead, one well past it, so both the buffered path and the sampler path
    // are compared against the export rather than only whichever the window happened to serve.
    val PROBE_FRAMES = listOf(3, 21)

    // A late primary starts eighteen slots in, and each run is probed at its middle.
    const val LATE_SLOTS = 18
    const val GAP_PROBE = 9
    const val CLIP_PROBE = 15

    // Two seconds, under the one second primary the ramp fixture is.
    const val BED_FRAMES = 60
    const val WIDE_PROBE = 6
    const val BAR = 0.1

    const val RAMP_STEP = 6
    const val RAMP_BASE = 20
    const val MAX_CHANNEL = 255

    fun ramp(index: Int): Rgb = Rgb(RAMP_BASE + index * RAMP_STEP, RAMP_BASE + index, MAX_CHANNEL - index * RAMP_STEP)
  }
}

/**
 * The color at a point given as fractions of the frame, measured from the top left.
 */
internal fun PreviewFrame.at(
  x: Double,
  y: Double,
): Rgb {
  val column = (x * size.width).toInt().coerceIn(0, size.width - 1)
  val row = (y * size.height).toInt().coerceIn(0, size.height - 1)
  val offset = (row * size.width + column) * RGBA_CHANNELS
  return Rgb(
    pixels[offset].toInt() and BYTE_MASK,
    pixels[offset + 1].toInt() and BYTE_MASK,
    pixels[offset + 2].toInt() and BYTE_MASK,
  )
}

private const val RGBA_CHANNELS = 4
private const val BYTE_MASK = 0xFF

package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.avfoundation.internal.laidClip
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIImage
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class EveryTransitionKindTest {
  private val driver =
    AvDriver(
      prober = MediaProber { error("no probe") },
      components = ComponentRegistry.Builder().build(),
      lightMixLimit = { null },
    )

  @Test
  fun everyKindHasNoLimitOnAnSdrShape() {
    for (kind in everyTransitionKind) {
      for (shape in TransitionShape.entries) {
        val ask = TransitionAsk(kind, shape, drawsPicture = true, overlapsSound = true, hdrTransfer = null)

        withClue("$kind $shape") { shouldNotThrowAny { driver.transitionLimit(ask) }.shouldBeNull() }
      }
    }
  }

  @Test
  fun everyKindMixesAgainstAColour() {
    for (kind in everyTransitionKind) {
      val edge = edge(kind, Duration.ZERO, 400.milliseconds, 0L..11L, TransitionPartner.Colour(ArgbColor.Black))
      val chain = chainOf(videoClip(Duration.ZERO, 1.seconds, transitionIn = edge))

      chain.drawn(chain.current, SOURCE, 200.milliseconds)

      withClue("$kind") { chain.failure.shouldBeNull() }
    }
  }

  @Test
  fun everyOverlappingKindMixesBetweenTwoClips() {
    for (kind in everyTransitionKind.filter { Transition(it, 1.seconds).overlap > Duration.ZERO }) {
      val out = edge(kind, 600.milliseconds, 1_000.milliseconds, 18L..29L, TransitionPartner.Clip(1))
      val into = edge(kind, 600.milliseconds, 1_000.milliseconds, 18L..29L, TransitionPartner.Clip(0))
      val chain =
        chainOf(
          videoClip(Duration.ZERO, 1.seconds, transitionOut = out),
          videoClip(600.milliseconds, 1.seconds, transitionIn = into),
        )

      chain.drawn(chain.current, SOURCE, 800.milliseconds)

      withClue("$kind") { chain.failure.shouldBeNull() }
    }
  }

  private fun edge(
    kind: TransitionKind,
    from: Duration,
    to: Duration,
    slots: LongRange,
    partner: TransitionPartner,
  ): ResolvedTransition = ResolvedTransition(kind, TimeRange.of(from, to), slots, Easing.Linear, partner)

  private fun chainOf(vararg clips: ResolvedClip): CoreImageChain {
    val laid = resolved(clips.toList())
    val spans =
      laid.tracks.single().clips.map {
        it.spanning(
          start = it.span.start,
          end = checkNotNull(it.span.endExclusive),
          rotationDegrees = 0,
          outputSize = OUTPUT,
          layoutSize = OUTPUT,
          hdrTransfer = null,
          heldFrom = null,
          sdColor = null,
        )
      }
    return CoreImageChain(laid, spans, encodesHdr = false)
  }

  private fun videoClip(
    start: Duration,
    length: Duration,
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
  ): ResolvedClip {
    val laid = laidClip(VIDEO, start, length)
    return ResolvedClip(
      source = laid.source,
      info = laid.info,
      start = laid.start,
      end = laid.end,
      effects = laid.effects,
      gain = laid.gain,
      startsAtKeyFrame = laid.startsAtKeyFrame,
      span = laid.span,
      sourceIndex = laid.sourceIndex,
      lane = laid.lane,
      placement = laid.placement,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )
  }

  private fun resolved(clips: List<ResolvedClip>): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            TrackContent.AudioAndVideo,
            looping = false,
            start = Duration.ZERO,
            clips = clips,
            layer = null,
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.Hevc,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = 2.seconds,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private companion object {
    val OUTPUT = Size(640, 360)
    val VIDEO = MediaSource.ofPath("/filmstrip/does-not-exist.mp4")
    val SOURCE: CIImage =
      CIImage(color = CIColor.blackColor).imageByCroppingToRect(CGRectMake(0.0, 0.0, 640.0, 360.0))
  }
}

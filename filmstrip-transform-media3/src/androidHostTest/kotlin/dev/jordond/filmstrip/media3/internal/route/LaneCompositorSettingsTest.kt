package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.compositionVideoEffects
import dev.jordond.filmstrip.media3.internal.isGap
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class LaneCompositorSettingsTest {
  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @Test
  fun `a dissolve reads the shared progress with the incoming clip on the upper lane`() {
    val settings = settingsOf(TransitionKind.Dissolve)
    val window = settings.windows[1]
    window.incomingLane shouldBe UPPER_LANE

    window.quarters().forEach { slot ->
      val draw = settings.drawAt(slot, WIDTH, HEIGHT)
      draw.mode shouldBe LaneDrawMode.Dissolve
      draw.incomingLane shouldBe UPPER_LANE
      draw.progress shouldBe transitionProgressAt(slot, window.slots, EASING)
    }
  }

  @Test
  fun `a dissolve reads the shared progress with the incoming clip on the lower lane`() {
    val settings = settingsOf(TransitionKind.Dissolve)
    val window = settings.windows[0]
    window.incomingLane shouldBe LOWER_LANE

    window.quarters().forEach { slot ->
      val draw = settings.drawAt(slot, WIDTH, HEIGHT)
      draw.incomingLane shouldBe LOWER_LANE
      draw.progress shouldBe transitionProgressAt(slot, window.slots, EASING)
    }
  }

  @Test
  fun `the dissolved codes are the shared code for every pair at a mid window progress`() {
    val window = settingsOf(TransitionKind.Dissolve).windows[0]
    val progress = transitionProgressAt(window.quarters()[1], window.slots, EASING)
    val codes = dissolvedCodes(progress)

    listOf(0, 37, 128, 201, 255).forEach { from ->
      listOf(0, 64, 129, 230, 255).forEach { to ->
        (codes[from * EIGHT_BIT_CODES + to].toInt() and 0xFF) shouldBe dissolvedCode(from, to, progress)
      }
    }
  }

  @Test
  fun `outside a window the lane holding the only clip shows`() {
    val settings = settingsOf(TransitionKind.Dissolve)

    settings.drawAt(FIRST.first, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = UPPER_LANE)
    settings.drawAt(SECOND_ALONE, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = LOWER_LANE)
    settings.drawAt(THIRD.last, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = UPPER_LANE)
  }

  @Test
  fun `a plan with no lanes shows the upper lane on every frame`() {
    null.laneDrawAt(0L, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show)
  }

  @Test
  fun `a wipe edge sits where the shared function puts it in the middle of the window`() {
    TransitionEdge.entries.forEach { from ->
      val settings = settingsOf(TransitionKind.Wipe(from))
      settings.windows.forEach { window ->
        val slot = window.middle()
        val extent = extentFrom(from)
        val draw = settings.drawAt(slot, WIDTH, HEIGHT)
        val geometry = draw.geometry.shouldNotBeNull()

        draw.mode shouldBe LaneDrawMode.Wipe
        geometry.extentPx shouldBe extent
        geometry.edgePx shouldBe wipeEdgePx(transitionProgressAt(slot, window.slots, EASING), extent)
      }
    }
  }

  @Test
  fun `a slide and a push offset sit where the shared function puts them in the middle of the window`() {
    TransitionEdge.entries.forEach { from ->
      listOf(TransitionKind.Slide(from) to LaneDrawMode.Slide, TransitionKind.Push(from) to LaneDrawMode.Push)
        .forEach { (kind, mode) ->
          val settings = settingsOf(kind)
          settings.windows.forEach { window ->
            val slot = window.middle()
            val extent = extentFrom(from)
            val draw = settings.drawAt(slot, WIDTH, HEIGHT)

            draw.mode shouldBe mode
            draw.geometry.shouldNotBeNull().edgePx shouldBe
              slideOffsetPx(transitionProgressAt(slot, window.slots, EASING), extent)
          }
        }
    }
  }

  @Test
  fun `a mix carries the kept transfer so a kept HLG dissolve mixes in light`() {
    val slot = settingsOf(TransitionKind.Dissolve).windows[0].middle()

    settingsOf(TransitionKind.Dissolve, HdrTransfer.Hlg).drawAt(slot, WIDTH, HEIGHT).transfer shouldBe HdrTransfer.Hlg
    settingsOf(TransitionKind.Dissolve).drawAt(slot, WIDTH, HEIGHT).transfer.shouldBeNull()
  }

  @Test
  fun `a track with no clip on the lower lane lays no lanes`() {
    planOf(listOf(clip(FIRST, lane = 0))).laneCompositorSettings().shouldBeNull()
  }

  @Test
  fun `the frame processor route lays one video sequence per lane over the whole track`() {
    val composition = lowered(Media3Route.TwoInput, TransitionKind.Dissolve)
    val video = composition.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }

    video shouldHaveSize 2
    video[UPPER_LANE].editedMediaItems.map { it.isGap } shouldBe listOf(false, true, false)
    video[LOWER_LANE].editedMediaItems.map { it.isGap } shouldBe listOf(true, false, true)
    video.forEach { sequence ->
      sequence.editedMediaItems.sumOf { it.durationUs } shouldBe
        outputSlotTime(THIRD.last + 1, RATE).inWholeMicroseconds
    }
    composition.videoCompositorSettings.shouldBeInstanceOf<LaneCompositorSettings>()
  }

  @Test
  fun `the single input route lays one video sequence and the default compositor`() {
    val composition =
      planOf(listOf(clip(FIRST, lane = 0))).toMedia3(
        UnwrappedEffects,
        Media3ClipReads.None,
        ownsAudioSpeed = true,
        exactLengths = true,
        route = Media3Route.Single,
      )

    composition.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes } shouldHaveSize 1
    composition.videoCompositorSettings shouldBeSameInstanceAs VideoCompositorSettings.DEFAULT
  }

  @Test
  fun `the frame processor route adds no pass to the composition chain for lanes`() {
    planOf(clips(TransitionKind.Dissolve), HdrTransfer.Hlg)
      .compositionVideoEffects(route = Media3Route.TwoInput)
      .map { it::class } shouldBe listOf(HlgSignalPass::class)
  }

  @Test
  fun `a readback inside a window draws the lower lane first and mixes it into the upper lane's chain`() {
    val window = settingsOf(TransitionKind.Dissolve).windows.first()
    val preview = planOf(clips(TransitionKind.Dissolve)).toMedia3Preview(Media3ClipReads.None, Media3Route.TwoInput)

    window.quarters().forEach { slot ->
      val readback = preview.readbackAt(outputSlotTime(slot, RATE), revision = 1).shouldNotBeNull()
      val partner = readback.partner.shouldNotBeNull()

      withClue("slot $slot") {
        readback.span.lane shouldBe UPPER_LANE
        partner.span.lane shouldBe LOWER_LANE
        readback.effects.count { it is LaneMix } shouldBe 1
        partner.effects.count { it is LaneCapture } shouldBe 1
        partner.effects.none { it is LaneMix } shouldBe true
        partner.partner shouldBe null
      }
    }
  }

  @Test
  fun `a readback outside a window reads the lane holding the only clip alone`() {
    val preview = planOf(clips(TransitionKind.Dissolve)).toMedia3Preview(Media3ClipReads.None, Media3Route.TwoInput)

    val first = preview.readbackAt(outputSlotTime(FIRST.first, RATE), revision = 1).shouldNotBeNull()
    val second = preview.readbackAt(outputSlotTime(SECOND_ALONE, RATE), revision = 1).shouldNotBeNull()

    first.span.lane shouldBe UPPER_LANE
    first.partner shouldBe null
    second.span.lane shouldBe LOWER_LANE
    second.partner shouldBe null
    (first.effects + second.effects).none { it is LaneMix || it is LaneCapture } shouldBe true
  }

  private fun LaneWindow.quarters(): List<Long> {
    val count = slots.last - slots.first + 1
    return listOf(count / 4, count / 2, count * 3 / 4).map { slots.first + it - 1 }
  }

  private fun LaneWindow.middle(): Long = slots.first + (slots.last - slots.first + 1) / 2 - 1

  private fun extentFrom(from: TransitionEdge): Int =
    if (from == TransitionEdge.Top || from == TransitionEdge.Bottom) HEIGHT else WIDTH

  private fun lowered(
    route: Media3Route,
    kind: TransitionKind,
  ): Composition =
    planOf(clips(kind)).toMedia3(
      UnwrappedEffects,
      Media3ClipReads.None,
      ownsAudioSpeed = true,
      exactLengths = true,
      route = route,
    )

  private fun settingsOf(
    kind: TransitionKind,
    transfer: HdrTransfer? = null,
  ): LaneCompositorSettings = planOf(clips(kind), transfer).laneCompositorSettings().shouldNotBeNull()

  private fun clips(kind: TransitionKind): List<ResolvedClip> =
    listOf(
      clip(FIRST, lane = 0),
      clip(SECOND, lane = 1, transitionIn = edge(kind, SECOND.first..FIRST.last, 0)),
      clip(THIRD, lane = 0, transitionIn = edge(kind, THIRD.first..SECOND.last, 1)),
    )

  private fun edge(
    kind: TransitionKind,
    slots: LongRange,
    partner: Int,
  ) = ResolvedTransition(
    kind = kind,
    window = TimeRange.of(outputSlotTime(slots.first, RATE), outputSlotTime(slots.last + 1, RATE)),
    slots = slots,
    easing = EASING,
    partner = TransitionPartner.Clip(partner),
  )

  private fun clip(
    slots: LongRange,
    lane: Int,
    transitionIn: ResolvedTransition? = null,
  ): ResolvedClip {
    val span = TimeRange.of(outputSlotTime(slots.first, RATE), outputSlotTime(slots.last + 1, RATE))
    outputSlotsOf(span, RATE) shouldBe slots
    val length = checkNotNull(span.duration)
    return ResolvedClip(
      source = MediaSource.ofPath("clip.mp4"),
      info =
        MediaInfo(
          duration = length,
          video =
            VideoTrackInfo(
              codedSize = Size(WIDTH, HEIGHT),
              displaySize = Size(WIDTH, HEIGHT),
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = RATE,
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks = emptyList(),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = span,
      sourceIndex = 0,
      lane = lane,
      transitionIn = transitionIn,
    )
  }

  private fun planOf(
    clips: List<ResolvedClip>,
    transfer: HdrTransfer? = null,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(content = TrackContent.Video, looping = false, start = Duration.ZERO, clips = clips),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = Size(WIDTH, HEIGHT),
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.None,
          bitrate = null,
          frameRate = RATE,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(WIDTH, HEIGHT),
      fill = Fill.Black,
      duration = clips.maxOf { checkNotNull(it.span.endExclusive) },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = transfer,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private companion object {
    const val WIDTH = 320
    const val HEIGHT = 180
    val RATE = FrameRate.of(30)
    val EASING = Easing.EaseInOut
    val FIRST = 0L..29L
    val SECOND = 18L..47L
    val THIRD = 36L..65L
    const val SECOND_ALONE = 32L
  }
}

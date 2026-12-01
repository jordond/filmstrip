package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Which clip the browser plan draws on each slot of the output frame grid.
 *
 * Covers looping passes, late and off grid starts, clips under half a slot and the hold under longer audio.
 */
class BrowserPlannerSlotTest : BrowserPlannerCase() {
  // AudioSpec.AudioOnly writes a file with an audio track and nothing else. The plan has to say so
  // here, or the pipeline opens a video encoder and draws frames the caller never asked for.
  @Test
  fun audioOnlyPlansNothingToDraw() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.AudioOnly)
    val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac)
    val lowering =
      planner.lower(
        composition,
        Ask(
          spec,
          device(VideoCodec.H264, audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2))),
          mapOf(
            clip.source to
              info(
                audio =
                  AudioTrackInfo(
                    AudioTrackId(1),
                    trackCodecOf("mp4a"),
                    48_000,
                    2,
                    null,
                    language = null,
                    isDefault = true,
                  ),
              ),
          ),
        ),
      )

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    val render = lowering.graph.shouldNotBeNull()
    render.writesVideo shouldBe false
    render.clips shouldBe emptyList()
    render.videoEncoding.shouldBeNull()
    render.estimatedFrames shouldBe 0L
    render.audioFormat.shouldNotBeNull().sampleRate shouldBe 48_000
  }

  // The mixer renders in windows, so a long timeline costs a window at a time and there is nothing
  // left for the planner to refuse it over.
  @Test
  fun aLongMixIsPlannedRatherThanRefused() {
    val lowering = mixExport()

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph
      .shouldNotBeNull()
      .audioFormat
      .shouldNotBeNull()
      .sampleRate shouldBe 48_000
  }

  /**
   * A looping video primary under a longer audio-only track, which is case 3 of the looping suite
   * every backend runs.
   *
   * The render draws the passes the planner laid rather than repeating one clip of its own, so what
   * is drawn has to be the laid list: the same count, the same slots, and a last pass cut where the
   * composition ends. There is no encoder here to write the picture, so the passes are pinned on
   * the render instead of read back out of a file.
   *
   * At twenty five frames a second a pass is thirty seven and a half slots, so every other boundary
   * falls between two slots and each pass has to open on the slot the grid puts it on.
   */
  @Test
  fun aLoopingPrimaryDrawsEveryPassThePlannerLaid() {
    val bed = Clip(source("bed"), trim = LoopingCases.VIDEO_TRIM)
    val under = Clip(source("under"), trim = TimeRange(Duration.ZERO, LoopingCases.UNDERLAY_RUN))
    val tone = AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true)
    val lowering =
      planner.lower(
        composition =
          Composition(
            tracks =
              listOf(
                Track(listOf(bed), looping = true),
                Track(listOf(under), content = TrackContent.Audio),
              ),
            audio = AudioSpec.Keep,
          ),
        ask =
          Ask(
            spec =
              ExportSpec(
                videoCodec = VideoCodec.H264,
                audioCodec = AudioCodec.Aac,
                frameRate = FrameRate.of(GRID_RATE),
              ),
            device =
              device(
                VideoCodec.H264,
                audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2)),
              ),
            infos =
              mapOf(
                bed.source to info(width = 320, height = 240, duration = LOOP_SOURCE, audio = tone),
                under.source to info(duration = UNDER_SOURCE, audio = tone),
              ),
          ),
      )

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    val render = lowering.graph.shouldNotBeNull()
    render.duration shouldBe LoopingCases.UNDERLAY_RUN
    render.frameRate shouldBe FrameRate.of(GRID_RATE)

    // The schedule by name first, so a wrong pass count or an uncut last pass fails before any
    // geometry is compared.
    val track = render.audioTracks.first()
    val laid = track.clips
    val expected =
      passesCovering(LoopingCases.VIDEO_LENGTHS, render.duration - track.start).map { pass ->
        Triple(pass.index, track.start + pass.offset, track.start + pass.offset + pass.length)
      }
    laid.map { Triple(it.sourceIndex, it.span.start, it.span.endExclusive) } shouldBe expected

    // And the drawn clips against the laid ones rather than against those numbers again, since a
    // render working the repeat out for itself is what this pins.
    render.clips.size shouldBe laid.size
    var opens = render.leadFrames
    laid.forEachIndexed { index, pass ->
      val drawn = render.clips[index]
      withClue("pass $index") { drawn.source shouldBe bed.source }
      withClue("pass $index") { drawn.firstSlot shouldBe outputSlotOf(pass.span.start, FrameRate.of(GRID_RATE)) }
      withClue("pass $index opens away from where the one before it ended") { drawn.firstSlot shouldBe opens }
      withClue("pass $index") { drawn.trimStartUs shouldBe micros(pass.start) }
      withClue("pass $index") { drawn.trimEndUs shouldBe micros(pass.end) }
      opens = drawn.firstSlot + drawn.frames
    }
    render.leadFrames + render.clips.sumOf { it.frames } shouldBe
      outputSlotOf(checkNotNull(laid.last().span.endExclusive), FrameRate.of(GRID_RATE))
    // The loop runs the primary to the composition's end, so nothing is left for a held frame to cover.
    render.clips.forEachIndexed { index, drawn -> withClue("pass $index") { drawn.heldFrames shouldBe 0L } }

    // The track underneath does not loop, so it lays its one clip once across the whole run and
    // nothing about the primary's repeat reaches it.
    val beneath = render.audioTracks[1].clips.single()
    beneath.span.start shouldBe Duration.ZERO
    beneath.span.endExclusive shouldBe LoopingCases.UNDERLAY_RUN
  }

  // A primary that starts late draws every pass on the slot the grid puts it on, and the slots in
  // front of the first one belong to the render. The start sits off the frame grid, so the gap rounds
  // to its nearest slot and the first clip opens on the slot straight after the last gap frame.
  @Test
  fun aPrimaryThatStartsLateLeadsWithTheGapAndDrawsWhereItWasLaid() {
    val first = Clip(source("a"))
    val second = Clip(source("b"), trim = TimeRange(TRIM_START, TRIM_END))
    val composition =
      Composition(tracks = listOf(Track(listOf(first, second), start = LATE_START)), audio = AudioSpec.Remove)

    val render = lower(composition).graph.shouldNotBeNull()

    val laid = render.audioTracks.first().clips
    laid.first().span.start shouldBe LATE_START
    render.clips.size shouldBe laid.size
    laid.forEachIndexed { index, pass ->
      withClue("clip $index") { render.clips[index].firstSlot shouldBe outputSlotOf(pass.span.start, render.frameRate) }
    }

    render.leadFrames shouldBe outputSlotOf(LATE_START, render.frameRate)
    render.estimatedFrames shouldBe render.leadFrames + render.clips.sumOf { it.frames }
    // No gap slot reaches the first clip, so the timestamps the pipeline writes keep climbing
    // across the seam.
    render.clips.first().firstSlot shouldBe render.leadFrames
  }

  // The gap is the slot the shared grid puts the start on, which is what ffmpeg's tpad pads the same
  // start with. The rule itself is pinned where the grid is derived, so this reads the count against
  // the function rather than a copy of its answers.
  @Test
  fun aLateStartRoundsToTheNearestSlot() {
    listOf(
      510.milliseconds to 30,
      520.milliseconds to 30,
      250.milliseconds to 30,
      // Exactly half of a forty millisecond slot.
      20.milliseconds to 25,
      // Under half a slot.
      10.milliseconds to 30,
    ).forEach { (start, frameRate) ->
      withClue("a start of $start at $frameRate fps") {
        leadOf(start, FrameRate.of(frameRate)) shouldBe outputSlotOf(start, FrameRate.of(frameRate))
      }
    }
  }

  private fun leadOf(
    start: Duration,
    frameRate: FrameRate,
  ): Long {
    val composition =
      Composition(tracks = listOf(Track(listOf(Clip(source("a"))), start = start)), audio = AudioSpec.Remove)
    val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, frameRate = frameRate)

    val render = lower(composition, spec).graph.shouldNotBeNull()
    withClue("the plan ran at another rate than $start was measured against") { render.frameRate shouldBe frameRate }
    return render.leadFrames
  }

  // A primary with no gap leads with nothing, and its first clip opens the composition.
  @Test
  fun aPrimaryThatStartsWithTheCompositionHasNoLead() {
    val render = lower(compositionOf(listOf(Clip(source("a"))))).graph.shouldNotBeNull()

    render.leadFrames shouldBe 0L
    render.clips.single().firstSlot shouldBe 0L
    render.estimatedFrames shouldBe render.clips.single().frames
  }

  // A clip trimmed a quarter of a slot past a whole one covers the slots its span does and no more,
  // so the next clip opens on the slot straight after its last and the render runs to where the grid
  // puts the track's end.
  @Test
  fun anOffGridClipEndsOnTheSlotTheNextOneOpensOn() {
    val first = Clip(source("a"), trim = TimeRange(Duration.ZERO, OFF_GRID_LENGTH))
    val second = Clip(source("b"))

    val render = lower(compositionOf(listOf(first, second)), gridSpec()).graph.shouldNotBeNull()

    val laid = render.audioTracks.first().clips
    render.clips.first().frames shouldBe outputSlotsOf(laid.first().span, FrameRate.of(GRID_RATE)).count().toLong()
    render.clips.last().firstSlot shouldBe render.clips.first().firstSlot + render.clips.first().frames
    render.estimatedFrames shouldBe outputSlotOf(checkNotNull(laid.last().span.endExclusive), FrameRate.of(GRID_RATE))
  }

  // Exactly half a slot in. The gap takes the slot the grid rounds the start onto, and the first clip
  // opens on the slot straight after it rather than half way through it.
  @Test
  fun aStartHalfASlotInOpensTheFirstClipOnTheSlotAfterTheGap() {
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(source("a"))), start = HALF_SLOT_START)),
        audio = AudioSpec.Remove,
      )

    val render = lower(composition, gridSpec()).graph.shouldNotBeNull()

    render.leadFrames shouldBe outputSlotOf(HALF_SLOT_START, FrameRate.of(GRID_RATE))
    render.clips.first().firstSlot shouldBe render.leadFrames
  }

  // Ten milliseconds from a whole second never reaches the point half way to the next slot, so the
  // clip covers no slot of its own, draws nothing, and the clips either side of it meet.
  @Test
  fun aClipUnderHalfASlotBetweenTwoOthersDrawsNothing() {
    val composition =
      compositionOf(
        listOf(
          Clip(source("a")),
          Clip(source("b"), trim = TimeRange(Duration.ZERO, UNDER_HALF_SLOT)),
          Clip(source("c")),
        ),
      )

    val render = lower(composition, gridSpec()).graph.shouldNotBeNull()

    val laid = render.audioTracks.first().clips
    withClue("a span of $UNDER_HALF_SLOT covers a slot of its own") {
      outputSlotsOf(laid[1].span, FrameRate.of(GRID_RATE)).isEmpty() shouldBe true
    }
    render.clips[1].frames shouldBe 0L
    render.clips[2].firstSlot shouldBe render.clips[0].firstSlot + render.clips[0].frames
  }

  // A bed that outlasts the primary sets the composition's length, and the render holds the primary's last clip over
  // every slot past it. The last clip still draws only the slots its own span covers, and the tail opens on the slot
  // straight after them.
  @Test
  fun aBedThatOutlastsThePrimaryHoldsItsLastClipOverTheTail() {
    val primary =
      listOf(
        Clip(source("a"), trim = TimeRange(Duration.ZERO, TRIM_START)),
        Clip(source("b"), trim = TimeRange(Duration.ZERO, OFF_GRID_LENGTH)),
      )
    val lowering = lowerUnderABed(primary)

    val resolved = checkNotNull(lowering.export.composition)
    val render = lowering.graph.shouldNotBeNull()
    val tail = resolved.heldTail
    withClue("a bed of $BED_SOURCE under a shorter primary left no tail") { tail.isEmpty() shouldBe false }

    val laid = render.audioTracks.first().clips
    val last = render.clips.last()
    last.frames shouldBe outputSlotsOf(laid.last().span, FrameRate.of(GRID_RATE)).count().toLong()
    last.heldFrames shouldBe tail.count().toLong()
    tail.first shouldBe last.firstSlot + last.frames
    render.clips.dropLast(1).forEachIndexed { index, clip -> withClue("clip $index") { clip.heldFrames shouldBe 0L } }
    render.estimatedFrames shouldBe resolved.videoSlots
  }

  // Nothing outlasts the primary here, so no clip holds and the render walks the slots the grid gives the composition.
  @Test
  fun aPrimaryNothingOutlastsHoldsNoFrames() {
    val composition =
      compositionOf(listOf(Clip(source("a")), Clip(source("b"), trim = TimeRange(Duration.ZERO, OFF_GRID_LENGTH))))
    val lowering = lower(composition, gridSpec())

    val resolved = checkNotNull(lowering.export.composition)
    val render = lowering.graph.shouldNotBeNull()
    withClue("a primary with nothing under it left a tail of ${resolved.heldTail}") {
      resolved.heldTail.isEmpty() shouldBe true
    }
    render.clips.forEachIndexed { index, clip -> withClue("clip $index") { clip.heldFrames shouldBe 0L } }
    render.estimatedFrames shouldBe resolved.videoSlots
  }

  // A last clip too short to cover a slot draws nothing, so the frame held over the tail is the one the clip before it
  // closes on, and the hold sits on that clip instead.
  @Test
  fun aLastClipThatCoversNoSlotLeavesTheHoldOnTheClipBeforeIt() {
    val lowering =
      lowerUnderABed(listOf(Clip(source("a")), Clip(source("b"), trim = TimeRange(Duration.ZERO, UNDER_HALF_SLOT))))

    val resolved = checkNotNull(lowering.export.composition)
    val render = lowering.graph.shouldNotBeNull()
    val tail = resolved.heldTail
    withClue("a bed of $BED_SOURCE under a shorter primary left no tail") { tail.isEmpty() shouldBe false }

    val (covered, empty) = render.clips
    empty.frames shouldBe 0L
    empty.heldFrames shouldBe 0L
    covered.heldFrames shouldBe tail.count().toLong()
    tail.first shouldBe covered.firstSlot + covered.frames
    render.estimatedFrames shouldBe resolved.videoSlots
  }

  /**
   * Lowers [primary] at [GRID_RATE] over a bed of [BED_SOURCE] on an audio track of its own.
   *
   * The bed's source carries no audio, so nothing is mixed and the bed does no more than set how long the composition
   * runs.
   */
  private fun lowerUnderABed(primary: List<Clip>): LoweredExport<BrowserRender> {
    val bed = Clip(source("bed"))
    val composition =
      Composition(
        tracks = listOf(Track(primary), Track(listOf(bed), content = TrackContent.Audio)),
        audio = AudioSpec.Remove,
      )
    val infos = primary.associate { it.source to info() } + (bed.source to info(duration = BED_SOURCE))
    return lower(composition, gridSpec(), infos = infos)
  }

  private fun gridSpec(): ExportSpec =
    ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, frameRate = FrameRate.of(GRID_RATE))

  // The render carries its times as WebCodecs microseconds, so a laid clip is compared in those.
  private fun micros(duration: Duration): Double = duration.inWholeMicroseconds.toDouble()

  private companion object {
    // Fifteen slots and three tenths of another at the fabricated sources' thirty frames a second.
    val LATE_START = 510.milliseconds

    // A slot runs forty milliseconds at twenty five frames a second, so a start of twenty is exactly
    // half of one, a clip of 1.010 seconds ends a quarter of the way into one, and ten milliseconds is
    // a quarter of one.
    const val GRID_RATE = 25
    val HALF_SLOT_START = 20.milliseconds
    val OFF_GRID_LENGTH = 1_010.milliseconds
    val UNDER_HALF_SLOT = 10.milliseconds

    // Longer than any primary the tail cases lay over it.
    val BED_SOURCE = 5_000.milliseconds
  }
}

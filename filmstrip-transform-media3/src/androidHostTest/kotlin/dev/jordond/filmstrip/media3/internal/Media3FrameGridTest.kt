package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.runs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Where the lowering lays each clip's video and audio on media3's sequences.
 *
 * Video lands on the output frame grid and audio stays exact, so a track carrying both lowers to a sequence of each.
 * Every expected length is read off the shared frame grid rather than written down here, and the clips are windowed off
 * whole milliseconds so a lowering that clipped in milliseconds cannot land on the same numbers by accident.
 */
class Media3FrameGridTest : Media3FrameGridCase() {
  // media3 draws the picture from the first sequence that carries video, so that one comes first.
  @Test
  fun `a track carrying audio and video lowers to a video sequence and then an audio sequence`() {
    val sequences = composition(laid(listOf(1_010.milliseconds)), frameRate = FrameRate.of(25)).lower()

    sequences.map { it.trackTypes } shouldBe listOf(setOf(C.TRACK_TYPE_VIDEO), setOf(C.TRACK_TYPE_AUDIO))
    sequences[0].editedMediaItems.single().removeAudio shouldBe true
    sequences[1].editedMediaItems.single().removeVideo shouldBe true
  }

  // Three clips of 1.010s at 25 fps cover 25, 26 and 25 slots. The middle one is the one a lowering
  // that rounded each length on its own gets wrong, and the one that runs past what it decodes.
  @Test
  fun `each video item runs for the slots its span covers`() {
    val clips = laid(List(3) { 1_010.milliseconds })

    val video = composition(clips, frameRate = FrameRate.of(25)).lower().first()

    video.editedMediaItems.map { it.presentationDurationUs } shouldBe clips.map { slotLengthUs(it, FrameRate.of(25)) }
  }

  // The cut sits between two of the source's samples, and the item opens on the one nearer its first slot's source
  // time.
  @Test
  fun `each video item opens on the sample its first slot shows`() {
    val clips = laid(List(3) { 1_010.milliseconds })

    val video = composition(clips, frameRate = FrameRate.of(25)).lower().first()

    video.editedMediaItems.map { it.mediaItem.clippingConfiguration.startPositionUs } shouldBe
      clips.map { shownAt(it, outputSlotsOf(it.span, FrameRate.of(25)).first, FrameRate.of(25)).inWholeMicroseconds }
  }

  // A trim from a third of a frame to most of one holds no sample, so its slot shows the one nearest its start, from
  // outside the trim on either side.
  @Test
  fun `an item on a window holding no sample opens on the nearest one and closes on the sample after it`() {
    val frame = 1.seconds / 30
    listOf(frame * 0.3 to 0L, frame * 1.8 to 2L).forEach { (start, nearest) ->
      listOf(1.0, CLIP_SPEED_RANGE.start).forEach { speed ->
        val clip = clip("clip0.mp4", sourceLengthOf(20.milliseconds, speed), Duration.ZERO, start, speed = speed)

        val item =
          composition(listOf(clip), frameRate = FrameRate.of(30))
            .lower()
            .first()
            .editedMediaItems
            .single()

        item.window() shouldBe (sample(nearest).inWholeMicroseconds to sample(nearest + 1).inWholeMicroseconds)
        item.presentationDurationUs shouldBe slotLengthUs(clip, FrameRate.of(30))
      }
    }
  }

  // The source's last sample has none after it, so the item closes where the video track ends.
  @Test
  fun `an item showing the source's last sample closes where its track ends`() {
    val clip = clip(source = "clip0.mp4", length = 2_020.milliseconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .lower(clip to sourceEndingAt(2.seconds))
        .first()
        .editedMediaItems
        .single()

    item.window() shouldBe (0L to 2.seconds.inWholeMicroseconds)
  }

  // Cut 16.667ms in, a second of a 30 fps source opens within a microsecond of half way between two samples, which is
  // a tie, so the item opens on the earlier one. Its last slot ties too, so it shows the earlier one and closes on the
  // sample after it.
  @Test
  fun `an item whose cut sits inside a frame shows the nearer sample on every slot`() {
    val start = 16_667.microseconds
    val clip = clip(source = "clip0.mp4", length = 1.seconds, at = Duration.ZERO, start = start)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .lower()
        .first()
        .editedMediaItems
        .single()

    val slots = outputSlotsOf(clip.span, FrameRate.of(30))
    item.window() shouldBe
      (
        shownAt(clip, slots.first, FrameRate.of(30)).inWholeMicroseconds to
          sampleAtOrAfter(shownAt(clip, slots.last, FrameRate.of(30)) + 1.microseconds).inWholeMicroseconds
      )
    item.presentationDurationUs shouldBe slotLengthUs(clip, FrameRate.of(30))
  }

  // 1.010s from a sample at 25 fps covers 25 slots, which is less than it decodes, so it closes on the sample after the
  // last one its slots show.
  @Test
  fun `an item that decodes past its slots closes on the sample after the last one it shows`() {
    val clip = clip(source = "clip0.mp4", length = 1_010.milliseconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(25))
        .lower()
        .first()
        .editedMediaItems
        .single()

    val last = shownAt(clip, outputSlotsOf(clip.span, FrameRate.of(25)).last, FrameRate.of(25))
    item.window() shouldBe (0L to sampleAtOrAfter(last + 1.microseconds).inWholeMicroseconds)
    item.presentationDurationUs shouldBe slotLengthUs(clip, FrameRate.of(25))
  }

  @Test
  fun `each audio item carries its clip's exact window in microseconds`() {
    val clips = laid(List(3) { 1_010.milliseconds })

    val audio = composition(clips, frameRate = FrameRate.of(25)).lower().last()

    audio.editedMediaItems.map { it.window() } shouldBe
      clips.map { it.start.inWholeMicroseconds to it.end.inWholeMicroseconds }
  }

  // A 10ms span at 25 fps reaches no point half way between two slots, so it covers none. Its sound
  // still plays for the whole 10ms.
  @Test
  fun `a clip covering no slot lays an audio item and no video item`() {
    val clips = laid(listOf(1.seconds, 10.milliseconds, 1.seconds))
    check(outputSlotsOf(clips[1].span, FrameRate.of(25)).isEmpty())

    val (video, audio) = composition(clips, frameRate = FrameRate.of(25)).lower()

    video.editedMediaItems.map { it.presentationDurationUs } shouldBe
      listOf(clips[0], clips[2]).map { slotLengthUs(it, FrameRate.of(25)) }
    audio.editedMediaItems.map { it.window() } shouldBe
      clips.map { it.start.inWholeMicroseconds to it.end.inWholeMicroseconds }
  }

  // A source with no picture of its own still covers the slots its span reaches, so the sequence
  // carries a gap for them rather than dropping the clip out of the video track entirely.
  @Test
  fun `a clip with no picture of its own holds its slots with a gap in the video sequence`() {
    val video = clip(source = "clip0.mp4", length = 1.seconds, at = Duration.ZERO, start = Duration.ZERO)
    val silent = audioOnlyClip(source = "audio0.m4a", length = 1_010.milliseconds, at = 1.seconds)

    val sequence = composition(listOf(video, silent), frameRate = FrameRate.of(25)).lower().first()

    sequence.editedMediaItems.size shouldBe 2
    sequence.editedMediaItems[0].presentationDurationUs shouldBe slotLengthUs(video, FrameRate.of(25))
    sequence.editedMediaItems[1].stillGapUs() shouldBe slotLengthUs(silent, FrameRate.of(25))
  }

  // 20ms at 25 fps is half a slot, which rounds up onto slot one. The audio waits exactly as long as
  // the track asked.
  @Test
  fun `a track starting half a slot in leads its video with a whole slot and its audio exactly`() {
    val start = 20.milliseconds
    val (video, audio) =
      composition(
        laid(listOf(1.seconds), from = start),
        frameRate = FrameRate.of(25),
        trackStart = start,
      ).lower()

    video.editedMediaItems.first().stillGapUs() shouldBe
      outputSlotTime(outputSlotOf(start, FrameRate.of(25)), FrameRate.of(25)).inWholeMicroseconds
    audio.editedMediaItems.first().gapUs() shouldBe start.inWholeMicroseconds
  }

  @Test
  fun `a track starting under half a slot in leads its video with no gap at all`() {
    val start = 19.milliseconds
    val (video, audio) =
      composition(
        laid(listOf(1.seconds), from = start),
        frameRate = FrameRate.of(25),
        trackStart = start,
      ).lower()

    check(outputSlotOf(start, FrameRate.of(25)) == 0L)
    video.editedMediaItems
      .first()
      .isGap shouldBe false
    audio.editedMediaItems.first().gapUs() shouldBe start.inWholeMicroseconds
  }

  // Well inside the timeline rather than at its first slot, where a lowering that kept the exact
  // start and one that snapped it can still agree.
  @Test
  fun `a track starting between two slots leads its video with the slot it lands on`() {
    val start = 530.milliseconds
    val (video, audio) =
      composition(
        laid(listOf(1.seconds), from = start),
        frameRate = FrameRate.of(25),
        trackStart = start,
      ).lower()

    video.editedMediaItems.first().stillGapUs() shouldBe
      outputSlotTime(outputSlotOf(start, FrameRate.of(25)), FrameRate.of(25)).inWholeMicroseconds
    audio.editedMediaItems.first().gapUs() shouldBe start.inWholeMicroseconds
  }

  // A still with nothing drawn on it, where media3's own gap is an opaque black picture, stretched over the output
  // frame the way every clip is placed in it.
  @Test
  fun `a gap in the video grid is a transparent still held at the output rate`() {
    val start = 530.milliseconds
    val gap =
      composition(laid(listOf(1.seconds), from = start), frameRate = FrameRate.of(25), trackStart = start)
        .lower()
        .first()
        .editedMediaItems
        .first()
    val lead = outputSlotTime(outputSlotOf(start, FrameRate.of(25)), FrameRate.of(25))

    gap.isGap shouldBe true
    gap.mediaItem.localConfiguration?.mimeType shouldBe "image/png"
    gap.mediaItem.localConfiguration?.imageDurationMs shouldBe lead.inWholeMilliseconds
    gap.durationUs shouldBe lead.inWholeMicroseconds
    gap.frameRate shouldBe 25
    gap.removeAudio shouldBe true
    gap.effects.videoEffects shouldBe
      listOf(
        PictureSlots(0L, 0L, outputSlotOf(start, FrameRate.of(25)).toInt(), FrameRate.of(25)),
        PlacedFrame(NormalizedRect.Full, FRAME),
      )
  }

  private fun EditedMediaItem.gapUs(): Long {
    check(mediaItem.localConfiguration == null) { "expected a gap and found $mediaItem" }
    return durationUs
  }

  private fun EditedMediaItem.stillGapUs(): Long {
    check(isGap && mediaItem.localConfiguration != null) { "expected a transparent gap and found $mediaItem" }
    return durationUs
  }

  /**
   * Clips of these lengths laid end to end from [from], each cut from [TRIM_START] of its own source.
   */
  private fun laid(
    lengths: List<Duration>,
    from: Duration = Duration.ZERO,
  ): List<ResolvedClip> {
    var at = from
    return lengths.mapIndexed { index, length ->
      clip(source = "clip$index.mp4", length = length, at = at).also { at += length }
    }
  }

  /**
   * A clip whose source carries no picture of its own, the way a music file reads.
   */
  private fun audioOnlyClip(
    source: String,
    length: Duration,
    at: Duration,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.of(source),
      info =
        MediaInfo(
          duration = length,
          video = null,
          audioTracks =
            listOf(
              AudioTrackInfo(
                id = AudioTrackId(1),
                codec = trackCodecOf("mp4a"),
                sampleRate = 48_000,
                channelCount = 2,
                bitrate = null,
                language = null,
                isDefault = true,
              ),
            ),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(at, at + length),
      sourceIndex = 0,
    )
}

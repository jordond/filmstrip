package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.AlphaScale
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrack
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.chosenTracks
import dev.jordond.filmstrip.media3.internal.fill.FillCoverBlur
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3CompositionTest {
  @Test
  fun `vp9 maps to its mime type and back`() {
    VideoCodec.Vp9.toMimeType() shouldBe MimeTypes.VIDEO_VP9
    videoCodecName(MimeTypes.VIDEO_VP9) shouldBe VideoCodec.Vp9.toString()
  }

  @Test
  fun `vp8 maps to its mime type and back`() {
    VideoCodec.Vp8.toMimeType() shouldBe MimeTypes.VIDEO_VP8
    videoCodecName(MimeTypes.VIDEO_VP8) shouldBe VideoCodec.Vp8.toString()
  }

  @Test
  fun `opus maps to its mime type and back`() {
    AudioCodec.Opus.toMimeType() shouldBe MimeTypes.AUDIO_OPUS
    audioCodecName(MimeTypes.AUDIO_OPUS) shouldBe AudioCodec.Opus.toString()
  }

  @Test
  fun `a codec media3 has no encoder for is refused`() {
    listOf(AudioCodec.Alac, AudioCodec.Mp3, AudioCodec.Flac, AudioCodec.Vorbis).forEach {
      assertFailsWith<IllegalStateException> { it.toMimeType() }
    }
  }

  @Test
  fun `flattens when a clip leaves bars and not when every clip fills the frame`() {
    composition(clips = listOf(barred())).compositionVideoEffects().any { it is FillFlatten } shouldBe true
    composition().compositionVideoEffects().any { it is FillFlatten } shouldBe false
  }

  @Test
  fun `flattens after every effect outside the Composite stage`() {
    val first = AlphaScale(0.5f)
    val second = AlphaScale(0.25f)
    val effects =
      composition(clips = listOf(barred()), compositionEffects = listOf(resolvedEffect(first), resolvedEffect(second)))
        .compositionVideoEffects()

    effects.last().shouldBeInstanceOf<FillFlatten>()
    effects[effects.lastIndex - 1] shouldBe second
    effects[effects.lastIndex - 2] shouldBe first
  }

  @Test
  fun `flattens between a grade and an overlay`() {
    val grade = matrix()
    val overlay = AlphaScale(0.5f)
    val effects =
      composition(
        clips = listOf(barred()),
        compositionEffects = listOf(resolvedEffect(grade), resolvedEffect(overlay, EffectStage.Composite)),
      ).compositionVideoEffects()

    val flatten = effects.indexOfFirst { it is FillFlatten }
    effects[flatten - 1] shouldBe grade
    effects.drop(flatten + 1) shouldBe listOf(overlay)
  }

  @Test
  fun `a clip grade ends its program before the composition grade runs`() {
    val grade = resolvedEffect(matrix())
    val graded = composition(compositionEffects = listOf(grade), clips = listOf(clip(effects = listOf(grade))))
    val clip =
      graded.tracks
        .single()
        .clips
        .single()

    clip.clipVideoEffects(Fill.Solid(ArgbColor(0xFF000000)), OUTPUT).last().shouldBeInstanceOf<PlacedFrame>()
    graded.compositionVideoEffects().first().shouldBeInstanceOf<RgbMatrix>()
  }

  @Test
  fun `blurs a clip for Fill Blurred and leaves it alone for Fill Solid`() {
    barred().clipVideoEffects(Fill.Blurred(), OUTPUT).any { it is FillCoverBlur } shouldBe true
    barred().clipVideoEffects(Fill.Solid(ArgbColor(0xFFFF0000)), OUTPUT).any { it is FillCoverBlur } shouldBe false
  }

  @Test
  fun `blurs a clip exactly where its placement leaves bars`() {
    val natural = Size(1920, 1080)

    listOf(natural, Size(480, 270)).forEach { output ->
      listOf(Size(19200, 10805), Size(19200, 10806), Size(1918, 1080), Size(1440, 1080)).forEach { size ->
        val placement = placementOf(size, listOf(emptyList()), natural)
        clip(size = size, placement = placement)
          .clipVideoEffects(Fill.Blurred(), output)
          .any { it is FillCoverBlur } shouldBe placement.leavesBars
      }
    }
  }

  @Test
  fun `runs no cover blur for a canvas that fills the frame`() {
    val output = Size(1920, 1080)
    val size = Size(1600, 1600)
    val pan = KenBurns(NormalizedRect.Full, NormalizedRect(0f, 0f, 0.5f, 0.5f))
    val placement = placementOf(size, listOf(listOf(Crop(AspectRatio(16, 9), Fit.Contain), pan)), output)

    placement.leavesBars shouldBe true
    clip(size = size, placement = placement, canvasEffectIndices = listOf(-1))
      .clipVideoEffects(Fill.Blurred(), output)
      .any { it is FillCoverBlur } shouldBe false
  }

  @Test
  fun `every frame is scaled by what the curve holds there`() {
    val fade = fadeOut()

    fade.applyTo(ShortArray(FRAMES_PER_SECOND) { SAMPLE }).toList() shouldBe
      (0 until FRAMES_PER_SECOND).map { frame ->
        (SAMPLE * fade.gainAt((frame * FRAME_MILLIS).milliseconds)).toInt().toShort()
      }
  }

  @Test
  fun `a held level scales every frame by the one factor`() {
    val held = ResolvedGain.constant(0.4f, Duration.ZERO, 1.seconds)

    held.applyTo(ShortArray(FRAMES_PER_SECOND) { SAMPLE }).toSet() shouldBe setOf((SAMPLE * 0.4f).toInt().toShort())
  }

  @Test
  fun `a gain above one holds a hot sample at full scale`() {
    val boost = ResolvedGain(listOf(GainSegment(Duration.ZERO, 1.seconds, 2f, 1f)))

    boost.applyTo(shortArrayOf(SAMPLE)).single() shouldBe Short.MAX_VALUE
    boost.applyTo(shortArrayOf((-SAMPLE).toShort())).single() shouldBe Short.MIN_VALUE
  }

  @Test
  fun `a held boost and a ramp passing the same factor land on the same sample`() {
    val held = ResolvedGain.constant(1.5f, Duration.ZERO, 1.seconds)
    val ramp = ResolvedGain(listOf(GainSegment(Duration.ZERO, 1.seconds, 1f, 2f)))
    val middle = FRAMES_PER_SECOND / 2
    ramp.gainAt((middle * FRAME_MILLIS).milliseconds) shouldBe 1.5f

    listOf(SAMPLE, QUIET_SAMPLE).forEach { sample ->
      val samples = ShortArray(FRAMES_PER_SECOND) { sample }
      ramp.applyTo(samples)[middle] shouldBe held.applyTo(samples)[middle]
    }
    held.applyTo(shortArrayOf(QUIET_SAMPLE)).single() shouldBe (QUIET_SAMPLE * 1.5f).toInt().toShort()
  }

  @Test
  fun `a unity gain with nothing to mix runs through nothing`() {
    audioProcessors(ResolvedGain.constant(1f, Duration.ZERO, 1.seconds), mixes = false).shouldBeEmpty()
  }

  @Test
  fun `a standing graph carries its level processor at unity too`() {
    audioProcessors(ResolvedGain.constant(1f, Duration.ZERO, 1.seconds), mixes = false, liveGain = true)
      .single()
      .shouldBeInstanceOf<ClipGainProcessor>()
  }

  private fun fadeOut(): ResolvedGain = ResolvedGain(listOf(GainSegment(Duration.ZERO, 1.seconds, 1f, 0f)))

  private fun ResolvedGain.applyTo(samples: ShortArray): ShortArray {
    val processor = ClipGainProcessor(this)
    processor.configure(AudioProcessor.AudioFormat(FRAMES_PER_SECOND, 1, C.ENCODING_PCM_16BIT))
    processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

    val input = ByteBuffer.allocateDirect(samples.size * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
    samples.forEach { input.putShort(it) }
    input.flip()
    processor.queueInput(input)

    val output = processor.output.asShortBuffer()
    return ShortArray(output.remaining()) { output.get(it) }
  }

  @Test
  fun `a looping track lays one item per pass and never asks media3 to repeat`() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
    try {
      val laid = List(4) { clip() }
      val sequence =
        composition(
          clips = laid,
          looping = true,
          trackStart = 700.milliseconds,
          content = TrackContent.Video,
        ).toMedia3OnDeviceRoute(Media3ClipReads.None)
          .sequences
          .single()

      sequence.isLooping shouldBe false
      sequence.editedMediaItems.size shouldBe laid.size + 1
      sequence.editedMediaItems
        .first()
        .isGap shouldBe true
      val gapEffects =
        sequence.editedMediaItems
          .first()
          .effects.videoEffects
      gapEffects.first().toString() shouldBe "PictureSlots(startUs=0, firstSlot=0, slots=21, rate=30 fps)"
      gapEffects.drop(1) shouldBe listOf(PlacedFrame(NormalizedRect.Full, OUTPUT))
      sequence.editedMediaItems.drop(1).forEach { it.isGap shouldBe false }
    } finally {
      unmockkAll()
    }
  }

  @Test
  fun `a looping track that starts at zero still lays one item per pass`() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    try {
      val laid = List(4) { clip() }
      val sequence =
        composition(
          clips = laid,
          looping = true,
          trackStart = Duration.ZERO,
          content = TrackContent.Video,
        ).toMedia3OnDeviceRoute(Media3ClipReads.None)
          .sequences
          .single()

      sequence.isLooping shouldBe false
      sequence.editedMediaItems.size shouldBe laid.size
      sequence.editedMediaItems.forEach { it.mediaItem.localConfiguration shouldNotBe null }
    } finally {
      unmockkAll()
    }
  }

  @Test
  fun `every item names the one kind of track its sequence reads`() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    try {
      ExportPath.entries.forEach { path ->
        val composition =
          composition(clips = listOf(clip(audioTracks = listOf(AUDIO))), path = path)
            .toMedia3OnDeviceRoute(Media3ClipReads.None)

        composition.sequences.associate { sequence ->
          sequence.trackTypes.toSet() to
            sequence.editedMediaItems.map { it.mediaItem.chosenTracks?.lone }
        } shouldBe
          mapOf(
            setOf(C.TRACK_TYPE_VIDEO) to listOf(LoneTrack.Video),
            setOf(C.TRACK_TYPE_AUDIO) to listOf(LoneTrack.Audio),
          )
      }
    } finally {
      unmockkAll()
    }
  }

  private fun matrix(): RgbMatrix =
    RgbMatrix { _, _ -> floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f) }

  private fun composition(
    fill: Fill = Fill.Black,
    compositionEffects: List<ResolvedEffect> = emptyList(),
    clips: List<ResolvedClip> = listOf(clip()),
    hdrTransfer: HdrTransfer? = null,
    looping: Boolean = false,
    trackStart: Duration = Duration.ZERO,
    content: TrackContent = TrackContent.AudioAndVideo,
    path: ExportPath = ExportPath.Transcode,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = content,
            looping = looping,
            start = trackStart,
            clips = clips,
            layer = null,
          ),
        ),
      compositionEffects = compositionEffects,
      output =
        OutputFormat(
          size = Size(320, 180),
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(320, 180),
      fill = fill,
      duration = 1.seconds,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = hdrTransfer,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  private fun barred(): ResolvedClip =
    clip(size = PORTRAIT, placement = placementOf(PORTRAIT, listOf(emptyList()), OUTPUT))

  private fun clip(
    size: Size = Size(640, 360),
    effects: List<ResolvedEffect> = emptyList(),
    placement: ClipPlacement = ClipPlacement.Filling,
    canvasEffectIndices: List<Int> = emptyList(),
    audioTracks: List<AudioTrackInfo> = emptyList(),
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath("clip.mp4"),
      info =
        MediaInfo(
          duration = 1.seconds,
          video =
            VideoTrackInfo(
              codedSize = size,
              displaySize = size,
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = FrameRate.of(30),
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks = audioTracks,
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = 1.seconds,
      effects = effects,
      gain = ResolvedGain.constant(1f, Duration.ZERO, 1.seconds),
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, 1.seconds),
      sourceIndex = 0,
      lane = 0,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
    )

  private fun resolvedEffect(
    effect: Effect,
    stage: EffectStage = EffectStage.Color,
  ): ResolvedEffect = ResolvedEffect(EffectId("test"), PlatformEffect(effect), stage)
}

private val OUTPUT = Size(320, 180)
private val PORTRAIT = Size(360, 640)
private val AUDIO = AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, null, true)

private const val QUIET_SAMPLE: Short = 1_001
private const val FRAMES_PER_SECOND = 8
private const val FRAME_MILLIS = 125L

private const val SAMPLE: Short = 20_000

package dev.jordond.filmstrip.testing

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportEstimate
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.PlannedEffect
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Makes the [ExportPlan] of a ten second 1080p transcode to H.264 and AAC, with no effects.
 *
 * A plan otherwise comes only from a real `plan` call, which needs a backend. This one stands in for it wherever a
 * test hands a plan to its subject or to [FakeFilmstrip].
 *
 * @param composition The edit the plan was made for.
 * @param spec The output that was asked for.
 * @param path How the export would run.
 * @param output The format the export would write.
 * @param effectOrder The effects in the order they would run.
 * @param estimate What the export is expected to cost, which by default knows only whether [path] is a copy.
 * @param parity How closely a preview matches the export.
 * @param duration How long the output plays for.
 * @param copyBlockedBy What kept the export off the copy path.
 * @param inertNotices The effects that would change nothing.
 * @return The plan.
 */
public fun testExportPlan(
  composition: Composition = Composition(emptyList()),
  spec: ExportSpec = ExportSpec(),
  path: ExportPath = ExportPath.Transcode,
  output: OutputFormat = testOutputFormat(),
  effectOrder: List<PlannedEffect> = emptyList(),
  estimate: ExportEstimate = testExportEstimate(isCopy = path == ExportPath.Copy),
  parity: EffectParity = EffectParity.Exact,
  duration: Duration = 10.seconds,
  copyBlockedBy: List<CopyBlocker> = emptyList(),
  inertNotices: List<InertNotice> = emptyList(),
): ExportPlan =
  ExportPlan(
    path = path,
    output = output,
    effectOrder = effectOrder,
    estimate = estimate,
    parity = parity,
    duration = duration,
    copyBlockedBy = copyBlockedBy,
    inertNotices = inertNotices,
    composition = composition,
    spec = spec,
    droppedEffects = emptyList(),
  )

/**
 * Makes a 1080p, 30 frames per second, H.264 and stereo AAC output format, written in MP4.
 *
 * @param size The size of the written frame.
 * @param videoCodec The video codec the export resolved to.
 * @param audioCodec The audio codec the export resolved to.
 * @param bitrate The video bitrate, or null when the encoder picks.
 * @param frameRate Frames per second.
 * @param audioFormat The written audio's rate and channels, or null when no audio is written.
 * @param keyFrameSpacing Frames between key frames, or null when the encoder picks.
 * @param audioBitrate The audio bitrate, or null on a copy or for a codec that takes none.
 * @param container The file format written.
 * @return The format.
 */
public fun testOutputFormat(
  size: Size = Size(1920, 1080),
  videoCodec: VideoCodec = VideoCodec.H264,
  audioCodec: AudioCodec = AudioCodec.Aac,
  bitrate: Bitrate? = Bitrate.mbps(8),
  frameRate: FrameRate = FrameRate.of(30),
  audioFormat: AudioFormat? = testAudioFormat(),
  keyFrameSpacing: Int? = null,
  audioBitrate: Bitrate? = Bitrate.kbps(192),
  container: Container = Container.Mp4,
): OutputFormat =
  OutputFormat(size, videoCodec, audioCodec, bitrate, frameRate, audioFormat, keyFrameSpacing, audioBitrate, container)

/**
 * Makes the verdict of a device that runs [plan] as asked.
 *
 * @param plan The plan the verdict carries.
 * @return The verdict.
 */
public fun testCapableVerdict(plan: ExportPlan = testExportPlan()): Verdict.Capable = Verdict.Capable(plan)

/**
 * Makes the verdict of a device that runs [plan] after changing something, by default a 4K request clamped to 1080p.
 *
 * @param plan The plan the verdict carries.
 * @param adjustments What the device changed, which may not be empty.
 * @return The verdict.
 */
public fun testDegradedVerdict(
  plan: ExportPlan = testExportPlan(),
  adjustments: List<Adjustment> = listOf(testAdjustment()),
): Verdict.Degraded = Verdict.Degraded(plan, adjustments)

/**
 * Makes the verdict of a device that cannot run the edit, by default because 4K is past its encoder.
 *
 * @param reasons Why the device cannot run it.
 * @param withoutUnsupported The verdict with the unsupported effects left out, or null when leaving them out does not
 * help.
 * @return The verdict.
 */
public fun testIncapableVerdict(
  reasons: List<FilmstripError> =
    listOf(
      FilmstripError.UnsupportedResolution(
        requested = Size(3840, 2160),
        max = Size(1920, 1080),
        message = "3840x2160 is larger than the 1920x1080 this encoder accepts.",
      ),
    ),
  withoutUnsupported: Verdict.Degraded? = null,
): Verdict.Incapable = Verdict.Incapable(reasons, withoutUnsupported)

/**
 * Makes an [Adjustment], by default a 4K request clamped to 1080p.
 *
 * @param kind What was changed.
 * @param requested What was asked for.
 * @param resolved What the device does instead.
 * @param message A description of the change for a person to read.
 * @return The adjustment.
 */
public fun testAdjustment(
  kind: AdjustmentKind = AdjustmentKind.ResolutionClamped,
  requested: String = "3840x2160",
  resolved: String = "1920x1080",
  message: String = "The output was clamped to 1920x1080, the largest size this encoder accepts.",
): Adjustment = Adjustment(kind, requested, resolved, message)

/**
 * Makes the [DeviceCapabilities] of a device with one H.264 encoder and one AAC encoder, and no HDR encoding.
 *
 * @param video The video encoders the device has.
 * @param audio The audio encoders the device has.
 * @param supportsHdrEncoding Whether the device can encode HDR.
 * @param concurrentSessionBudget How many encode sessions run at once, or null when the device does not say.
 * @return The capabilities.
 */
public fun testDeviceCapabilities(
  video: List<VideoEncoderCapability> = listOf(testVideoEncoder()),
  audio: List<AudioEncoderCapability> =
    listOf(testAudioEncoder()),
  supportsHdrEncoding: Boolean = false,
  concurrentSessionBudget: Int? = null,
): DeviceCapabilities = DeviceCapabilities(video, audio, supportsHdrEncoding, concurrentSessionBudget)

/**
 * Makes a hardware H.264 encoder that accepts up to 4K at 60 frames per second.
 *
 * @param codec The codec the encoder writes.
 * @param encoderName The platform's name for the encoder, or null when it has none.
 * @param maxSize The largest frame the encoder accepts.
 * @param maxFrameRate The highest frame rate the encoder accepts, or null when it does not say.
 * @param maxBitrate The highest bitrate the encoder accepts, or null when it does not say.
 * @param isHardwareAccelerated Whether the encoder runs on hardware, or null when the platform does not say.
 * @param sizeAlignment What a frame's width and height must be a multiple of.
 * @param minSize The smallest frame the encoder accepts.
 * @return The encoder.
 */
public fun testVideoEncoder(
  codec: VideoCodec = VideoCodec.H264,
  encoderName: String? = null,
  maxSize: Size = Size(3840, 2160),
  maxFrameRate: Int? = 60,
  maxBitrate: Bitrate? = null,
  isHardwareAccelerated: Boolean? = true,
  sizeAlignment: Int = 2,
  minSize: Size = Size(sizeAlignment, sizeAlignment),
): VideoEncoderCapability =
  VideoEncoderCapability(
    codec = codec,
    encoderName = encoderName,
    maxSize = maxSize,
    minSize = minSize,
    maxFrameRate = maxFrameRate,
    maxBitrate = maxBitrate,
    isHardwareAccelerated = isHardwareAccelerated,
    sizeAlignment = sizeAlignment,
  )

/**
 * Makes an [ExportStatus.Progress] for an export halfway through a ten second edit.
 *
 * @param fraction Completion in `0f..1f`.
 * @param position Media time processed so far, or null when the backend cannot report it.
 * @param estimatedRemaining Wall-clock estimate of the time left, or null when there is none yet.
 * @return The status.
 */
public fun testExportProgress(
  fraction: Float = 0.5f,
  position: Duration? = 5.seconds,
  estimatedRemaining: Duration? = null,
): ExportStatus.Progress = ExportStatus.Progress(fraction, position, estimatedRemaining)

/**
 * Makes an [ExportStatus.Success] for an export that wrote the default media to the default output.
 *
 * @param output Where the file was written.
 * @param info What the written file turned out to be.
 * @param adjustments What filmstrip changed to make the export possible.
 * @return The status.
 */
public fun testExportSuccess(
  output: MediaOutput = testMediaOutput(),
  info: MediaInfo = testMediaInfo(),
  adjustments: List<Adjustment> = emptyList(),
): ExportStatus.Success = ExportStatus.Success(output, info, adjustments)

/**
 * Makes an [ExportEstimate] that knows nothing but whether the export is a copy.
 *
 * @param outputSizeBytesMin The smallest the output is expected to be, or null when it cannot be told.
 * @param outputSizeBytesMax The largest the output is expected to be, or null when it cannot be told.
 * @param approximateDuration Roughly how long the export takes in wall-clock time, or null when it cannot be told.
 * @param isCopy Whether nothing is re-encoded.
 * @return The estimate.
 */
public fun testExportEstimate(
  outputSizeBytesMin: Long? = null,
  outputSizeBytesMax: Long? = null,
  approximateDuration: Duration? = null,
  isCopy: Boolean = false,
): ExportEstimate = ExportEstimate(outputSizeBytesMin, outputSizeBytesMax, approximateDuration, isCopy)

/**
 * Makes a [PlannedEffect] for [spec] that runs in the colour stage and previews exactly.
 *
 * @param spec The effect that was asked for.
 * @param stage The stage of the pipeline it runs in.
 * @param parity How closely the preview matches the export.
 * @param note What the divergence is, or null when [parity] is exact.
 * @return The planned effect.
 */
public fun testPlannedEffect(
  spec: EffectSpec,
  stage: EffectStage = EffectStage.Color,
  parity: EffectParity = EffectParity.Exact,
  note: ParityNote? = null,
): PlannedEffect = PlannedEffect(spec, stage, parity, note)

/**
 * Makes an [InertNotice] for an effect that leaves every frame as it was.
 *
 * @param subject What was left out, an effect id or `fill`, `fadeIn` or `fadeOut`.
 * @param reason Why it renders nothing.
 * @param message A description naming where in the edit it sits.
 * @return The notice.
 */
public fun testInertNotice(
  subject: String = "brightness",
  reason: InertReason = InertReason.NoChangeToFrame,
  message: String = "brightness on clip 0 of track 0 leaves every frame as it was.",
): InertNotice = InertNotice(subject, reason, message)

/**
 * Makes a 48 kHz stereo [AudioFormat].
 *
 * @param sampleRate Samples per second.
 * @param channelCount How many audio channels.
 * @return The format.
 */
public fun testAudioFormat(
  sampleRate: Int = 48_000,
  channelCount: Int = 2,
): AudioFormat = AudioFormat(sampleRate, channelCount)

/**
 * Makes a [FidelityNote] saying the preview frames the output only roughly.
 *
 * @param property The characteristic of the output the note is about.
 * @param fidelity How much the preview says about it.
 * @param message Why, for a person to read.
 * @return The note.
 */
public fun testFidelityNote(
  property: OutputProperty = OutputProperty.Framing,
  fidelity: PreviewFidelity = PreviewFidelity.Approximate,
  message: String = "The preview frames the output at its own size.",
): FidelityNote = FidelityNote(property, fidelity, message)

/**
 * Makes a [ParityNote] saying an effect previews only roughly.
 *
 * @param specId The id of the effect the note is about.
 * @param parity The effect's parity.
 * @param message What the divergence is, for a person to read.
 * @return The note.
 */
public fun testParityNote(
  specId: EffectId = EffectId("brightness"),
  parity: EffectParity = EffectParity.Approximate,
  message: String = "The preview rounds the effect differently.",
): ParityNote = ParityNote(specId, parity, message)

/**
 * Makes an AAC encoder that takes 44.1 and 48 kHz in stereo.
 *
 * @param codec The codec the encoder writes.
 * @param sampleRates The sample rates it accepts, in hertz.
 * @param maxChannelCount The most channels it accepts.
 * @return The encoder.
 */
public fun testAudioEncoder(
  codec: AudioCodec = AudioCodec.Aac,
  sampleRates: List<Int> = listOf(44_100, 48_000),
  maxChannelCount: Int = 2,
): AudioEncoderCapability = AudioEncoderCapability(codec, sampleRates, maxChannelCount)

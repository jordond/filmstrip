package dev.jordond.filmstrip

import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.still.StillFormat
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Pins the text each member of an open set prints, in declaration order, so messages and adjustment strings keep the
 * names they had as enum entries.
 */
class OpenSetNamesTest {
  @Test
  fun `track contents print their entry names`() {
    TrackContent.entries.map { it.toString() } shouldBe listOf("Audio", "Video", "AudioAndVideo")
  }

  @Test
  fun `video codecs print their entry names`() {
    VideoCodec.entries.map { it.toString() } shouldBe
      listOf("Auto", "MatchSource", "H264", "Hevc", "Vp9", "Vp8", "Av1")
  }

  @Test
  fun `audio codecs print their entry names`() {
    AudioCodec.entries.map { it.toString() } shouldBe
      listOf("Auto", "Aac", "Alac", "Opus", "Mp3", "Flac", "Vorbis", "None")
  }

  @Test
  fun `codec kinds print their entry names`() {
    CodecKind.entries.map { it.toString() } shouldBe
      listOf("H264", "Hevc", "Vp8", "Vp9", "Av1", "Aac", "Opus", "Vorbis", "Flac", "Mp3", "Pcm", "Other")
  }

  @Test
  fun `colour spaces print their entry names`() {
    ColorSpace.entries.map { it.toString() } shouldBe listOf("Bt601", "Bt709", "Bt2020", "Unknown")
  }

  @Test
  fun `format hints print their entry names`() {
    FormatHint.entries.map { it.toString() } shouldBe listOf("Mp4", "Mov", "M4a", "ThreeGp")
  }

  @Test
  fun `still formats print their entry names`() {
    StillFormat.entries.map { it.toString() } shouldBe listOf("Png", "Jpeg", "Webp")
  }

  @Test
  fun `render apis print their entry names`() {
    RenderApi.entries.map { it.toString() } shouldBe
      listOf("OpenGlEs", "Metal", "CoreImage", "Software", "WebGl", "FilterGraph")
  }

  @Test
  fun `render features print their entry names`() {
    RenderFeature.entries.map { it.toString() } shouldBe
      listOf("HdrToneMapping", "YuvSampling", "ExternalTexture", "MultipassRender", "TextRendering")
  }

  @Test
  fun `player features print their entry names`() {
    PlayerFeature.entries.map { it.toString() } shouldBe
      listOf("LiveParameterRedraw", "HdrPreview", "FrameStepping", "Shuttle", "FrameReadback", "AudioMonitoring")
  }

  @Test
  fun `output propertys print their entry names`() {
    OutputProperty.entries.map { it.toString() } shouldBe
      listOf(
        "Framing",
        "Timing",
        "OverlayPlacement",
        "TextLayout",
        "Color",
        "Sharpness",
        "TextAntialiasing",
        "EncoderArtifacts",
        "HdrAppearance",
        "Smoothness",
        "AudioContinuity",
      )
  }

  @Test
  fun `degradation reasons print their entry names`() {
    DegradationReason.entries.map { it.toString() } shouldBe
      listOf(
        "PrecisionReduced",
        "ApproximateAlgorithm",
        "ResolutionClamped",
        "ColorSpaceConverted",
        "SoftwareFallback",
        "RealtimeApproximation",
        "AlphaDiscarded",
      )
  }

  @Test
  fun `inert reasons print their entry names`() {
    InertReason.entries.map { it.toString() } shouldBe
      listOf("NoChangeToFrame", "NeverVisible", "NoStreamToApplyTo", "NoChangeToAudio")
  }

  @Test
  fun `adjustment kinds print their entry names`() {
    AdjustmentKind.entries.map { it.toString() } shouldBe
      listOf(
        "CodecFallback",
        "ResolutionClamped",
        "BitrateClamped",
        "FrameRateClamped",
        "HdrToneMapped",
        "EffectApproximated",
        "EffectDropped",
        "AudioDropped",
        "SoftwareFallback",
        "ColorSpaceChanged",
        "KeyFrameIntervalClamped",
      )
  }

  @Test
  fun `copy blockers print their entry names`() {
    CopyBlocker.entries.map { it.toString() } shouldBe
      listOf(
        "MultipleTracks",
        "MultipleClips",
        "CompositionHasEffects",
        "TrackHasEffects",
        "ClipHasEffects",
        "CompositionHasAudioEffects",
        "TrackHasAudioEffects",
        "ClipHasAudioEffects",
        "FrameRateSet",
        "VideoCodecNamed",
        "AudioCodecNamed",
        "HeightSet",
        "BitrateSet",
        "FrameResized",
        "AudioSpecChanged",
        "TrackStartsLate",
        "TrackDropsAStream",
        "ClipGainChanged",
        "TrackGainChanged",
        "CompositionGainChanged",
        "ClipSpeedChanged",
        "TrimNotOnSyncSample",
        "SourceUntimed",
        "MuxerRefusesSource",
        "NonSquarePixels",
        "SourceCodecUnnameable",
        "BackendCannotCopy",
        "GradeMustToneMap",
      )
  }

  @Test
  fun `export paths print their entry names`() {
    ExportPath.entries.map { it.toString() } shouldBe
      listOf("Copy", "TrimOptimized", "Transcode")
  }

  @Test
  fun `overlay bake reasons print their entry names`() {
    FilmstripError.OverlayBakeFailed.Reason.entries
      .map { it.toString() } shouldBe
      listOf("NotInComposition", "LeftComposition", "NotDrawn", "Unknown")
  }
}

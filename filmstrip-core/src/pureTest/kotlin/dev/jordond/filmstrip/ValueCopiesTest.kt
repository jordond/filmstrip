package dev.jordond.filmstrip

import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillSpec
import dev.jordond.filmstrip.style.FontWeight
import dev.jordond.filmstrip.style.TextAlignment
import dev.jordond.filmstrip.style.TextStyle
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ValueCopiesTest {
  private val source = MediaSource.ofPath("/fixtures/a.mp4")
  private val otherSource = MediaSource.ofPath("/fixtures/b.mp4")
  private val effects = listOf<EffectSpec>(Effect("test.a"))
  private val otherEffects = listOf<EffectSpec>(Effect("test.b"))
  private val audioEffects = listOf<AudioEffectSpec>(AudioEffect("test.a"))
  private val otherAudioEffects = listOf<AudioEffectSpec>(AudioEffect("test.b"))

  private val clip =
    Clip(
      source,
      TimeRange.of(1.seconds, 3.seconds),
      effects,
      AudioLevel.Volume(0.5f),
      200.milliseconds,
      100.milliseconds,
      300.milliseconds,
      ClipSpeed.Constant(0.7),
      AudioTrackId(2),
      audioEffects,
    )

  private val track =
    Track(
      listOf(clip),
      TrackContent.Audio,
      effects,
      AudioLevel.Volume(0.25f),
      2.seconds,
      true,
      400.milliseconds,
      500.milliseconds,
      audioEffects,
    )

  private val composition =
    Composition(
      listOf(track),
      effects,
      AudioSpec.Mute,
      Fill.White,
      audioEffects,
      OutputFrame.Fixed(Size(640, 480)),
    )

  private val textStyle =
    TextStyle(0.1f, "Serif", FontWeight.Bold, ArgbColor(0xFF00FF00), ArgbColor(0x80000000), TextAlignment.Start, 0.5f)

  private val stillSpec = StillSpec(StillFormat.Png, 50, 480)

  private val playerConfig = PlayerConfig(PreviewQualityPolicy.CapHeight(360), ExportSpec(heightPx = 720))

  private val request = SetCompositionRequest(composition, 1.seconds, true)

  @Test
  fun clipCopiesChangeOneFieldEach() {
    val c = clip
    copiesOf(
      c,
      c.withSource(otherSource) to
        Clip(
          otherSource,
          c.trim,
          c.effects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withTrim(null) to
        Clip(
          c.source,
          null,
          c.effects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withEffects(otherEffects) to
        Clip(
          c.source,
          c.trim,
          otherEffects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withAudio(AudioLevel.Mute) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          AudioLevel.Mute,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withSnapWithin(1.seconds) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          c.audio,
          1.seconds,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withFadeIn(1.seconds) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          c.audio,
          c.snapWithin,
          1.seconds,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withFadeOut(1.seconds) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          1.seconds,
          c.speed,
          c.audioTrack,
          c.audioEffects,
        ),
      c.withSpeed(1.5) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          ClipSpeed.Constant(1.5),
          c.audioTrack,
          c.audioEffects,
        ),
      c.withAudioTrack(null) to
        Clip(c.source, c.trim, c.effects, c.audio, c.snapWithin, c.fadeIn, c.fadeOut, c.speed, null, c.audioEffects),
      c.withAudioEffects(otherAudioEffects) to
        Clip(
          c.source,
          c.trim,
          c.effects,
          c.audio,
          c.snapWithin,
          c.fadeIn,
          c.fadeOut,
          c.speed,
          c.audioTrack,
          otherAudioEffects,
        ),
    )
  }

  @Test
  fun trackCopiesChangeOneFieldEach() {
    val t = track
    val clips = listOf(clip.withSource(otherSource))
    copiesOf(
      t,
      t.withClips(clips) to
        Track(clips, t.content, t.effects, t.audio, t.start, t.looping, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withContent(TrackContent.Video) to
        Track(t.clips, TrackContent.Video, t.effects, t.audio, t.start, t.looping, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withEffects(otherEffects) to
        Track(t.clips, t.content, otherEffects, t.audio, t.start, t.looping, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withAudio(AudioLevel.Mute) to
        Track(t.clips, t.content, t.effects, AudioLevel.Mute, t.start, t.looping, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withStart(5.seconds) to
        Track(t.clips, t.content, t.effects, t.audio, 5.seconds, t.looping, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withLooping(false) to
        Track(t.clips, t.content, t.effects, t.audio, t.start, false, t.fadeIn, t.fadeOut, t.audioEffects),
      t.withFadeIn(1.seconds) to
        Track(t.clips, t.content, t.effects, t.audio, t.start, t.looping, 1.seconds, t.fadeOut, t.audioEffects),
      t.withFadeOut(1.seconds) to
        Track(t.clips, t.content, t.effects, t.audio, t.start, t.looping, t.fadeIn, 1.seconds, t.audioEffects),
      t.withAudioEffects(otherAudioEffects) to
        Track(t.clips, t.content, t.effects, t.audio, t.start, t.looping, t.fadeIn, t.fadeOut, otherAudioEffects),
    )
  }

  @Test
  fun compositionCopiesChangeOneFieldEach() {
    val c = composition
    val tracks = listOf(track.withStart(9.seconds))
    val clips = listOf(clip.withSource(otherSource))
    val frame = OutputFrame.Fixed(Size(320, 240))
    copiesOf(
      c,
      c.withClips(clips) to
        Composition(listOf(track.withClips(clips)), c.effects, c.audio, c.fill, c.audioEffects, c.frame),
      c.withTracks(tracks) to Composition(tracks, c.effects, c.audio, c.fill, c.audioEffects, c.frame),
      c.withEffects(otherEffects) to Composition(c.tracks, otherEffects, c.audio, c.fill, c.audioEffects, c.frame),
      c.withAudio(AudioSpec.Remove) to
        Composition(c.tracks, c.effects, AudioSpec.Remove, c.fill, c.audioEffects, c.frame),
      c.withFill(Fill.Black) to Composition(c.tracks, c.effects, c.audio, Fill.Black, c.audioEffects, c.frame),
      c.withAudioEffects(otherAudioEffects) to
        Composition(c.tracks, c.effects, c.audio, c.fill, otherAudioEffects, c.frame),
      c.withFrame(frame) to Composition(c.tracks, c.effects, c.audio, c.fill, c.audioEffects, frame),
    )
  }

  @Test
  fun textStyleCopiesChangeOneFieldEach() {
    val s = textStyle
    copiesOf(
      s,
      s.withFontSize(0.2f) to
        TextStyle(0.2f, s.resolvedFontFamily, s.weight, s.color, s.backgroundColor, s.alignment, s.maxWidth),
      s.withResolvedFontFamily(null) to
        TextStyle(s.fontSize, null, s.weight, s.color, s.backgroundColor, s.alignment, s.maxWidth),
      s.withWeight(FontWeight.Medium) to
        TextStyle(
          s.fontSize,
          s.resolvedFontFamily,
          FontWeight.Medium,
          s.color,
          s.backgroundColor,
          s.alignment,
          s.maxWidth,
        ),
      s.withColor(ArgbColor(0)) to
        TextStyle(s.fontSize, s.resolvedFontFamily, s.weight, ArgbColor(0), s.backgroundColor, s.alignment, s.maxWidth),
      s.withBackgroundColor(null) to
        TextStyle(s.fontSize, s.resolvedFontFamily, s.weight, s.color, null, s.alignment, s.maxWidth),
      s.withAlignment(TextAlignment.End) to
        TextStyle(
          s.fontSize,
          s.resolvedFontFamily,
          s.weight,
          s.color,
          s.backgroundColor,
          TextAlignment.End,
          s.maxWidth,
        ),
      s.withMaxWidth(0.8f) to
        TextStyle(s.fontSize, s.resolvedFontFamily, s.weight, s.color, s.backgroundColor, s.alignment, 0.8f),
    )
  }

  @Test
  fun stillSpecCopiesChangeOneFieldEach() {
    val s = stillSpec
    copiesOf(
      s,
      s.withFormat(StillFormat.Jpeg) to StillSpec(StillFormat.Jpeg, s.quality, s.heightPx),
      s.withQuality(70) to StillSpec(s.format, 70, s.heightPx),
      s.withHeightPx(null) to StillSpec(s.format, s.quality, null),
    )
  }

  @Test
  fun playerConfigCopiesChangeOneFieldEach() {
    val c = playerConfig
    copiesOf(
      c,
      c.withQualityPolicy(PreviewQualityPolicy.Full) to PlayerConfig(PreviewQualityPolicy.Full, c.exportSpec),
      c.withExportSpec(ExportSpec.Share) to PlayerConfig(c.qualityPolicy, ExportSpec.Share),
    )
  }

  @Test
  fun setCompositionRequestCopiesChangeOneFieldEach() {
    val r = request
    val other = composition.withFill(Fill.Black)
    copiesOf(
      r,
      r.withComposition(other) to SetCompositionRequest(other, r.startAt, r.playWhenReady),
      r.withStartAt(null) to SetCompositionRequest(r.composition, null, r.playWhenReady),
      r.withPlayWhenReady(false) to SetCompositionRequest(r.composition, r.startAt, false),
    )
  }

  private class Effect(
    name: String,
  ) : EffectSpec {
    override val id: EffectId = EffectId(name)
  }

  private class AudioEffect(
    name: String,
  ) : AudioEffectSpec {
    override val id: EffectId = EffectId(name)
  }
}

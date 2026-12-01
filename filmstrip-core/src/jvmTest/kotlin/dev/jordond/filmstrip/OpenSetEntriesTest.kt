package dev.jordond.filmstrip

import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.AudioCodecArm
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.codec.VideoCodecArm
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TrackContentArm
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.CodecKindArm
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.FormatHintArm
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillFormatArm
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Holds each open object set's `entries` to the objects it declares, so a member added without its `entries` line
 * fails here. Where the set has a view, each member's `arm()` is the view's object of the same name and the arms
 * cover the view.
 */
class OpenSetEntriesTest {
  @Test
  fun `track content entries list every member, each with its own arm`() {
    check(TrackContent.entries, declared<TrackContent>())
    arms(TrackContent.entries, TrackContent.entries.map { it.arm() }, declared<TrackContentArm>())
  }

  @Test
  fun `video codec entries list every member, each with its own arm`() {
    check(VideoCodec.entries, declared<VideoCodec>())
    arms(VideoCodec.entries, VideoCodec.entries.map { it.arm() }, declared<VideoCodecArm>())
  }

  @Test
  fun `audio codec entries list every member, each with its own arm`() {
    check(AudioCodec.entries, declared<AudioCodec>())
    arms(AudioCodec.entries, AudioCodec.entries.map { it.arm() }, declared<AudioCodecArm>())
  }

  @Test
  fun `codec kind entries list every member, each with its own arm`() {
    check(CodecKind.entries, declared<CodecKind>())
    arms(CodecKind.entries, CodecKind.entries.map { it.arm() }, declared<CodecKindArm>())
  }

  @Test
  fun `colour space entries list every member`() {
    check(ColorSpace.entries, declared<ColorSpace>())
  }

  @Test
  fun `format hint entries list every member, each with its own arm`() {
    check(FormatHint.entries, declared<FormatHint>())
    arms(FormatHint.entries, FormatHint.entries.map { it.arm() }, declared<FormatHintArm>())
  }

  @Test
  fun `still format entries list every member, each with its own arm`() {
    check(StillFormat.entries, declared<StillFormat>())
    arms(StillFormat.entries, StillFormat.entries.map { it.arm() }, declared<StillFormatArm>())
  }

  @Test
  fun `render api entries list every member but the hidden arm`() {
    check(RenderApi.entries, declared<RenderApi>(), RenderApi.Unlisted)
  }

  @Test
  fun `render feature entries list every member but the hidden arm`() {
    check(RenderFeature.entries, declared<RenderFeature>(), RenderFeature.Unlisted)
  }

  @Test
  fun `player feature entries list every member but the hidden arm`() {
    check(PlayerFeature.entries, declared<PlayerFeature>(), PlayerFeature.Unlisted)
  }

  @Test
  fun `output property entries list every member but the hidden arm`() {
    check(OutputProperty.entries, declared<OutputProperty>(), OutputProperty.Unlisted)
  }

  @Test
  fun `degradation reason entries list every member but the hidden arm`() {
    check(DegradationReason.entries, declared<DegradationReason>(), DegradationReason.Unlisted)
  }

  @Test
  fun `inert reason entries list every member but the hidden arm`() {
    check(InertReason.entries, declared<InertReason>(), InertReason.Unlisted)
  }

  @Test
  fun `adjustment kind entries list every member but the hidden arm`() {
    check(AdjustmentKind.entries, declared<AdjustmentKind>(), AdjustmentKind.Unlisted)
  }

  @Test
  fun `copy blocker entries list every member but the hidden arm`() {
    check(CopyBlocker.entries, declared<CopyBlocker>(), CopyBlocker.Unlisted)
  }

  @Test
  fun `export path entries list every member but the hidden arm`() {
    check(ExportPath.entries, declared<ExportPath>(), ExportPath.Unlisted)
  }

  @Test
  fun `overlay bake reason entries list every member but the hidden arm`() {
    check(
      FilmstripError.OverlayBakeFailed.Reason.entries,
      declared<FilmstripError.OverlayBakeFailed.Reason>(),
      FilmstripError.OverlayBakeFailed.Reason.Unlisted,
    )
  }

  private fun check(
    entries: List<Any>,
    declared: List<Any>,
  ) {
    entries shouldContainExactlyInAnyOrder declared
  }

  private fun check(
    entries: List<Any>,
    declared: List<Any>,
    unlisted: Any,
  ) {
    entries shouldNotContain unlisted
    entries shouldContainExactlyInAnyOrder declared - unlisted
  }

  private fun arms(
    entries: List<Any>,
    arms: List<Any>,
    declared: List<Any>,
  ) {
    arms shouldContainExactlyInAnyOrder declared
    arms.map { it::class.simpleName } shouldBe entries.map { it::class.simpleName }
  }

  private inline fun <reified T : Any> declared(): List<Any> =
    T::class.java.declaredClasses
      .filter { T::class.java.isAssignableFrom(it) }
      .map { it.getField("INSTANCE").get(null) }
}

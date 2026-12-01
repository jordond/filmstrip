package dev.jordond.filmstrip

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.still.StillFormat
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Pins the text each member of an open set prints, in declaration order, so messages and adjustment strings keep the
 * names they had as enum entries.
 */
class OpenSetNamesTest {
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
}

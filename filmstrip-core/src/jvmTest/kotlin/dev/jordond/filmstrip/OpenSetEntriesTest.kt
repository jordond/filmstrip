package dev.jordond.filmstrip

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.still.StillFormat
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import kotlin.test.Test

/**
 * Holds each open object set's `entries` to the objects it declares, so a member added without its `entries` line
 * fails here.
 */
class OpenSetEntriesTest {
  @Test
  fun `video codec entries list every member but the hidden arm`() {
    check(VideoCodec.entries, declared<VideoCodec>(), VideoCodec.Unlisted)
  }

  @Test
  fun `audio codec entries list every member but the hidden arm`() {
    check(AudioCodec.entries, declared<AudioCodec>(), AudioCodec.Unlisted)
  }

  @Test
  fun `codec kind entries list every member but the hidden arm`() {
    check(CodecKind.entries, declared<CodecKind>(), CodecKind.Unlisted)
  }

  @Test
  fun `colour space entries list every member but the hidden arm`() {
    check(ColorSpace.entries, declared<ColorSpace>(), ColorSpace.Unlisted)
  }

  @Test
  fun `format hint entries list every member but the hidden arm`() {
    check(FormatHint.entries, declared<FormatHint>(), FormatHint.Unlisted)
  }

  @Test
  fun `still format entries list every member but the hidden arm`() {
    check(StillFormat.entries, declared<StillFormat>(), StillFormat.Unlisted)
  }

  private fun check(
    entries: List<Any>,
    declared: List<Any>,
    unlisted: Any,
  ) {
    entries shouldNotContain unlisted
    entries shouldContainExactlyInAnyOrder declared - unlisted
  }

  private inline fun <reified T : Any> declared(): List<Any> =
    T::class.java.declaredClasses
      .filter { T::class.java.isAssignableFrom(it) }
      .map { it.getField("INSTANCE").get(null) }
}

package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.ConcatEntry
import dev.jordond.filmstrip.ffmpeg.internal.lowering.concatListText
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class ConcatListTest {
  @Test
  fun `writes each entry's file and only the times it names`() {
    val text =
      concatListText(
        listOf(
          ConcatEntry("/clips/a.mp4", inpoint = 1_500_000.microseconds, outpoint = 2.seconds, duration = 12.seconds),
          ConcatEntry("/clips/a.mp4"),
        ),
      )

    text shouldBe
      "ffconcat version 1.0\n" +
      "file '/clips/a.mp4'\ninpoint 1.500000\noutpoint 2.000000\nduration 12.000000\n" +
      "file '/clips/a.mp4'\n"
  }

  @Test
  fun `a time below zero keeps its sign`() {
    concatListText(listOf(ConcatEntry("/a.mkv", inpoint = (-7_000).microseconds))) shouldBe
      "ffconcat version 1.0\nfile '/a.mkv'\ninpoint -0.007000\n"
  }

  @Test
  fun `a path holding a quote and a space stays one word`() {
    concatListText(listOf(ConcatEntry("/clips/it's a clip.mp4"))) shouldBe
      "ffconcat version 1.0\nfile '/clips/it'\\''s a clip.mp4'\n"
  }
}

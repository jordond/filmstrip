package dev.jordond.filmstrip.edit

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class TrackContentTest {
  private val carries =
    mapOf(
      TrackContent.Audio to Streams(audio = true, video = false),
      TrackContent.Video to Streams(audio = false, video = true),
      TrackContent.AudioAndVideo to Streams(audio = true, video = true),
    )

  @Test
  fun `every member says which streams it carries`() {
    TrackContent.entries.associateWith { Streams(it.carriesAudio, it.carriesVideo) } shouldBe carries
  }

  private data class Streams(
    val audio: Boolean,
    val video: Boolean,
  )
}

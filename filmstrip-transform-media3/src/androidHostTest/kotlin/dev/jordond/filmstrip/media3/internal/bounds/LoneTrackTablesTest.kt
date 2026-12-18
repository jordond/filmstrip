package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.util.UnstableApi
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import kotlin.test.Test

@UnstableApi
class LoneTrackTablesTest : LoneTrackCase() {
  @Test
  fun `a large box before the sample sizes is never held`() {
    val bytes = mp4Of(video().copy(boxBeforeSizes = LARGE_BOX_BYTES), audio())

    narrows(bytes, LoneTrack.Audio)
    Run(bytes, LoneTrack.Audio).heldBytes shouldBeLessThanOrEqualTo HELD_BYTES
    Run(mp4Of(video().copy(boxBeforeSizes = LARGE_BOX_BYTES), audio(), moovLast = true), LoneTrack.Audio)
      .heldBytes shouldBeLessThanOrEqualTo HELD_BYTES
  }

  @Test
  fun `sizes before the sample times and compact sizes still hide the track`() {
    narrows(mp4Of(video().copy(sizesFirst = true), audio()), LoneTrack.Audio)
    narrows(mp4Of(video().copy(compactSizes = true), audio()), LoneTrack.Audio)
    narrows(mp4Of(video(), audio().copy(sizesFirst = true, compactSizes = true)), LoneTrack.Video)
    narrows(mp4Of(video(), audio().copy(boxBeforeSizes = LARGE_BOX_BYTES), moovLast = true), LoneTrack.Video)
  }

  @Test
  fun `a meta box after the hidden media keeps the track hidden`() {
    val handler = boxOf("hdlr", ByteArray(HANDLER_BYTES))
    val iso = boxOf("meta", ByteArray(Int.SIZE_BYTES) + handler)
    val quickTime = boxOf("meta", handler)

    narrows(mp4Of(video(edits = 2000 to 0).copy(afterMedia = iso), audio()), LoneTrack.Audio)
    narrows(mp4Of(video(edits = 2000 to 0).copy(afterMedia = quickTime), audio()), LoneTrack.Audio)
  }

  @Test
  fun `edits that start at the first shown frame still hide the track`() {
    narrows(mp4Of(video(edits = 1900 to 2000, movieDuration = 4000).copy(firstOffset = 2000), audio()), LoneTrack.Audio)
  }

  private companion object {
    const val LARGE_BOX_BYTES = 2_000_000
    const val HELD_BYTES = 64L * 1024
    const val HANDLER_BYTES = 24
  }
}

package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test

@UnstableApi
class LoneTrackSourceTest : LoneTrackCase() {
  @Test
  fun `a source that is not a file opens no more often than before`() {
    layouts().forEach { (name, layout) ->
      val bytes = layout()
      val plain = Reading(bytes, null, CONTENT)
      listOf(CONTENT, HTTP, ASSET, RESOURCE).forEach { uri ->
        LoneTrack.entries.forEach { lone ->
          withClue("$name from $uri for $lone") {
            val narrowed = Reading(bytes, lone, uri)
            narrowed.opens shouldBeLessThanOrEqualTo plain.opens
            narrowed.bytesRead shouldBeLessThanOrEqualTo plain.bytesRead
            narrowed.bytesPiped shouldBeLessThanOrEqualTo plain.bytesPiped
          }
        }
      }
    }
  }

  @Test
  fun `a file jumps over the video between its audio chunks`() {
    val bytes = layouts().getValue("one second chunks")()
    val plain = Reading(bytes, null, FILE)
    val narrowed = Reading(bytes, LoneTrack.Audio, FILE)

    plain.opens shouldBe 1
    narrowed.opens shouldBe CHUNKS + 1
    narrowed.bytesRead shouldBeLessThan plain.bytesRead / 10
  }

  @Test
  fun `a source with no uri is read through`() {
    val bytes = layouts().getValue("one second chunks")()

    Reading(bytes, LoneTrack.Audio, null).opens shouldBe 1
  }

  private fun layouts(): Map<String, () -> ByteArray> {
    val seconds = video(samples = CHUNKS * 30, sampleBytes = 20_000, perChunk = 30)
    val sound = audio(samples = CHUNKS * 50, perChunk = 50)
    return mapOf(
      "one second chunks" to { mp4Of(seconds, sound) },
      "one second chunks with the moov last" to { mp4Of(seconds, sound, moovLast = true) },
      "chunks past the read ahead" to {
        mp4Of(video(samples = 180, sampleBytes = 200_000, perChunk = 60), audio(samples = 300, perChunk = 100))
      },
      "no interleaving" to {
        mp4Of(video(samples = 90, sampleBytes = 200_000, perChunk = 90), audio(samples = 150, perChunk = 150))
      },
      "a trak of many samples" to {
        mp4Of(video(samples = 90_000, sampleBytes = 3, perChunk = 30), audio(samples = 150_000, perChunk = 50))
      },
      "a trak of many samples last" to {
        mp4Of(audio(samples = 150_000, perChunk = 50), video(samples = 90_000, sampleBytes = 3, perChunk = 30))
      },
      "two sounds stored apart with the moov last" to {
        mp4Of(
          audio(samples = 150, sampleBytes = 80_000, perChunk = 150),
          video(samples = 90, sampleBytes = 200_000, perChunk = 90),
          audio(samples = 150, sampleBytes = 80_000, perChunk = 150),
          moovLast = true,
        )
      },
      "sound that jumps back and forth" to ::alternating,
      "a box plain media3 seeks past in the hidden tables" to {
        mp4Of(video().copy(boxBeforeSizes = SKIPPED_BOX_BYTES), audio().copy(boxBeforeSizes = SKIPPED_BOX_BYTES))
      },
      "a box plain media3 seeks past after the hidden media" to {
        mp4Of(video(edits = 2000 to 0).copy(afterMedia = boxOf("junk", ByteArray(SKIPPED_BOX_BYTES))), audio())
      },
    )
  }

  private fun alternating(): ByteArray {
    val frames = video(samples = 60, sampleBytes = 100_000)
    val sound = audio(samples = 100)
    val near =
      (0 until frames.samples).flatMap { frame ->
        listOf(0 to frame) + listOf(1 to frame * 2).filter { it.second < sound.samples }
      }
    val far = (1 until sound.samples step 2).map { 1 to it }
    return mp4Of(frames, sound, stored = near + far)
  }

  private class Reading(
    private val bytes: ByteArray,
    lone: LoneTrack?,
    uri: String?,
  ) {
    var opens = 0
    var bytesRead = 0L
    var bytesPiped = 0L

    init {
      val extractor = extractorFor(lone, uri)
      extractor.init(
        object : ExtractorOutput {
          override fun track(
            id: Int,
            type: Int,
          ): TrackOutput = DiscardingTrackOutput()

          override fun endTracks() = Unit

          override fun seekMap(seekMap: SeekMap) = Unit
        },
      )
      val holder = PositionHolder()
      var input = open(0)
      do {
        val result = extractor.read(input, holder)
        if (result == Extractor.RESULT_SEEK) input = open(holder.position)
      } while (result != Extractor.RESULT_END_OF_INPUT)
    }

    private fun extractorFor(
      lone: LoneTrack?,
      uri: String?,
    ): Extractor {
      val plain = ExtractorsFactory { arrayOf(Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)) }
      val factory = if (lone == null) plain else LoneTrackExtractors(plain, lone)
      if (uri == null) return factory.createExtractors().single()
      val opened =
        mockk<Uri> {
          every { scheme } returns uri.substringBefore(':')
          every { path } returns uri.substringAfter("://")
        }
      return factory.createExtractors(opened, emptyMap()).single()
    }

    private fun open(position: Long): DefaultExtractorInput {
      var at = position.toInt()
      opens++
      bytesPiped += position
      return DefaultExtractorInput(
        { target, offset, length ->
          val read = minOf(length, bytes.size - at)
          if (read <= 0) {
            C.RESULT_END_OF_INPUT
          } else {
            bytes.copyInto(target, offset, at, at + read)
            at += read
            bytesRead += read
            bytesPiped += read
            read
          }
        },
        position,
        bytes.size.toLong(),
      )
    }
  }

  private companion object {
    const val CHUNKS = 20
    const val SKIPPED_BOX_BYTES = 2_000_000
    const val FILE = "file:///clip.mp4"
    const val ASSET = "file:///android_asset/clip.mp4"
    const val CONTENT = "content://provider/clip"
    const val HTTP = "https://host/clip.mp4"
    const val RESOURCE = "android.resource://app/1"
  }
}

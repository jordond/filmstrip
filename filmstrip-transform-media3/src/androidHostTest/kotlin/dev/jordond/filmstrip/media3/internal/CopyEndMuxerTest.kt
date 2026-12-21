package dev.jordond.filmstrip.media3.internal

import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import com.google.common.collect.ImmutableList
import dev.jordond.filmstrip.export.AdjustmentKind
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.microseconds

class CopyEndMuxerTest {
  private val written = RecordingMuxer()
  private val muxer = CopyEndMuxerFactory(sourceEnd = null, gridEnd = null, media3 = written).create("copy.mp4")

  @Test
  fun `closing twice ends the audio once`() {
    val track = muxer.addTrack(AAC)
    muxer.writeSampleData(track, unit(), BufferInfo(0L, UNIT_BYTES, 0))

    muxer.close()
    muxer.close()

    written.ends shouldBe 1
    written.closes shouldBe 1
  }

  @Test
  fun `a closed muxer refuses priming it would have held back`() {
    val track = muxer.addTrack(AAC)
    muxer.close()

    assertFailsWith<IllegalStateException> { muxer.writeSampleData(track, unit(), BufferInfo(-1L, UNIT_BYTES, 0)) }
  }

  @Test
  fun `a track end that fails still closes the file`() {
    val track = muxer.addTrack(AAC)
    muxer.writeSampleData(track, unit(), BufferInfo(0L, UNIT_BYTES, 0))
    written.failsOnEnd = true

    assertFailsWith<MuxerException> { muxer.close() }

    written.closes shouldBe 1
  }

  @Test
  fun `a webm copy holds no priming back and writes no end sample`() {
    val webm = RecordingMuxer()
    val copy =
      CopyEndMuxerFactory(sourceEnd = null, gridEnd = null, end = CopyEnd.Webm, media3 = webm).create("copy.webm")
    val track = copy.addTrack(AAC)

    copy.writeSampleData(track, unit(), BufferInfo(-1L, UNIT_BYTES, 0))
    webm.written shouldBe listOf(-1L)
    copy.writeSampleData(track, unit(), BufferInfo(0L, UNIT_BYTES, 0))
    copy.close()

    webm.written shouldBe listOf(-1L, 0L)
    webm.ends shouldBe 0
    webm.closes shouldBe 1
  }

  @Test
  fun `a webm copy whose video ends before the plan reports it on close`() {
    val webm = RecordingMuxer()
    val factory =
      CopyEndMuxerFactory(sourceEnd = null, gridEnd = 200_000.microseconds, end = CopyEnd.Webm, media3 = webm)
    val copy = factory.create("copy.webm")
    val video = copy.addTrack(VIDEO)
    listOf(0L, 33_333L, 66_666L).forEach { copy.writeSampleData(video, unit(), BufferInfo(it, UNIT_BYTES, 0)) }

    factory.webmEnd.shouldBeNull()
    copy.close()

    factory.webmEnd.shouldNotBeNull().kind shouldBe AdjustmentKind.EndShortened
  }

  @Test
  fun `a webm copy of audio shorter than one unit reports it left the audio out`() {
    val webm = RecordingMuxer()
    val factory = CopyEndMuxerFactory(sourceEnd = null, gridEnd = null, end = CopyEnd.Webm, media3 = webm)
    val copy = factory.create("copy.webm")
    copy.addTrack(AAC)

    copy.close()

    factory.leftAudioOut shouldBe true
  }

  @Test
  fun `an mp4 copy still holds priming back until audible audio arrives`() {
    val track = muxer.addTrack(AAC)

    muxer.writeSampleData(track, unit(), BufferInfo(-1L, UNIT_BYTES, 0))
    written.written shouldBe emptyList<Long>()
    muxer.writeSampleData(track, unit(), BufferInfo(0L, UNIT_BYTES, 0))

    written.written shouldBe listOf(-1L, 0L)
  }

  private fun unit(): ByteBuffer = ByteBuffer.wrap(ByteArray(UNIT_BYTES))

  private class RecordingMuxer :
    Muxer,
    Muxer.Factory {
    var ends = 0
    val written = mutableListOf<Long>()
    var closes = 0
    var failsOnEnd = false

    override fun create(path: String): Muxer = this

    override fun create(pfd: ParcelFileDescriptor): Muxer = this

    override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> = ImmutableList.of()

    override fun addTrack(format: Format): Int {
      check(closes == 0)
      return 0
    }

    override fun writeSampleData(
      trackId: Int,
      byteBuffer: ByteBuffer,
      bufferInfo: BufferInfo,
    ) {
      check(closes == 0)
      if (bufferInfo.flags and C.BUFFER_FLAG_END_OF_STREAM == 0) {
        written += bufferInfo.presentationTimeUs
        return
      }
      if (failsOnEnd) throw MuxerException("end refused", IllegalArgumentException())
      ends++
    }

    override fun addMetadataEntry(metadataEntry: Metadata.Entry) = check(closes == 0)

    override fun close() {
      closes++
    }
  }

  private companion object {
    val AAC: Format =
      Format
        .Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setSampleRate(48_000)
        .build()

    val VIDEO: Format =
      Format
        .Builder()
        .setSampleMimeType(MimeTypes.VIDEO_VP9)
        .setWidth(64)
        .setHeight(64)
        .build()

    const val UNIT_BYTES = 8
  }
}

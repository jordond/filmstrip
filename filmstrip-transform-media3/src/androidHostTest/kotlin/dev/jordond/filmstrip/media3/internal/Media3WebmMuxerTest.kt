package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.MuxerException
import dev.jordond.filmstrip.export.AdjustmentKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.microseconds

class Media3WebmMuxerTest {
  private val file = File.createTempFile("webm-muxer", ".webm")
  private val factory = Media3WebmMuxerFactory()

  @AfterTest
  fun cleanUp() {
    file.delete()
  }

  @Test
  fun `the factory lists the codecs a webm file takes`() {
    factory.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO) shouldContainInOrder
      listOf(MimeTypes.VIDEO_VP8, MimeTypes.VIDEO_VP9)
    factory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO) shouldContainInOrder
      listOf(MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)
    factory.getSupportedSampleMimeTypes(C.TRACK_TYPE_TEXT).shouldBeEmpty()
  }

  @Test
  fun `a rotated video track is refused naming the webm muxer`() {
    val muxer = factory.create(file.path)

    val refused = assertFailsWith<MuxerException> { muxer.addTrack(video(rotationDegrees = 90)) }

    refused.message.orEmpty() shouldContain "WebmMuxer"
    muxer.close()
  }

  @Test
  fun `a track ends one gap after its last sample whatever order the samples came in`() {
    media3WebmTrackEndOf(listOf(0L, 33_333L, 66_666L)) shouldBe 99_999L
    media3WebmTrackEndOf(listOf(66_666L, 0L, 33_333L)) shouldBe 99_999L
    media3WebmTrackEndOf(listOf(0L, 40_000L, 50_000L)) shouldBe 60_000L
  }

  @Test
  fun `a track of fewer than two samples has no end to read`() {
    media3WebmTrackEndOf(emptyList()) shouldBe null
    media3WebmTrackEndOf(listOf(0L)) shouldBe null
  }

  @Test
  fun `a video ending before the plan is reported with the shortfall`() {
    val times = listOf(0L, 33_333L, 66_666L)

    val report = media3WebmEndReport(plannedEnd = 166_666L, times = times).shouldNotBeNull()

    report.kind shouldBe AdjustmentKind.EndShortened
    report.message shouldContain "${(166_666L - 99_999L).microseconds}"
  }

  @Test
  fun `a video ending with the plan or past it reports nothing`() {
    val times = listOf(0L, 33_333L, 66_666L)

    media3WebmEndReport(plannedEnd = 99_999L, times = times).shouldBeNull()
    media3WebmEndReport(plannedEnd = 90_000L, times = times).shouldBeNull()
    media3WebmEndReport(plannedEnd = null, times = times).shouldBeNull()
  }

  @Test
  fun `an upright video track is taken`() {
    val muxer = factory.create(file.path)

    muxer.addTrack(video(rotationDegrees = 0)) shouldBe 0
    muxer.close()
  }

  @Test
  fun `the muxer does not write a negative timestamp into an edit list`() {
    factory.supportsWritingNegativeTimestampsInEditList() shouldBe false
  }

  private fun video(rotationDegrees: Int): Format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.VIDEO_VP9)
      .setWidth(WIDTH)
      .setHeight(HEIGHT)
      .setRotationDegrees(rotationDegrees)
      .build()

  private companion object {
    const val WIDTH = 64
    const val HEIGHT = 48
  }
}

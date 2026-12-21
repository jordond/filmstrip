package dev.jordond.filmstrip.media3.internal.bounds

import android.os.SystemClock
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.SampleConsumer
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.encoder.vp9CodecPrivateOf
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class Media3CopyFormatListenerTest {
  private val hidden = HiddenPixelAspect()
  private val seen = RecordingListener()
  private val listener = Media3CopyFormatListener(seen, hidden, Container.Mp4, null)

  @BeforeTest
  fun stubClock() {
    mockkStatic(SystemClock::class)
    every { SystemClock.elapsedRealtime() } returns 0L
  }

  @AfterTest
  fun releaseClock() {
    unmockkAll()
  }

  @Test
  fun `a vp9 track with no config gets the one vp9codecprivateof builds`() {
    val source = video(MimeTypes.VIDEO_VP9)

    listener.onTrackAdded(source, 0)

    val passed = seen.added.single()
    passed.initializationData.single() shouldBe vp9CodecPrivateOf(source).shouldNotBeNull()
  }

  @Test
  fun `a vp9 track with a matroska config gets the vpcc one at the depth it names`() {
    val matroska = byteArrayOf(1, 1, 2, 2, 1, 0, 3, 1, 10)
    val source = video(MimeTypes.VIDEO_VP9, init = matroska)

    listener.onTrackAdded(source, 0)

    val passed =
      seen.added
        .single()
        .initializationData
        .single()
    passed.size shouldBe 12
    passed[4] shouldBe 2
    ((passed[6].toInt() and 0xFF) ushr 4) shouldBe 10
  }

  @Test
  fun `a vp9 track that carries its config keeps it`() {
    val config = byteArrayOf(1, 0, 0, 0, 7)
    val source = video(MimeTypes.VIDEO_VP9, init = config)

    listener.onTrackAdded(source, 0)

    seen.added
      .single()
      .initializationData
      .single() shouldBe config
  }

  @Test
  fun `a vp9 track with a profile 1 config is labelled profile 1 at its chroma`() {
    val source = video(MimeTypes.VIDEO_VP9, init = byteArrayOf(1, 1, 1, 3, 1, 8, 4, 1, 3))

    listener.onTrackAdded(source, 0)

    val passed =
      seen.added
        .single()
        .initializationData
        .single()
    passed[4] shouldBe 1
    ((passed[6].toInt() and 0xFF) shr 1 and 7) shouldBe 3
  }

  @Test
  fun `a vp9 track with no rate takes the rate the probe read`() {
    val bare =
      video(
        MimeTypes.VIDEO_VP9,
      ).buildUpon().setFrameRate(Format.NO_VALUE.toFloat()).setWidth(1920).setHeight(1080).build()
    val probed = Media3CopyFormatListener(seen, hidden, Container.Mp4, FrameRate.of(60))

    probed.onTrackAdded(bare, 0)

    seen.added
      .single()
      .initializationData
      .single()[5] shouldBe 41
  }

  @Test
  fun `a vp9 track whose config cannot be read is turned down and not added`() {
    val source = video(MimeTypes.VIDEO_VP9, init = byteArrayOf(1, 1, 1))

    listener.onTrackAdded(source, 0)

    seen.added.shouldBeEmpty()
    seen.errors.single().errorCode shouldBe ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
  }

  @Test
  fun `a webm output keeps a matroska config as it is`() {
    val matroska = byteArrayOf(1, 1, 0, 2, 1, 0, 3, 1, 8, 4, 1, 1)
    val toWebm = Media3CopyFormatListener(seen, hidden, Container.WebM, null)

    toWebm.onTrackAdded(video(MimeTypes.VIDEO_VP9, init = matroska), 0)

    seen.added
      .single()
      .initializationData
      .single() shouldBe matroska
  }

  @Test
  fun `a webm output adds no config to a track that carries none`() {
    val toWebm = Media3CopyFormatListener(seen, hidden, Container.WebM, null)

    toWebm.onTrackAdded(video(MimeTypes.VIDEO_VP9), 0)

    seen.added
      .single()
      .initializationData
      .shouldBeEmpty()
  }

  @Test
  fun `a webm output rewrites a vpcc config from an mp4 source into the matroska form`() {
    val vpcC = byteArrayOf(1, 0, 0, 0, 0, 0, (8 shl 4 or (1 shl 1)).toByte(), 1, 1, 1, 0, 0)
    val toWebm = Media3CopyFormatListener(seen, hidden, Container.WebM, null)

    toWebm.onTrackAdded(video(MimeTypes.VIDEO_VP9, init = vpcC), 0)

    val passed =
      seen.added
        .single()
        .initializationData
        .single()
    passed.size shouldBe 12
    passed[0] shouldBe 1
    passed[2] shouldBe 0
  }

  @Test
  fun `other tracks pass untouched`() {
    val h264 = video(MimeTypes.VIDEO_H264)
    val opus = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build()

    listener.onTrackAdded(h264, 0)
    listener.onTrackAdded(opus, 0)

    seen.added[0].initializationData shouldBe h264.initializationData
    seen.added[1] shouldBe opus
  }

  @Test
  fun `a non square track is passed square and kept for the patch`() {
    val source = video(MimeTypes.VIDEO_VP9, ratio = 1.5f)

    listener.onTrackAdded(source, 0)

    seen.added.single().pixelWidthHeightRatio shouldBe 1f
    hidden.format.shouldNotBeNull().pixelWidthHeightRatio shouldBe 1.5f
  }

  @Test
  fun `a square track is not kept for the patch`() {
    listener.onTrackAdded(video(MimeTypes.VIDEO_VP9), 0)

    hidden.format.shouldBeNull()
  }

  private fun video(
    mime: String,
    ratio: Float = 1f,
    init: ByteArray? = null,
  ): Format =
    Format
      .Builder()
      .setSampleMimeType(mime)
      .setWidth(WIDTH)
      .setHeight(HEIGHT)
      .setFrameRate(RATE)
      .setPixelWidthHeightRatio(ratio)
      .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
      .apply { init?.let { setInitializationData(listOf(it)) } }
      .build()

  private class RecordingListener : AssetLoader.Listener {
    val added = mutableListOf<Format>()
    val errors = mutableListOf<ExportException>()

    override fun onDurationUs(durationUs: Long) = Unit

    override fun onTrackCount(trackCount: Int) = Unit

    override fun onTrackAdded(
      inputFormat: Format,
      supportedOutputTypes: Int,
    ): Boolean {
      added += inputFormat
      return false
    }

    override fun onOutputFormat(format: Format): SampleConsumer? = null

    override fun onError(exportException: ExportException) {
      errors += exportException
    }
  }

  private companion object {
    const val WIDTH = 1280
    const val HEIGHT = 720
    const val RATE = 30f
  }
}

package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import android.text.TextUtils
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.jordond.filmstrip.media.hevcAlphaLayer
import dev.jordond.filmstrip.media.hevcAlphaSets
import dev.jordond.filmstrip.media.hevcBaseLayer
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

@UnstableApi
class BaseLayerExtractorsTest {
  private val uri = mockk<Uri>(relaxed = true)

  @BeforeTest
  fun stubTextUtils() {
    mockkStatic(TextUtils::class)
    every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
  }

  @AfterTest
  fun unstubTextUtils() {
    unmockkStatic(TextUtils::class)
  }

  @Test
  fun `a layered clip keeps every sample at its time with only the picture's units`() {
    val bytes = Base64.decode(HevcAlphaClips.RAMP)
    val whole = read(Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED), bytes)
    val base = read(wrapped(Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)), bytes)

    whole.samples.size shouldBe WebmAlphaClips.RAMP_FRAMES
    base.samples.map { it.timeUs to it.flags } shouldBe whole.samples.map { it.timeUs to it.flags }
    hevcAlphaSets(whole.csd()).shouldNotBeNull()
    hevcAlphaSets(base.csd()).shouldBeNull()
    base.samples.forEachIndexed { index, sample ->
      hevcAlphaLayer(whole.samples[index].bytes).shouldNotBeNull()
      sample.bytes shouldBe hevcBaseLayer(whole.samples[index].bytes)
    }
  }

  @Test
  fun `bytes written past a sample stay for the next one`() {
    val output = RecordingTrack()
    val track = BaseLayerTrack(output)
    track.format(hevc(BASE_SETS + ALPHA_UNIT))

    val first = PICTURE_UNIT + ALPHA_UNIT
    val second = PICTURE_UNIT + byteArrayOf(0x55) + ALPHA_UNIT
    track.sampleData(ParsableByteArray(first + second), first.size + second.size)
    track.sampleMetadata(0, C.BUFFER_FLAG_KEY_FRAME, first.size, second.size, null)
    track.sampleMetadata(1, 0, second.size, 0, null)

    output.samples.map { it.bytes.toList() } shouldBe
      listOf(PICTURE_UNIT.toList(), (PICTURE_UNIT + byteArrayOf(0x55)).toList())
    output.offsets shouldBe listOf(0, 0)
  }

  @Test
  fun `a seek drops the half sample read before it`() {
    val output = RecordingTrack()
    val inner = FakeExtractor()
    val extractor = wrapped(inner)
    extractor.init(output.asOutput())
    inner.track.format(hevc(BASE_SETS + ALPHA_UNIT))
    inner.track.sampleData(ParsableByteArray(ALPHA_UNIT), ALPHA_UNIT.size)
    extractor.seek(0, 0)
    val sample = PICTURE_UNIT + ALPHA_UNIT
    inner.track.sampleData(ParsableByteArray(sample), sample.size)
    inner.track.sampleMetadata(0, 0, sample.size, 0, null)

    output.samples.single().bytes shouldBe PICTURE_UNIT
    inner.seeks shouldBe 1
  }

  @Test
  fun `a clip of one layer reaches the output as it is and unheld`() {
    val output = RecordingTrack()
    val track = BaseLayerTrack(output)
    val format = hevc(BASE_SETS)
    track.format(format)
    output.format shouldBeSameInstanceAs format

    track.sampleData(ParsableByteArray(PICTURE_UNIT), PICTURE_UNIT.size)
    output.written shouldBe PICTURE_UNIT.size
    track.sampleMetadata(7, 1, PICTURE_UNIT.size, 0, null)
    output.samples.single().bytes shouldBe PICTURE_UNIT
  }

  @Test
  fun `a track of another codec is not read`() {
    val output = RecordingTrack()
    val format =
      Format
        .Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setInitializationData(listOf(BASE_SETS + ALPHA_UNIT))
        .build()
    BaseLayerTrack(output).format(format)
    output.format shouldBeSameInstanceAs format
  }

  @Test
  fun `the calls media3 gives a default reach the wrapped ones`() {
    val output = mockk<TrackOutput>(relaxed = true)
    BaseLayerTrack(output).durationUs(42)
    verify { output.durationUs(42) }

    val inner = FakeExtractor()
    val extractor = wrapped(inner)
    extractor.underlyingImplementation shouldBeSameInstanceAs inner
    extractor.sniffFailureDetails shouldBeSameInstanceAs inner.failures

    val factory = mockk<ExtractorsFactory>(relaxed = true)
    val parsers = mockk<SubtitleParser.Factory>()
    val wrapping = BaseLayerExtractors(factory)
    wrapping.setSubtitleParserFactory(parsers) shouldBeSameInstanceAs wrapping
    wrapping.setParseHagcMetadata(true) shouldBeSameInstanceAs wrapping
    verify { factory.setSubtitleParserFactory(parsers) }
    verify { factory.setParseHagcMetadata(true) }
  }

  private fun wrapped(extractor: Extractor): Extractor =
    BaseLayerExtractors(ExtractorsFactory { arrayOf(extractor) }).createExtractors().single()

  private fun hevc(sets: ByteArray): Format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.VIDEO_H265)
      .setInitializationData(listOf(sets))
      .build()

  private fun read(
    extractor: Extractor,
    bytes: ByteArray,
  ): RecordingTrack {
    val track = RecordingTrack()
    extractor.init(track.asOutput())
    val holder = PositionHolder()
    var input = inputAt(bytes, 0)
    while (true) {
      when (extractor.read(input, holder)) {
        Extractor.RESULT_END_OF_INPUT -> return track
        Extractor.RESULT_SEEK -> input = inputAt(bytes, holder.position)
      }
    }
  }

  private fun inputAt(
    bytes: ByteArray,
    position: Long,
  ): DefaultExtractorInput {
    val source = ByteArrayDataSource(bytes)
    source.open(DataSpec(uri, position, C.LENGTH_UNSET.toLong()))
    return DefaultExtractorInput(source, position, bytes.size.toLong())
  }

  private class Sample(
    val timeUs: Long,
    val flags: Int,
    val bytes: ByteArray,
  )

  private class RecordingTrack : TrackOutput {
    var format: Format? = null
    val samples = mutableListOf<Sample>()
    val offsets = mutableListOf<Int>()
    private var data = ByteArray(0)

    val written: Int get() = data.size

    fun csd(): ByteArray = checkNotNull(format).initializationData.single()

    fun asOutput(): ExtractorOutput =
      object : ExtractorOutput {
        override fun track(
          id: Int,
          type: Int,
        ): TrackOutput = this@RecordingTrack

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit
      }

    override fun format(format: Format) {
      this.format = format
    }

    override fun sampleData(
      input: DataReader,
      length: Int,
      allowEndOfInput: Boolean,
      sampleDataPart: Int,
    ): Int {
      val chunk = ByteArray(length)
      val read = input.read(chunk, 0, length)
      if (read > 0) data += chunk.copyOf(read)
      return read
    }

    override fun sampleData(
      data: ParsableByteArray,
      length: Int,
      sampleDataPart: Int,
    ) {
      val chunk = ByteArray(length)
      data.readBytes(chunk, 0, length)
      this.data += chunk
    }

    override fun sampleMetadata(
      timeUs: Long,
      flags: Int,
      size: Int,
      offset: Int,
      cryptoData: TrackOutput.CryptoData?,
    ) {
      val end = data.size - offset
      samples += Sample(timeUs, flags, data.copyOfRange(end - size, end))
      offsets += offset
      data = data.copyOfRange(end, data.size)
    }
  }

  private class FakeExtractor : Extractor {
    lateinit var track: TrackOutput
    val failures = emptyList<SniffFailure>()
    var seeks = 0

    override fun sniff(input: ExtractorInput): Boolean = true

    override fun getSniffFailureDetails(): List<SniffFailure> = failures

    override fun init(output: ExtractorOutput) {
      track = output.track(1, C.TRACK_TYPE_VIDEO)
    }

    override fun read(
      input: ExtractorInput,
      seekPosition: PositionHolder,
    ): Int = Extractor.RESULT_END_OF_INPUT

    override fun seek(
      position: Long,
      timeUs: Long,
    ) {
      seeks++
    }

    override fun release() = Unit
  }

  private companion object {
    val PICTURE_UNIT = byteArrayOf(0, 0, 0, 1, 0x02, 0x01, 0x11)
    val ALPHA_UNIT = byteArrayOf(0, 0, 0, 1, 0x02, 0x09, 0x22)
    val BASE_SETS = byteArrayOf(0, 0, 0, 1, 0x42, 0x01, 0x33)
  }
}

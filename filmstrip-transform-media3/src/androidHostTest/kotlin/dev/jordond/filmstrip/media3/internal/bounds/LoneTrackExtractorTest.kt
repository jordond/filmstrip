package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import android.text.TextUtils
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.jordond.filmstrip.test.HevcAlphaClips
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class LoneTrackExtractorTest {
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
  fun `each kind reads the same samples as the plain extractor with smaller tables`() {
    val bytes = mp4Of(video(), audio())
    LoneTrack.entries.forEach { lone ->
      val (plain, narrowed) = read(bytes, lone)
      narrowed.matches(plain, lone)
      narrowed.tableBytes() shouldBeLessThan plain.tableBytes()
    }
  }

  @Test
  fun `a track of either order in the file is hidden`() {
    listOf(mp4Of(video(), audio()), mp4Of(audio(), video())).forEach { bytes ->
      LoneTrack.entries.forEach { lone -> narrows(bytes, lone) }
    }
  }

  @Test
  fun `the longer track still gives the duration when it is hidden`() {
    val longVideo = mp4Of(video(samples = 120), audio(samples = 50))
    val longAudio = mp4Of(video(samples = 30), audio(samples = 200))

    listOf(longVideo, longAudio).forEach { bytes -> LoneTrack.entries.forEach { lone -> narrows(bytes, lone) } }
    read(longVideo, LoneTrack.Audio).second.map.durationUs shouldBe 4_000_000
    read(longAudio, LoneTrack.Video).second.map.durationUs shouldBe 4_000_000
  }

  @Test
  fun `a seek map with a longer duration still answers for one track`() {
    val (plain, narrowed) = read(mp4Of(video(samples = 30), audio(samples = 200)), LoneTrack.Video)

    val map = narrowed.map.shouldBeInstanceOf<TrackAwareSeekMap>()
    map.isSeekable(0).shouldBeTrue()
    map.getSeekPoints(700_000, 0) shouldBe (plain.map as TrackAwareSeekMap).getSeekPoints(700_000, 0)
  }

  @Test
  fun `every audio track is kept in its order`() {
    val bytes = mp4Of(audio(), video(), audio(samples = 60, sampleBytes = 9), audio(samples = 70, sampleBytes = 11))

    narrows(bytes, LoneTrack.Audio)
    narrows(bytes, LoneTrack.Video)
    Run(bytes, LoneTrack.Audio).fromStart(LoneTrack.Audio).map { it.size } shouldBe listOf(100, 60, 70)
  }

  @Test
  fun `an edit list on the hidden track gives the edited duration`() {
    val bytes = mp4Of(video(samples = 120, edits = 2500 to 0), audio(samples = 50))

    narrows(bytes, LoneTrack.Audio)
    narrows(bytes, LoneTrack.Video)
  }

  @Test
  fun `an edit list on the kept track is applied to its samples`() {
    narrows(mp4Of(video(edits = 1500 to 300), audio()), LoneTrack.Video)
  }

  @Test
  fun `a file with its moov at the end is narrowed`() {
    LoneTrack.entries.forEach { lone -> narrows(mp4Of(video(), audio(), moovLast = true), lone) }
  }

  @Test
  fun `boxes of 64 bit sizes are narrowed`() {
    val bytes = mp4Of(video(largeSize = true), audio(largeSize = true), largeMovie = true)
    LoneTrack.entries.forEach { lone -> narrows(bytes, lone) }
  }

  @Test
  fun `a quicktime file is narrowed`() {
    LoneTrack.entries.forEach { lone -> narrows(mp4Of(video(), audio(), brand = "qt  "), lone) }
  }

  @Test
  fun `a trak that cannot be read for certain passes through`() {
    mapOf(
      "late handler" to mp4Of(video(handlerLast = true), audio()),
      "late edits" to mp4Of(video(edits = 1500 to 0, editsAfterMedia = true), audio()),
      "late movie header" to mp4Of(video(), audio(), headerLast = true),
      "far handler" to mp4Of(video(paddingBeforeMedia = 20_000), audio()),
      "short media duration" to mp4Of(video(mediaDuration = 10), audio()),
      "no duration" to mp4Of(video(mediaDuration = 0, movieDuration = 0), audio()),
      "unknown codec" to mp4Of(video(entry = "zzzz"), audio()),
      "no samples" to mp4Of(video(samples = 0, movieDuration = 5000, mediaDuration = 150_000), audio()),
    ).forEach { (name, bytes) -> passes(name, bytes, LoneTrack.Audio) }
  }

  @Test
  fun `an odd size fails the way the plain extractor fails`() {
    val bytes = mp4Of(video(brokenMediaSize = true), audio())

    val plain = assertFailsWith<IOException> { Run(bytes, null) }
    assertFailsWith<IOException> { Run(bytes, LoneTrack.Audio) }.message shouldBe plain.message
  }

  @Test
  fun `a file cut inside a hidden trak fails the way the plain extractor fails`() {
    val whole = mp4Of(audio(), video())
    val bytes = whole.copyOf(whole.decodeToString(throwOnInvalidSequence = false).indexOf("vide") + 40)

    val plain = assertFailsWith<IOException> { Run(bytes, null) }
    assertFailsWith<IOException> { Run(bytes, LoneTrack.Audio) }::class shouldBe plain::class
  }

  @Test
  fun `a file with no track of the wanted kind keeps the tracks it has`() {
    val videoOnly = mp4Of(video())
    val audioOnly = mp4Of(audio(), audio(samples = 40))

    passes("video only", videoOnly, LoneTrack.Audio)
    passes("audio only", audioOnly, LoneTrack.Video)
    passes("video only at the end", mp4Of(video(), moovLast = true), LoneTrack.Audio)
    narrowed(videoOnly, LoneTrack.Video).matches(Run(videoOnly, null), LoneTrack.Video)
    narrowed(audioOnly, LoneTrack.Audio).matches(Run(audioOnly, null), LoneTrack.Audio)
  }

  @Test
  fun `tracks are announced once when a file is read again to keep them`() {
    val run = narrowed(mp4Of(video()), LoneTrack.Audio)

    run.announced shouldContainExactly listOf(0 to C.TRACK_TYPE_VIDEO)
    run.ends shouldBe 1
    run.maps shouldBe 1
  }

  @Test
  fun `a seek to the start reads the file again with the track still hidden`() {
    val bytes = mp4Of(video(), audio())
    val run = narrowed(bytes, LoneTrack.Audio)
    val before = run.tableBytes()
    run.readFrom(0, 0)

    run.kept(LoneTrack.Audio).map { it.samples } shouldBe Run(bytes, null).fromStart(LoneTrack.Audio)
    run.tableBytes() shouldBe before
    run.maps shouldBe 2
  }

  @Test
  fun `a read that fails while a trak is looked at can be taken up where it stopped`() {
    val bytes = mp4Of(video(), audio())
    val plain = Run(bytes, null)
    (0..FAILING_READS).forEach { failing ->
      val run = Run(bytes, LoneTrack.Audio, chunk = 48, failAt = failing)
      run.matches(plain, LoneTrack.Audio)
      run.tableBytes() shouldBeLessThan plain.tableBytes()
    }
  }

  @Test
  fun `a hevc clip with alpha reads the same under the base layer wrapper`() {
    val bytes = Base64.decode(HevcAlphaClips.RAMP)
    val plain = Run(bytes, null, baseLayer = true)
    val narrowed = Run(bytes, LoneTrack.Video, baseLayer = true)

    narrowed.matches(plain, LoneTrack.Video)
    Run(bytes, LoneTrack.Audio, baseLayer = true).matches(plain, LoneTrack.Video)
  }

  @Test
  fun `only media3's mp4 extractor is wrapped`() {
    val mp4 = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
    val fragmented = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
    val webm = MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)
    val factory = LoneTrackExtractors({ arrayOf(fragmented, webm, mp4) }, LoneTrack.Audio)

    val made = factory.createExtractors()

    made[0] shouldBeSameInstanceAs fragmented
    made[1] shouldBeSameInstanceAs webm
    made[2].shouldBeInstanceOf<LoneTrackExtractor>().underlyingImplementation shouldBeSameInstanceAs mp4
  }

  @Test
  fun `the settings media3 hands a factory reach the wrapped one`() {
    val factory = mockk<ExtractorsFactory>(relaxed = true)
    val parsers = mockk<SubtitleParser.Factory>()
    val wrapping = LoneTrackExtractors(factory, LoneTrack.Video)

    wrapping.setSubtitleParserFactory(parsers) shouldBeSameInstanceAs wrapping
    wrapping.setParseHagcMetadata(true) shouldBeSameInstanceAs wrapping
    wrapping.createExtractors(mockk<Uri>(), emptyMap())
    verify { factory.setSubtitleParserFactory(parsers) }
    verify { factory.setParseHagcMetadata(true) }
    verify { factory.createExtractors(any(), any()) }
  }

  private fun video(
    samples: Int = 60,
    edits: Pair<Int, Int>? = null,
    editsAfterMedia: Boolean = false,
    handlerLast: Boolean = false,
    largeSize: Boolean = false,
    movieDuration: Int? = null,
    mediaDuration: Int? = null,
    entry: String = "H263",
    paddingBeforeMedia: Int = 0,
    brokenMediaSize: Boolean = false,
  ) = Mp4TrackSpec(
    handler = "vide",
    samples = samples,
    timescale = 30_000,
    sampleTicks = 1000,
    sampleBytes = 40,
    syncEvery = 12,
    movieDuration = movieDuration,
    mediaDuration = mediaDuration,
    edits = edits,
    editsAfterMedia = editsAfterMedia,
    handlerLast = handlerLast,
    largeSize = largeSize,
    entry = entry,
    paddingBeforeMedia = paddingBeforeMedia,
    brokenMediaSize = brokenMediaSize,
  )

  private fun audio(
    samples: Int = 100,
    sampleBytes: Int = 13,
    largeSize: Boolean = false,
  ) = Mp4TrackSpec(
    handler = "soun",
    samples = samples,
    timescale = 8000,
    sampleTicks = 160,
    sampleBytes = sampleBytes,
    largeSize = largeSize,
  )

  private fun read(
    bytes: ByteArray,
    lone: LoneTrack,
  ): Pair<Run, Run> = Run(bytes, null) to Run(bytes, lone)

  private fun narrowed(
    bytes: ByteArray,
    lone: LoneTrack,
  ): Run = Run(bytes, lone)

  private fun narrows(
    bytes: ByteArray,
    lone: LoneTrack,
  ) {
    val (plain, narrowed) = read(bytes, lone)
    plain.announced.map { it.second }.toSet() shouldBe LoneTrack.entries.map { it.type }.toSet()
    narrowed.matches(plain, lone)
    narrowed.announced.map { it.second }.toSet() shouldBe setOf(lone.type)
    narrowed.tableBytes() shouldBeLessThan plain.tableBytes()
  }

  private fun passes(
    name: String,
    bytes: ByteArray,
    lone: LoneTrack,
  ) {
    val (plain, narrowed) = read(bytes, lone)
    (name to narrowed.announced) shouldBe (name to plain.announced)
    (name to narrowed.tableBytes()) shouldBe (name to plain.tableBytes())
    narrowed.matches(plain, LoneTrack.Audio)
    narrowed.matches(plain, LoneTrack.Video)
  }

  private fun Run.matches(
    plain: Run,
    lone: LoneTrack,
  ) {
    map.durationUs shouldBe plain.map.durationUs
    kept(lone).map { it.described() } shouldBe plain.kept(lone).map { it.described() }
    fromStart(lone) shouldBe plain.fromStart(lone)
    for (timeUs in listOf(1L, 400_000L, 1_234_567L, 1_900_000L, map.durationUs)) {
      seekTo(timeUs)
      plain.seekTo(timeUs)
      kept(lone).forEachIndexed { index, track ->
        val expected = plain.kept(lone)[index].samples
        track.samples.filter { it.timeUs >= timeUs } shouldBe expected.filter { it.timeUs >= timeUs }
        track.samples.forEach { expected shouldContain it }
        if (lone == LoneTrack.Video) track.samples shouldBe expected else track.startsBy(timeUs)
      }
    }
  }

  private fun Recorder.startsBy(timeUs: Long) {
    samples.first().timeUs shouldBeLessThanOrEqualTo timeUs
  }

  private data class Sample(
    val timeUs: Long,
    val flags: Int,
    val bytes: List<Byte>,
  )

  private class Recorder(
    val type: Int,
  ) : TrackOutput {
    var format: Format? = null
    var lengthUs = C.TIME_UNSET
    val samples = mutableListOf<Sample>()
    private var data = emptyList<Byte>()

    fun clear() {
      samples.clear()
      data = emptyList()
    }

    fun described(): Pair<Format?, Long> = format?.buildUpon()?.setContainerMimeType(null)?.build() to lengthUs

    override fun durationUs(durationUs: Long) {
      lengthUs = durationUs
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
      if (read > 0) data = data + chunk.take(read)
      return read
    }

    override fun sampleData(
      data: ParsableByteArray,
      length: Int,
      sampleDataPart: Int,
    ) {
      val chunk = ByteArray(length)
      data.readBytes(chunk, 0, length)
      this.data = this.data + chunk.toList()
    }

    override fun sampleMetadata(
      timeUs: Long,
      flags: Int,
      size: Int,
      offset: Int,
      cryptoData: TrackOutput.CryptoData?,
    ) {
      val end = data.size - offset
      samples += Sample(timeUs, flags, data.subList(end - size, end))
      data = data.drop(end)
    }
  }

  private class Run(
    private val bytes: ByteArray,
    lone: LoneTrack?,
    private val chunk: Int = Int.MAX_VALUE,
    private val failAt: Int = -1,
    baseLayer: Boolean = false,
  ) {
    private val mp4 = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
    private val extractor: Extractor = wrapped(lone, baseLayer)
    private val byId = sortedMapOf<Int, Recorder>()
    private val holder = PositionHolder()
    private var input: ExtractorInput = inputAt(0)
    private var reads = 0
    val announced = mutableListOf<Pair<Int, Int>>()
    var ends = 0
    var maps = 0
    lateinit var map: SeekMap

    val tracks: List<Recorder> get() = byId.values.toList()

    private val whole by lazy {
      drain()
      tracks.map { it.type to it.samples.toList() }
    }

    init {
      extractor.init(
        object : ExtractorOutput {
          override fun track(
            id: Int,
            type: Int,
          ): TrackOutput {
            announced += id to type
            return byId.getOrPut(id) { Recorder(type) }
          }

          override fun endTracks() {
            ends++
          }

          override fun seekMap(seekMap: SeekMap) {
            maps++
            map = seekMap
          }
        },
      )
      while (!this::map.isInitialized) check(step()) { "The file ended before its tracks." }
    }

    fun kept(lone: LoneTrack): List<Recorder> = tracks.filter { it.type == lone.type }

    fun fromStart(lone: LoneTrack): List<List<Sample>> =
      whole.filter { it.first == lone.type }.map { it.second.also { samples -> samples.shouldNotBeEmpty() } }

    private fun drain() {
      while (step()) Unit
    }

    fun seekTo(timeUs: Long) = readFrom(map.getSeekPoints(timeUs).first.position, timeUs)

    fun readFrom(
      position: Long,
      timeUs: Long,
    ) {
      tracks.forEach { it.clear() }
      extractor.seek(position, timeUs)
      input = inputAt(position)
      drain()
    }

    fun tableBytes(): Long =
      (mp4.field("tracks") as Array<*>).sumOf { track ->
        val table = checkNotNull(checkNotNull(track).field("sampleTable"))
        (table.field("offsets") as LongArray).size * 8L +
          (table.field("timestampsUs") as LongArray).size * 8L +
          (table.field("sizes") as IntArray).size * 4L +
          (table.field("flags") as IntArray).size * 4L
      }

    private fun wrapped(
      lone: LoneTrack?,
      baseLayer: Boolean,
    ): Extractor {
      val plain = ExtractorsFactory { arrayOf(mp4) }
      val narrowed = if (lone == null) plain else LoneTrackExtractors(plain, lone)
      return (if (baseLayer) BaseLayerExtractors(narrowed) else narrowed).createExtractors().single()
    }

    private fun step(): Boolean {
      val result =
        try {
          extractor.read(input, holder)
        } catch (failed: Dropped) {
          input = inputAt(input.position)
          return true
        }
      if (result == Extractor.RESULT_SEEK) input = inputAt(holder.position)
      return result != Extractor.RESULT_END_OF_INPUT
    }

    private fun inputAt(position: Long): ExtractorInput {
      var at = position.toInt()
      return DefaultExtractorInput(
        { target, offset, length ->
          if (reads++ == failAt) throw Dropped()
          val read = minOf(length, chunk, bytes.size - at)
          if (read <= 0) {
            C.RESULT_END_OF_INPUT
          } else {
            bytes.copyInto(target, offset, at, at + read)
            at += read
            read
          }
        },
        position,
        bytes.size.toLong(),
      )
    }

    private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
  }

  private class Dropped : IOException()

  private companion object {
    const val FAILING_READS = 80
  }
}

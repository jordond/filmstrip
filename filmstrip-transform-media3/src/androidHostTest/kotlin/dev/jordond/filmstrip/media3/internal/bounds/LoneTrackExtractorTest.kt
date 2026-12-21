package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.jordond.filmstrip.test.HevcAlphaClips
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.mockk
import io.mockk.verify
import kotlin.io.encoding.Base64
import kotlin.test.Test

@UnstableApi
class LoneTrackExtractorTest : LoneTrackCase() {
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
    Run(bytes, LoneTrack.Audio).fromStart(LoneTrack.Audio.type).map { it.size } shouldBe listOf(100, 60, 70)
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
  fun `a seek to the start reads the file again with the track still hidden`() {
    val bytes = mp4Of(video(), audio())
    val run = Run(bytes, LoneTrack.Audio)
    val before = run.tableBytes()
    run.readFrom(0, 0)

    run.kept(LoneTrack.Audio).map { it.samples } shouldBe Run(bytes, null).fromStart(LoneTrack.Audio.type)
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
    wrapping.createExtractors(mockk<Uri>(relaxed = true), emptyMap())
    verify { factory.setSubtitleParserFactory(parsers) }
    verify { factory.setParseHagcMetadata(true) }
    verify { factory.createExtractors(any(), any()) }
  }

  @Test
  fun `an audio edit list trims the kept track and lengthens the hidden one alike`() {
    val gapless = mp4Of(video(samples = 30), audio(edits = 1980 to 80))
    val trimmed = mp4Of(video(samples = 30), audio(edits = 1000 to 4000))

    listOf(gapless, trimmed).forEach { bytes -> LoneTrack.entries.forEach { lone -> narrows(bytes, lone) } }
    Run(gapless, LoneTrack.Audio).kept(LoneTrack.Audio).single().format?.let {
      it.encoderDelay to it.encoderPadding
    } shouldBe
      (80 to 80)
  }

  @Test
  fun `gapless data in the movie reaches the kept audio track`() {
    val bytes = mp4Of(video(), audio(), gapless = " 00000000 00000050 00000030 0000000000003E00")

    LoneTrack.entries.forEach { lone -> narrows(bytes, lone) }
    Run(
      bytes,
      LoneTrack.Audio,
    ).kept(LoneTrack.Audio).single().format?.let { it.encoderDelay to it.encoderPadding } shouldBe
      (0x50 to 0x30)
  }

  @Test
  fun `text and chapter tracks read the same beside either kind`() {
    val captions = mp4Of(video(), text(), audio())
    val chapters = mp4Of(video(chapters = 3), audio(chapters = 3), text(entry = "text"))

    listOf(captions, chapters).forEach { bytes -> LoneTrack.entries.forEach { lone -> narrows(bytes, lone) } }
  }

  private companion object {
    const val FAILING_READS = 80
  }
}

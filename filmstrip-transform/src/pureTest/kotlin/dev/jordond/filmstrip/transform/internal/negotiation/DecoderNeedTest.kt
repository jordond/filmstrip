package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.internal.missingVideoDecoder
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class DecoderNeedTest {
  private val fixture = PlannerFixture()
  private val missing = missingVideoDecoder("hvc1")

  @Test
  fun `an untouched clip with no video decoder copies`() {
    val edit = composition(fixture.clip(codec = "hvc1", audioRate = 48_000))

    val verdict = verdictOf(edit, ExportSpec())

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
  }

  @Test
  fun `the same clip is refused once the plan decodes it`() {
    val edit = composition(fixture.clip(codec = "hvc1", audioRate = 48_000))

    val verdict = verdictOf(edit, ExportSpec(videoRate = VideoRate.Fixed(Bitrate.mbps(4))))

    verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single() shouldBe missing
  }

  @Test
  fun `a crop on a clip with no video decoder is refused where the untouched clip copies`() {
    val clip = fixture.clip(codec = "hvc1", audioRate = 48_000)
    val edit = Composition(listOf(Track(listOf(clip))), listOf(Crop(AspectRatio.Classic, Fit.Crop)))

    val verdict = verdictOf(edit, ExportSpec())

    verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single() shouldBe missing
  }

  @Test
  fun `an untouched clip is refused for a preview that decodes it`() {
    val edit = composition(fixture.clip(codec = "hvc1", audioRate = 48_000))
    val ask = askOf(edit, ExportSpec(), grade = ResolvedHdr.Keep)

    val verdict = fixture.planner().negotiate(edit, ask).verdict

    verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single() shouldBe missing
  }

  @Test
  fun `a source whose info names no video track is refused with the decoder error`() {
    val clip = fixture.clip(codec = "hvc1", audioRate = 48_000)
    val edit = Composition(listOf(Track(listOf(clip))), listOf(Crop(AspectRatio.Classic, Fit.Crop)))
    val info = fixture.infos(edit).getValue(clip.source)
    val bare = MediaInfo(info.duration, null, info.audioTracks, info.isExportable)
    val ask =
      Ask(ExportSpec(), fixture.device(), mapOf(clip.source to bare), undecodable = mapOf(clip.source to missing))

    val verdict = fixture.planner().negotiate(edit, ask).verdict

    verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single() shouldBe missing
  }

  @Test
  fun `an audio only edit never asks for the decoder`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(codec = "hvc1", audioRate = 48_000)))), audio = AudioSpec.AudioOnly)

    val verdict = verdictOf(edit, ExportSpec())

    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `a source that decodes is never refused`() {
    val edit = composition(fixture.clip(audioRate = 48_000))
    val ask =
      Ask(ExportSpec(videoCodec = VideoCodec.H264), fixture.device(), fixture.infos(edit), undecodable = emptyMap())

    fixture
      .planner()
      .negotiate(edit, ask)
      .verdict
      .shouldBeInstanceOf<Verdict.Capable>()
  }

  private fun verdictOf(
    edit: Composition,
    spec: ExportSpec,
  ) = fixture.planner().negotiate(edit, askOf(edit, spec)).verdict

  private fun askOf(
    edit: Composition,
    spec: ExportSpec,
    grade: ResolvedHdr? = null,
  ): Ask {
    val undecodable: Map<MediaSource, FilmstripError> =
      edit.tracks.flatMap { it.clips }.associate {
        it.source to
          missing
      }
    return Ask(spec, fixture.device(), fixture.infos(edit), grade = grade, undecodable = undecodable)
  }
}

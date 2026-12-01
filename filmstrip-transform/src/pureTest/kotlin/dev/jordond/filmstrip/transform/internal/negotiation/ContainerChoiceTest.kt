package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.transform.internal.ExportGrade
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * The container an export resolves to, the codecs picked to fit it, and the containers refused before anything runs.
 */
class ContainerChoiceTest {
  private val fixture = PlannerFixture()

  private val opus = AudioEncoderCapability(AudioCodec.Opus, listOf(48_000), 2)
  private val aac = AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2)

  private val everything =
    ContainerSupport(
      writes = setOf(Container.Mp4, Container.Mov, Container.WebM),
      copies = setOf(Container.Mp4, Container.Mov, Container.WebM),
      pick = { _, _, _ -> Container.Mp4 },
    )

  private val vp9Device =
    fixture.device(
      video = listOf(fixture.encoder(VideoCodec.H264), fixture.encoder(VideoCodec.Vp9)),
      audio = listOf(aac, opus),
    )

  @Test
  fun `no container asked writes what the engine picks`() {
    val edit = composition(fixture.clip(audioRate = 48_000))
    val webmForVp9 =
      ContainerSupport(
        writes = setOf(Container.Mp4, Container.WebM),
        copies = setOf(Container.Mp4),
        pick = { video, _, _ -> if (video == VideoCodec.Vp9) Container.WebM else Container.Mp4 },
      )

    outputOf(edit, ExportSpec(videoCodec = VideoCodec.H264), ContainerSupport.Mp4Only).container shouldBe Container.Mp4
    val vp9 = outputOf(edit, ExportSpec(videoCodec = VideoCodec.Vp9), webmForVp9, vp9Device)
    vp9.container shouldBe Container.WebM
    vp9.audioCodec shouldBe AudioCodec.Opus
  }

  @Test
  fun `a copy with no container asked writes mp4 whatever the engine picks`() {
    val edit = composition(fixture.clip())
    val webmAlways =
      ContainerSupport(setOf(Container.Mp4, Container.WebM), setOf(Container.Mp4), { _, _, _ -> Container.WebM })

    val plan = planOf(edit, ExportSpec(), webmAlways)

    plan.path shouldBe ExportPath.Copy
    plan.output.container shouldBe Container.Mp4
  }

  @Test
  fun `a container the engine does not write is refused`() {
    val edit = composition(fixture.clip())

    val refusal = refusalOf(edit, ExportSpec(container = Container.Mov), ContainerSupport.Mp4Only)

    refusal.container shouldBe Container.Mov
    refusal.message shouldBe "This backend does not write Mov files."
  }

  @Test
  fun `h264 named for webm is refused on an engine that writes webm`() {
    val edit = composition(fixture.clip())

    val refusal =
      refusalOf(edit, ExportSpec(videoCodec = VideoCodec.H264, container = Container.WebM), everything, vp9Device)

    refusal.message shouldBe "WebM does not carry H264 video."
  }

  @Test
  fun `aac named for webm is refused`() {
    val edit = composition(fixture.clip(audioRate = 48_000))

    val refusal =
      refusalOf(edit, ExportSpec(audioCodec = AudioCodec.Aac, container = Container.WebM), everything, vp9Device)

    refusal.message shouldBe "WebM does not carry Aac audio."
  }

  @Test
  fun `codecs left on auto are picked among what the container carries`() {
    val edit = composition(fixture.clip(audioRate = 48_000))

    val output = outputOf(edit, ExportSpec(container = Container.WebM), everything, vp9Device)

    output.container shouldBe Container.WebM
    output.videoCodec shouldBe VideoCodec.Vp9
    output.audioCodec shouldBe AudioCodec.Opus
  }

  @Test
  fun `a container that carries no codec the device encodes is refused`() {
    val edit = composition(fixture.clip())

    val refusal = refusalOf(edit, ExportSpec(container = Container.WebM), everything)

    refusal.message shouldBe "WebM carries no codec this device encodes video with."
  }

  @Test
  fun `a copy into a container that cannot carry the source transcodes`() {
    val edit = composition(fixture.clip())

    val plan = planOf(edit, ExportSpec(container = Container.WebM), everything, vp9Device)

    plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
    plan.output.videoCodec shouldBe VideoCodec.Vp9
  }

  @Test
  fun `a copy into a container the engine copies into stays a copy`() {
    val edit = composition(fixture.clip())

    val plan = planOf(edit, ExportSpec(container = Container.Mov), everything)

    plan.path shouldBe ExportPath.Copy
    plan.copyBlockedBy shouldNotContain CopyBlocker.MuxerRefusesSource
    plan.output.container shouldBe Container.Mov
  }

  @Test
  fun `a copy into a container the engine only encodes into transcodes`() {
    val edit = composition(fixture.clip())
    val encodesMov =
      ContainerSupport(setOf(Container.Mp4, Container.Mov), setOf(Container.Mp4), { _, _, _ -> Container.Mp4 })

    val plan = planOf(edit, ExportSpec(container = Container.Mov), encodesMov)

    plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
    plan.output.container shouldBe Container.Mov
  }

  @Test
  fun `an engine limit refuses a container it otherwise writes`() {
    val edit = composition(fixture.clip())
    val limited = ContainerSupport(everything.writes, everything.copies, everything.pick, { _, _, _ -> "too narrow" })

    refusalOf(edit, ExportSpec(container = Container.Mov), limited).message shouldBe "too narrow"
  }

  @Test
  fun `a preview of a container the engine does not write reads the refusal`() {
    val edit = composition(fixture.clip())
    val ask = Ask(ExportSpec(container = Container.WebM), fixture.device(), fixture.infos(edit))

    val grade = fixture.planner().exportGradeOf(edit, ask).shouldBeInstanceOf<ExportGrade.Refused>()

    grade.error.shouldBeInstanceOf<FilmstripError.UnsupportedContainer>().container shouldBe Container.WebM
  }

  @Test
  fun `each container carries its own codecs`() {
    Container.Mov.carries(VideoCodec.Hevc) shouldBe true
    Container.Mov.carries(VideoCodec.Vp9) shouldBe false
    Container.Mp4.carries(VideoCodec.Vp9) shouldBe true
    Container.Mp4.carries(VideoCodec.Vp8) shouldBe false
    Container.WebM.carries(VideoCodec.Av1) shouldBe true
    Container.Mov.carries(AudioCodec.Alac) shouldBe true
    Container.Mov.carries(AudioCodec.Opus) shouldBe false
    Container.Mp4.carries(AudioCodec.Opus) shouldBe true
    Container.WebM.carries(AudioCodec.Vorbis) shouldBe true
    Container.WebM.carries(AudioCodec.None) shouldBe true
  }

  @Test
  fun `each container names its file`() {
    Container.Mp4.fileExtension() shouldBe "mp4"
    Container.Mp4.fileExtension(audioOnly = true) shouldBe "m4a"
    Container.Mov.fileExtension(audioOnly = true) shouldBe "mov"
    Container.WebM.fileExtension() shouldBe "webm"
  }

  private fun planOf(
    edit: Composition,
    spec: ExportSpec,
    containers: ContainerSupport,
    device: DeviceCapabilities = fixture.device(),
  ) = fixture
    .planner(containers = containers)
    .negotiate(edit, Ask(spec, device, fixture.infos(edit)))
    .verdict
    .let { (it as? Verdict.Capable)?.plan ?: it.shouldBeInstanceOf<Verdict.Degraded>().plan }

  private fun outputOf(
    edit: Composition,
    spec: ExportSpec,
    containers: ContainerSupport,
    device: DeviceCapabilities = fixture.device(),
  ) = planOf(edit, spec, containers, device).output

  private fun refusalOf(
    edit: Composition,
    spec: ExportSpec,
    containers: ContainerSupport,
    device: DeviceCapabilities = fixture.device(),
  ) = fixture
    .planner(containers = containers)
    .negotiate(edit, Ask(spec, device, fixture.infos(edit)))
    .verdict
    .shouldBeInstanceOf<Verdict.Incapable>()
    .reasons
    .single()
    .shouldBeInstanceOf<FilmstripError.UnsupportedContainer>()
}

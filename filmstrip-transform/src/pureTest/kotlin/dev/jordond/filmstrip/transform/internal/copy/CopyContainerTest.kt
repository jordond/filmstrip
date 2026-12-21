package dev.jordond.filmstrip.transform.internal.copy

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.negotiation.ContainerSupport
import dev.jordond.filmstrip.transform.internal.negotiation.copyContainer
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class CopyContainerTest {
  private val fixture = PlannerFixture()

  private val everything = ContainerSupport(ALL, ALL)

  private val device =
    fixture.device(
      video = listOf(fixture.encoder(VideoCodec.H264), fixture.encoder(VideoCodec.Vp9)),
      audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2)),
    )

  @Test
  fun `an untouched vp8 source copies into webm where the engine copies into it`() {
    val edit = composition(fixture.clip(codec = "vp8", audioRate = 48_000, audioCodec = "opus"))

    val plan = planOf(edit, ExportSpec(), everything)

    plan.path shouldBe ExportPath.Copy
    plan.output.container shouldBe Container.WebM
  }

  @Test
  fun `an untouched vp8 source is refused by an engine that copies into mp4 only`() {
    val edit = composition(fixture.clip(codec = "vp8", audioRate = 48_000, audioCodec = "opus"))

    val plan = planOf(edit, ExportSpec(), ContainerSupport.Mp4Only)

    plan.path shouldBe ExportPath.Transcode
    plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
  }

  @Test
  fun `a vp8 source copies into an asked webm`() {
    val edit = composition(fixture.clip(codec = "vp8", audioRate = 48_000, audioCodec = "vorbis"))

    val plan = planOf(edit, ExportSpec(container = Container.WebM), everything)

    plan.path shouldBe ExportPath.Copy
    plan.copyBlockedBy shouldNotContain CopyBlocker.MuxerRefusesSource
    plan.output.container shouldBe Container.WebM
  }

  @Test
  fun `a turned vp9 source copies into mp4 with none asked`() {
    val edit = composition(fixture.clip(codec = "vp09", audioRate = 48_000, rotationDegrees = 90))

    val plan = planOf(edit, ExportSpec(), everything)

    plan.path shouldBe ExportPath.Copy
    plan.output.container shouldBe Container.Mp4
  }

  @Test
  fun `a turned vp9 source is not copied into an asked webm`() {
    val edit = composition(fixture.clip(codec = "vp09", audioRate = 48_000, audioCodec = "opus", rotationDegrees = 90))

    val plan = planOf(edit, ExportSpec(container = Container.WebM), everything)

    plan.path shouldBe ExportPath.Transcode
    plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
  }

  @Test
  fun `an upright vp9 source copies into an asked webm`() {
    val edit = composition(fixture.clip(codec = "vp09", audioRate = 48_000, audioCodec = "opus"))

    val plan = planOf(edit, ExportSpec(container = Container.WebM), everything)

    plan.path shouldBe ExportPath.Copy
    plan.output.container shouldBe Container.WebM
  }

  @Test
  fun `a limit on hdr vp9 in webm blocks the copy into it`() {
    val edit = composition(fixture.clip(codec = "vp09", hdr = HdrTransfer.Pq, audioRate = 48_000, audioCodec = "opus"))
    val info = fixture.infos(edit).values.single()
    val limited =
      ContainerSupport(ALL, ALL) { container, video, _, hdr ->
        "no".takeIf { container == Container.WebM && video == VideoCodec.Vp9 && hdr }
      }

    copyContainer(ExportSpec(container = Container.WebM), info, limited, hdr = true).shouldBeNull()
    copyContainer(ExportSpec(container = Container.WebM), info, everything, hdr = true) shouldBe Container.WebM
    copyContainer(ExportSpec(), info, limited, hdr = true) shouldBe Container.Mp4
  }

  @Test
  fun `a source with no video track has no copy container`() {
    val edit = composition(fixture.clip(codec = "vp9", audioRate = 48_000, audioCodec = "opus"))
    val info =
      fixture.infos(edit).getValue(
        edit.tracks
          .single()
          .clips
          .single()
          .source,
      )
    val bare = MediaInfo(info.duration, null, info.audioTracks, info.isExportable)

    copyContainer(ExportSpec(), bare, everything, hdr = false).shouldBeNull()
  }

  @Test
  fun `audio no codec names blocks the copy beside the unnameable blocker`() {
    listOf("pcm_s16le", "ac-3").forEach { name ->
      val edit = composition(fixture.clip(audioRate = 48_000, audioCodec = name))

      val plan = planOf(edit, ExportSpec(), everything)

      plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
      plan.copyBlockedBy shouldContain CopyBlocker.SourceCodecUnnameable
    }
  }

  @Test
  fun `a copy writes the container the grade names`() {
    val edit = composition(fixture.clip(codec = "vp8", audioRate = 48_000, audioCodec = "opus"))
    val info = fixture.infos(edit).values.single()
    val spec = ExportSpec()

    val plan = planOf(edit, spec, everything)

    plan.output.container shouldBe copyContainer(spec, info, everything, hdr = false)
  }

  private fun planOf(
    edit: Composition,
    spec: ExportSpec,
    containers: ContainerSupport,
  ) = fixture
    .planner(containers = containers)
    .negotiate(edit, Ask(spec, device, fixture.infos(edit), undecodable = emptyMap()))
    .verdict
    .let { (it as? Verdict.Capable)?.plan ?: it.shouldBeInstanceOf<Verdict.Degraded>().plan }

  private companion object {
    val ALL: Set<Container> = setOf(Container.Mp4, Container.Mov, Container.WebM)
  }
}

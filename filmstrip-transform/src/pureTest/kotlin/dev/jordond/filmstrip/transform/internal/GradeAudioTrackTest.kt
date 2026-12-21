package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class GradeAudioTrackTest {
  private val fixture = PlannerFixture()
  private val encodesHdr = fixture.device(hdr = true)

  @Test
  fun `a still on an audio track leaves a kept hdr grade alone`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.clip(hdr = HdrTransfer.Pq))),
          Track(listOf(fixture.imageClip()), content = TrackContent.Audio),
        ),
      )

    val resolved = fixture.resolve(edit, ExportSpec(hdr = HdrMode.KeepHdr), device = encodesHdr)

    resolved.hdr shouldBe ResolvedHdr.Keep
    resolved.hdrTransfer shouldBe HdrTransfer.Pq
  }

  @Test
  fun `a still beside an hdr clip on the video track refuses a kept grade with the mixed grade reason`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(hdr = HdrTransfer.Pq), fixture.imageClip()))))

    val verdict = fixture.plan(edit, ExportSpec(hdr = HdrMode.KeepHdr), device = encodesHdr)

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.message shouldContain "do not share one HDR transfer"
    reason.message shouldContain "HdrMode.Auto"
  }

  @Test
  fun `an hdr video on an audio track does not make an sdr edit tone map`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.clip())),
          Track(listOf(fixture.clip(hdr = HdrTransfer.Pq)), content = TrackContent.Audio),
        ),
      )

    val resolved = fixture.resolve(edit, device = encodesHdr)
    val verdict = fixture.plan(edit, device = encodesHdr)

    resolved.hdr shouldBe ResolvedHdr.Keep
    resolved.hdrTransfer shouldBe null
    val adjustments = (verdict as? Verdict.Degraded)?.adjustments.orEmpty()
    adjustments.none { it.kind == AdjustmentKind.HdrToneMapped } shouldBe true
    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }
}

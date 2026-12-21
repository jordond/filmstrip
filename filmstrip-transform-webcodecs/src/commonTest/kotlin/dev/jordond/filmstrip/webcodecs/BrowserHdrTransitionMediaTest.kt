package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.encodesHdr
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.CHROMA_TOLERANCE
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.LUMA_TOLERANCE
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.render.authoredCompositorLightOf
import dev.jordond.filmstrip.webcodecs.internal.render.transitionColourOf
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserHdrTransitionMediaTest {
  @Test
  fun aDissolveBetweenTwoPqClipsMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Pq, Shape.Dissolve) }

  @Test
  fun aDissolveBetweenTwoHlgClipsMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Hlg, Shape.Dissolve) }

  @Test
  fun aFadeThroughAColourOnPqMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Pq, Shape.FadeThrough) }

  @Test
  fun aFadeThroughAColourOnHlgMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Hlg, Shape.FadeThrough) }

  @Test
  fun aFirstClipFadesInFromTheFillOnPqInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Pq, Shape.FadeIn) }

  @Test
  fun aFirstClipFadesInFromTheFillOnHlgInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Hlg, Shape.FadeIn) }

  @Test
  fun aLastClipsTransitionOutOnPqMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Pq, Shape.FadeOut) }

  @Test
  fun aLastClipsTransitionOutOnHlgMixesInDisplayLight() = runTest { assertMixedInLight(HdrTransfer.Hlg, Shape.FadeOut) }

  @Test
  fun aColourPartnerIsMixedAsTheFillsLightOnAKeptGradeAndAsItsCodesOnSdr() {
    transitionColourOf(TARGET, hdr = true).toList() shouldBe authoredCompositorLightOf(TARGET).toList()
    transitionColourOf(TARGET, hdr = false).toList() shouldBe
      floatArrayOf(TARGET.red / MAX_SDR_CODE, TARGET.green / MAX_SDR_CODE, TARGET.blue / MAX_SDR_CODE).toList()
  }

  private enum class Shape { Dissolve, FadeThrough, FadeIn, FadeOut }

  private class Edge(
    val transition: ResolvedTransition,
    val earlier: IntArray,
    val later: IntArray,
    val name: String,
  )

  private class Pure(
    val slot: Long,
    val codes: IntArray,
    val name: String,
  )

  private suspend fun assertMixedInLight(
    transfer: HdrTransfer,
    shape: Shape,
  ) {
    if (!webCodecsFilmstrip().encodesHdr()) return

    val clipA = MediaSource.ofBytes(makeHdrClip(transfer, WIDTH, HEIGHT, FRAMES, RATE) { CLIP_A })
    val clipB = MediaSource.ofBytes(makeHdrClip(transfer, WIDTH, HEIGHT, FRAMES, RATE) { CLIP_B })
    val codesA = sourceCodesOf(clipA, transfer)
    val codesB = sourceCodesOf(clipB, transfer)
    val composition = compositionOf(shape, clipA, clipB)
    val plan = resolve(composition)
    val clips = plan.tracks.first().clips
    val colour = colourCodesOf(TARGET, transfer)
    val fill = colourCodesOf(FILL, transfer)
    val edges =
      when (shape) {
        Shape.Dissolve -> {
          listOf(Edge(clips[1].transitionIn.shouldNotBeNull(), codesA, codesB, "A into B"))
        }
        Shape.FadeThrough -> {
          listOf(
            Edge(clips[0].transitionOut.shouldNotBeNull(), codesA, colour, "A into the colour"),
            Edge(clips[1].transitionIn.shouldNotBeNull(), colour, codesB, "the colour into B"),
          )
        }
        Shape.FadeIn -> {
          listOf(Edge(clips[0].transitionIn.shouldNotBeNull(), fill, codesB, "the fill into B"))
        }
        Shape.FadeOut -> {
          listOf(Edge(clips[0].transitionOut.shouldNotBeNull(), codesA, fill, "A into the fill"))
        }
      }
    val pures =
      buildList {
        val first = edges.first()
        val last = edges.last()
        if (first.transition.slots.first > 0) add(Pure(first.transition.slots.first - 1, first.earlier, "before"))
        if (last.transition.slots.last + 1 < plan.videoSlots) {
          add(Pure(last.transition.slots.last + 1, last.later, "after"))
        }
      }

    val success = exportOf(composition, MediaSink.Uri(""), SPEC)
    success.info.video
      .shouldNotBeNull()
      .hdrTransfer shouldBe transfer
    val frames = decodeTenBitFrames(outputOf(success), transfer)
    frames.size.toLong() shouldBe plan.videoSlots
    val preview = plan.toBrowserPreview(composition)
    try {
      pures.forEach { pure ->
        val where = "$transfer $shape ${pure.name} at slot ${pure.slot}"
        assertNearCodes(frames[pure.slot.toInt()].codesAt(MIDDLE, MIDDLE), pure.codes, "$where exported")
        assertNearCodes(preview.read(pure.slot), pure.codes, "$where previewed")
      }
      edges.forEach { edge ->
        val slots = edge.transition.slots
        val count = (slots.last - slots.first + 1).toInt()
        listOf(slots.first + count / 2, slots.first + 1).forEach { slot ->
          val where = "$transfer $shape ${edge.name} at slot $slot"
          val progress = transitionProgressAt(slot, slots, edge.transition.easing)
          val expected = dissolvedHdrCodes(edge.earlier, edge.later, progress, transfer)
          val rivals =
            mapOf(
              "the signal code mix" to IntArray(3) { dissolvedCode(edge.earlier[it], edge.later[it], progress) },
              "the earlier side" to edge.earlier,
              "the later side" to edge.later,
            )
          rivals.forEach { (name, rival) ->
            withClue("$where: the fixture cannot tell ${rival.toList()} from $name ${expected.toList()}") {
              separated(rival, expected) shouldBe true
            }
          }
          val exported = frames[slot.toInt()].codesAt(MIDDLE, MIDDLE)
          val previewed = preview.read(slot)
          assertNearCodes(exported, expected, "$where exported at $progress")
          assertNearCodes(previewed, expected, "$where previewed at $progress")
          assertNearCodes(previewed, exported, "$where previewed against the export")
        }
      }
    } finally {
      preview.release()
    }
  }

  private fun compositionOf(
    shape: Shape,
    clipA: MediaSource,
    clipB: MediaSource,
  ): Composition {
    val dissolve = Transition(TransitionKind.Dissolve, WINDOW)
    val clips =
      when (shape) {
        Shape.Dissolve -> listOf(Clip(clipA), Clip(clipB).withTransitionIn(dissolve))
        Shape.FadeThrough -> listOf(Clip(clipA), Clip(clipB).withTransitionIn(Transition(FADE_THROUGH, WINDOW)))
        Shape.FadeIn -> listOf(Clip(clipB).withTransitionIn(dissolve))
        Shape.FadeOut -> listOf(Clip(clipA).withTransitionOut(dissolve))
      }
    return Composition(tracks = listOf(Track(clips)), audio = AudioSpec.Remove, fill = Fill.Solid(FILL))
  }

  private suspend fun resolve(composition: Composition): ResolvedComposition =
    webCodecsExportEngine(
      components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      prober = BrowserProber(),
    ).resolve(composition, SPEC)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition

  private suspend fun sourceCodesOf(
    source: MediaSource,
    transfer: HdrTransfer,
  ): IntArray =
    decodeTenBitFrames(source, transfer)
      .firstOrNull()
      .shouldNotBeNull()
      .codesAt(MIDDLE, MIDDLE)

  private fun colourCodesOf(
    color: ArgbColor,
    transfer: HdrTransfer,
  ): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))

  private suspend fun BrowserPreview.read(slot: Long): IntArray {
    val read = codesAt(outputSlotTime(slot, RATE)).shouldNotBeNull()
    val at = ((read.size.height / 2) * read.size.width + read.size.width / 2) * CODES_PER_PIXEL
    return IntArray(CODES_PER_PIXEL) { read.codes[at + it].toInt() }
  }

  private fun assertNearCodes(
    read: IntArray,
    expected: IntArray,
    where: String,
  ) {
    withClue("$where read ${read.toList()} where the shared light mix is ${expected.toList()}") {
      (abs(read[0] - expected[0]) <= LUMA_TOLERANCE) shouldBe true
      (abs(read[1] - expected[1]) <= CHROMA_TOLERANCE) shouldBe true
      (abs(read[2] - expected[2]) <= CHROMA_TOLERANCE) shouldBe true
    }
  }

  private fun separated(
    rival: IntArray,
    expected: IntArray,
  ): Boolean =
    abs(rival[0] - expected[0]) > 2 * LUMA_TOLERANCE ||
      abs(rival[1] - expected[1]) > 2 * CHROMA_TOLERANCE ||
      abs(rival[2] - expected[2]) > 2 * CHROMA_TOLERANCE

  private companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        audioCodec = AudioCodec.None,
        frameRate = RATE,
        hdr = HdrMode.KeepHdr,
      )
    val WINDOW = 400.milliseconds
    const val WIDTH = 64
    const val HEIGHT = 64
    const val FRAMES = 16
    const val MIDDLE = 0.5
    const val CODES_PER_PIXEL = 3
    const val MAX_SDR_CODE = 255f
    val CLIP_A = floatArrayOf(900f, 120f, 40f)
    val CLIP_B = floatArrayOf(40f, 300f, 800f)
    val TARGET = ArgbColor(0xFFD21E96)
    val FILL = ArgbColor(0xFF204060)
    val FADE_THROUGH = TransitionKind.FadeThrough(TARGET)
  }
}

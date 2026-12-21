package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LightMix
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintCodes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintNodes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.mixColourEdge
import dev.jordond.filmstrip.ffmpeg.support.flatCodes
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test

class FfmpegHdrTransitionMixMediaTest {
  private val rate = FrameRate.of(25)

  private val pairs =
    listOf(
      AuthoredColors.MID_GREY to ArgbColor.White,
      AuthoredColors.MID_GREEN to AuthoredColors.MID_GREY,
      ArgbColor.Black to AuthoredColors.MID_GREEN,
    )

  @Test
  fun `a PQ mix lands exactly on the shared light mix at a third and a half and is pure outside its window`() =
    assertMixes(HdrTransfer.Pq)

  @Test
  fun `an HLG mix lands exactly on the shared light mix at a third and a half and is pure outside its window`() =
    assertMixes(HdrTransfer.Hlg)

  private fun assertMixes(transfer: HdrTransfer) {
    val transition = transitionOver(WINDOW)
    val misses =
      MixSide.entries.flatMap { side ->
        pairs.flatMap { (clip, colour) ->
          val frames = framesOf(transfer, transition, side, clip, colour)
          val own = hdrPaintCodes(clip, transfer)
          val partner = hdrPaintCodes(colour, transfer)
          CHECKED.mapNotNull { slot ->
            val progress = transitionProgressAt(slot.toLong(), transition.slots, transition.easing)
            val expected =
              when {
                slot.toLong() !in transition.slots -> own
                side == MixSide.Earlier -> dissolvedHdrCodes(own, partner, progress, transfer)
                else -> dissolvedHdrCodes(partner, own, progress, transfer)
              }
            val read = frames[slot]
            val distance = read.indices.maxOf { abs(read[it] - expected[it]) }
            "$side $clip with $colour slot $slot read ${read.toList()} expected ${expected.toList()} distance $distance"
              .takeIf { distance > 0 }
          }
        }
      }
    withClue(misses.joinToString("\n")) { misses.size shouldBe 0 }
  }

  private fun framesOf(
    transfer: HdrTransfer,
    transition: ResolvedTransition,
    side: MixSide,
    clip: ArgbColor,
    colour: ArgbColor,
  ): List<IntArray> {
    val count = (transition.slots.last + 2).toInt()
    val sidecars = mutableListOf<Sidecar>()
    val graph = FilterGraphBuilder()
    graph.chain(listOf("0:v"), hdrPaintNodes(clip, transfer), "clip")
    val edge = transitionOver(transition.slots, TransitionPartner.Colour(colour))
    graph.mixColourEdge(
      "clip",
      "1:v",
      "mixed",
      edge,
      rate,
      side,
      Size(SIDE, SIDE),
      PIXEL_FORMAT,
      LightMix(transfer, FORMAT, sidecars),
    )
    val built = graph.build("mixed").replace(WINDOW_CLOCK, "0")
    val text =
      sidecars.distinct().fold(
        built,
      ) { graphText, sidecar -> graphText.replace(sidecar.placeholder, written(sidecar)) }
    val source = "color=c=black:s=${SIDE}x$SIDE:r=${rate.numerator}:d=${count.toDouble() / rate.numerator}"
    val command =
      listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-nostdin") +
        listOf("-f", "lavfi", "-i", source, "-f", "lavfi", "-i", source) +
        listOf("-filter_complex", text, "-map", "[mixed]", "-frames:v", "$count") +
        listOf("-f", "rawvideo", "-pix_fmt", PIXEL_FORMAT, "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    val frameBytes = SIDE * SIDE * 3 / 2 * 2
    bytes.size shouldBe frameBytes * count
    return List(count) { flatCodes(bytes.copyOfRange(it * frameBytes, (it + 1) * frameBytes), SIDE) }
  }

  private fun written(sidecar: Sidecar): String {
    val file = Files.createTempFile("mix", ".${sidecar.extension}").toFile().apply { deleteOnExit() }
    file.writeBytes(sidecar.bytes)
    return file.path
  }

  private fun transitionOver(
    slots: LongRange,
    partner: TransitionPartner = TransitionPartner.Colour(ArgbColor.Black),
  ): ResolvedTransition =
    ResolvedTransition(
      kind = TransitionKind.Dissolve,
      window = TimeRange(outputSlotTime(slots.first, rate), outputSlotTime(slots.last + 1, rate)),
      slots = slots,
      easing = Easing.Linear,
      partner = partner,
    )

  private companion object {
    val WINDOW = 2L..7L
    val CHECKED = listOf(1, 2, 3, 4, 7, 8)
    const val SIDE = 16
    const val PIXEL_FORMAT = "yuv420p10le"
    val FORMAT = FilterNode("format", "pix_fmts" to PIXEL_FORMAT)
  }
}

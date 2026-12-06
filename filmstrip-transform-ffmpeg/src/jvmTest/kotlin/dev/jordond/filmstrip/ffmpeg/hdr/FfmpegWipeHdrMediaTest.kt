package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintCodes
import dev.jordond.filmstrip.ffmpeg.support.CombFixture
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FFMPEG_420_CHROMA_FRINGE_PX
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.assertWipeFrame
import dev.jordond.filmstrip.ffmpeg.support.edgeAt
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.moveSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.offsetAt
import dev.jordond.filmstrip.ffmpeg.support.revealsAt
import dev.jordond.filmstrip.ffmpeg.support.wipeSlotsOf
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegWipeHdrMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = COLOR_READ_HDR_SPEC.withFrameRate(FrameRate.of(RATE))
  private val filterFrames = FilterFrames()
  private val toneMapped = ExportSpec(hdr = HdrMode.ToneMapToSdr).withFrameRate(FrameRate.of(RATE))

  @Test
  fun `a kept PQ clip wipes into another at the shared edge with no light mix`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(HdrTransfer.Pq) }

  @Test
  fun `a kept HLG clip wipes into another at the shared edge with no light mix`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(HdrTransfer.Hlg) }

  @Test
  fun `a kept PQ clip wipes in over the fill at the shared edge`() =
    runTest(timeout = TIMEOUT) { assertFillWipe(HdrTransfer.Pq) }

  @Test
  fun `a kept HLG clip wipes in over the fill at the shared edge`() =
    runTest(timeout = TIMEOUT) { assertFillWipe(HdrTransfer.Hlg) }

  @Test
  fun `a kept PQ last clip's transition out wipes the fill in`() =
    runTest(timeout = TIMEOUT) { assertFillOut(HdrTransfer.Pq) }

  @Test
  fun `a kept HLG last clip's transition out wipes the fill in`() =
    runTest(timeout = TIMEOUT) { assertFillOut(HdrTransfer.Hlg) }

  @Test
  fun `a kept PQ wipe and slide beside a dissolve each draw over their own window`() =
    runTest(timeout = TIMEOUT) { assertBesideDissolve(HdrTransfer.Pq) }

  @Test
  fun `a kept HLG wipe and slide beside a dissolve each draw over their own window`() =
    runTest(timeout = TIMEOUT) { assertBesideDissolve(HdrTransfer.Hlg) }

  @Test
  fun `a PQ clip tone mapped to SDR wipes into another at the shared edge`() =
    runTest(timeout = TIMEOUT) {
      val from = TransitionEdge.End
      val first = MediaSource.ofPath(CombFixture.Forward.writeHdr(CLIP_SIZE, RATE, HdrTransfer.Pq).absolutePath)
      val second = MediaSource.ofPath(CombFixture.Across.writeHdr(CLIP_SIZE, RATE, HdrTransfer.Pq).absolutePath)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
        }
      val window =
        filterFrames.engine
          .resolve(composition, toneMapped)
          .shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition.tracks
          .first()
          .clips[1]
          .transitionIn
          .shouldNotBeNull()
      val earlier = filterFrames.planesAt(composition, (window.slots.first - 1).toInt(), toneMapped)
      val later = filterFrames.planesAt(composition, (window.slots.last + 1).toInt(), toneMapped)
      val extent = from.extentIn(CLIP_SIZE)
      val slots = wipeSlotsOf(window, extent)

      listOf(slots.even, slots.odd).forEach { slot ->
        val read = filterFrames.planesAt(composition, slot.toInt(), toneMapped)
        assertWipeFrame(read, earlier, later, from, edgeAt(window, slot, extent), 0, "tone mapped slot $slot")
      }
    }

  private suspend fun assertBesideDissolve(transfer: HdrTransfer) {
    val wipeFrom = TransitionEdge.Start
    val slideFrom = TransitionEdge.Top
    val green = clipOf(AuthoredColors.MID_GREEN, transfer)
    val salmon = clipOf(SALMON, transfer)
    val composition =
      compositionOf {
        clip(green)
        clip(salmon) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        clip(green) { transitionIn(TransitionKind.Wipe(wipeFrom), WINDOW) }
        clip(salmon) { transitionIn(TransitionKind.Slide(slideFrom), WINDOW) }
      }
    val greenCodes = hdrPaintCodes(AuthoredColors.MID_GREEN, transfer)
    val salmonCodes = hdrPaintCodes(SALMON, transfer)

    val read = exported(composition, green, salmon)

    val dissolve = read.clips[1].transitionIn.shouldNotBeNull()
    val slot = (dissolve.slots.first + dissolve.slots.last) / 2
    val progress = transitionProgressAt(slot, dissolve.slots, dissolve.easing)
    val light = dissolvedHdrCodes(greenCodes, salmonCodes, progress, transfer)
    val signal = IntArray(3) { dissolvedCode(greenCodes[it], salmonCodes[it], progress) }
    val mixed = read.frames.codesAt(slot.toInt())
    withClue("the dissolve at slot $slot read ${mixed.toList()} where the light mix is ${light.toList()}") {
      light.indices.maxOf { abs(light[it] - signal[it]) } shouldBeGreaterThan 2 * CODE_TOLERANCE
      light.indices.maxOf { abs(mixed[it] - light[it]) } shouldBeLessThanOrEqual CODE_TOLERANCE
    }
    read.assertWipe(read.clips[2].transitionIn.shouldNotBeNull(), wipeFrom, salmonCodes, greenCodes)
    val slide = read.clips[3].transitionIn.shouldNotBeNull()
    val extent = slideFrom.extentIn(read.frames.size)
    val moves = moveSlotsOf(slide, extent)
    listOf(moves.even, moves.odd).forEach { moved ->
      read.frames.assertLine(moved.toInt(), slideFrom, offsetAt(slide, moved, extent), greenCodes, salmonCodes)
    }
  }

  private suspend fun assertClipWipe(transfer: HdrTransfer) {
    val from = TransitionEdge.Start
    val first = clipOf(AuthoredColors.MID_GREEN, transfer)
    val second = clipOf(SALMON, transfer)
    val composition =
      compositionOf {
        clip(first)
        clip(second) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
      }

    val read = exported(composition, first, second)

    val window = read.clips[1].transitionIn.shouldNotBeNull()
    read.assertWipe(window, from, hdrPaintCodes(AuthoredColors.MID_GREEN, transfer), hdrPaintCodes(SALMON, transfer))
  }

  private suspend fun assertFillWipe(transfer: HdrTransfer) {
    val from = TransitionEdge.Bottom
    val clip = clipOf(AuthoredColors.MID_GREEN, transfer)
    val composition =
      compositionOf {
        clip(clip) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
        fill(Fill.Solid(ArgbColor.White))
      }

    val read = exported(composition, clip)

    val window =
      read.clips
        .first()
        .transitionIn
        .shouldNotBeNull()
    read.assertWipe(
      window,
      from,
      hdrPaintCodes(ArgbColor.White, transfer),
      hdrPaintCodes(AuthoredColors.MID_GREEN, transfer),
    )
  }

  private suspend fun assertFillOut(transfer: HdrTransfer) {
    val from = TransitionEdge.End
    val clip = clipOf(AuthoredColors.MID_GREEN, transfer)
    val composition =
      compositionOf {
        clip(clip) { transitionOut(TransitionKind.Wipe(from), WINDOW) }
        fill(Fill.Solid(ArgbColor.White))
      }

    val read = exported(composition, clip)

    val window =
      read.clips
        .last()
        .transitionOut
        .shouldNotBeNull()
    read.assertWipe(
      window,
      from,
      hdrPaintCodes(AuthoredColors.MID_GREEN, transfer),
      hdrPaintCodes(ArgbColor.White, transfer),
    )
  }

  private fun Read.assertWipe(
    window: ResolvedTransition,
    from: TransitionEdge,
    earlier: IntArray,
    later: IntArray,
  ) {
    withClue("the two sides must differ by more than twice the tolerance") {
      abs(earlier[0] - later[0]) shouldBeGreaterThan 2 * CODE_TOLERANCE
      (0..2).maxOf { abs(earlier[it] - later[it]) } shouldBeGreaterThan 2 * CODE_TOLERANCE
    }
    val extent = from.extentIn(frames.size)
    val slots = wipeSlotsOf(window, extent)
    listOf(slots.even, slots.odd, slots.third).forEach { slot ->
      val edge = edgeAt(window, slot, extent)
      frames.assertLine(slot.toInt(), from, edge, earlier, later)
    }
  }

  private class Read(
    val clips: List<ResolvedClip>,
    val frames: Frames,
  )

  private suspend fun exported(
    composition: Composition,
    vararg sources: MediaSource,
  ): Read {
    val clips =
      fixture
        .plannedLowering(composition, spec, sources.toList())
        .export.composition
        .shouldNotBeNull()
        .tracks
        .first()
        .clips
    val plan = fixture.plannedRun(composition, spec)
    val output = File.createTempFile("filmstrip-hdr-wipe", ".mp4").also { it.delete() }
    fixture.exported(plan, output)
    val frames = Frames(plan.output.size, decoded(output))
    output.delete()
    withClue("the export keeps the clip size") { frames.size shouldBe CLIP_SIZE }
    return Read(clips, frames)
  }

  private fun decoded(file: File): ByteArray {
    val command =
      listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-i", file.absolutePath) +
        listOf("-fps_mode", "passthrough", "-pix_fmt", TEN_BIT, "-f", "rawvideo", "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    return bytes
  }

  private fun clipOf(
    color: ArgbColor,
    transfer: HdrTransfer,
  ): MediaSource {
    val (luma, cb, cr) = hdrPaintCodes(color, transfer)
    val target = File.createTempFile("filmstrip-hdr-flat", ".mkv").also { it.deleteOnExit() }
    val size = "${CLIP_SIZE.width}x${CLIP_SIZE.height}"
    val trc = if (transfer == HdrTransfer.Pq) "smpte2084" else "arib-std-b67"
    val grade = "setparams=range=tv:color_primaries=bt2020:color_trc=$trc:colorspace=bt2020nc"
    val picture = "color=c=black:s=$size:r=$RATE:d=1,format=$TEN_BIT,lutyuv=y=$luma:u=$cb:v=$cr,$grade"
    val tags = listOf("-color_primaries", "bt2020", "-color_trc", trc, "-colorspace", "bt2020nc", "-color_range", "tv")
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) + tags +
        listOf("-c:v", "ffv1", "-pix_fmt", TEN_BIT, target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the flat clip: $log") { process.waitFor() shouldBe 0 }
    return MediaSource.ofPath(target.absolutePath)
  }

  private class Frames(
    val size: Size,
    bytes: ByteArray,
  ) {
    private val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    private val lumaSamples = size.width * size.height
    private val frameSamples = lumaSamples * 3 / 2
    private val chromaSamples = lumaSamples / 4

    private fun at(
      slot: Int,
      offset: Int,
    ): Int = samples.get(slot * frameSamples + offset).toInt() and 0xFFFF

    fun luma(
      slot: Int,
      x: Int,
      y: Int,
    ): Int = at(slot, y * size.width + x)

    fun chroma(
      slot: Int,
      plane: Int,
      column: Int,
      row: Int,
    ): Int = at(slot, lumaSamples + plane * chromaSamples + row * (size.width / 2) + column)

    fun codesAt(slot: Int): IntArray =
      intArrayOf(
        luma(slot, size.width / 2, size.height / 2),
        chroma(slot, 0, size.width / 4, size.height / 4),
        chroma(slot, 1, size.width / 4, size.height / 4),
      )

    fun assertLine(
      slot: Int,
      from: TransitionEdge,
      edge: Int,
      earlier: IntArray,
      later: IntArray,
    ) {
      val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
      val length = if (horizontal) size.width else size.height
      val straddled = mutableSetOf<Int>()
      for (along in 0 until length) {
        val x = if (horizontal) along else size.width / 2
        val y = if (horizontal) size.height / 2 else along
        val expected = if (from.revealsAt(x, y, edge, size)) later else earlier
        withClue("slot $slot from $from at edge $edge: luma ($x,$y)") {
          abs(luma(slot, x, y) - expected[0]) shouldBeLessThanOrEqual CODE_TOLERANCE
        }
      }
      for (along in 0 until length / 2) {
        val column = if (horizontal) along else size.width / 4
        val row = if (horizontal) size.height / 4 else along
        val sides =
          (0..1).flatMap { dy ->
            (0..1).map { dx -> from.revealsAt(2 * column + dx, 2 * row + dy, edge, size) }
          }
        val straddles = sides.toSet().size > 1
        if (straddles) straddled += along
        val accepted =
          when {
            straddles -> listOf(later, earlier)
            sides.first() -> listOf(later)
            else -> listOf(earlier)
          }
        val fits =
          accepted.any { codes ->
            (1..2).all { abs(chroma(slot, it - 1, column, row) - codes[it]) <= CODE_TOLERANCE }
          }
        withClue("slot $slot from $from at edge $edge: chroma ($column,$row)") { fits shouldBe true }
      }
      withClue("slot $slot from $from at edge $edge: an odd threshold splits one chroma sample line") {
        straddled.size shouldBeLessThanOrEqual FFMPEG_420_CHROMA_FRINGE_PX
      }
    }
  }

  private companion object {
    const val RATE = 25
    const val TEN_BIT = "yuv420p10le"
    val WINDOW = 480.milliseconds
    val CLIP_SIZE = Size(322, 194)
    val SALMON = ArgbColor(0xFFE06040.toInt())
  }
}

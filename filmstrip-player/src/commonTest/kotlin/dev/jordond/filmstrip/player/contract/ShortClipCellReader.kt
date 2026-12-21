package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

interface ShortClipBackend : ClipParityBackend {
  suspend fun writtenFrameCount(composition: Composition): Long

  suspend fun sourceAt(rate: FrameRate): MediaSource

  val readsEveryWindow: Boolean get() = false

  suspend fun syncSampleTimes(source: MediaSource): List<Duration>? = null

  fun noSyncSampleAt(
    at: Duration,
    times: List<Duration>,
  ): Nothing = fail("the source holds no sync sample at $at, only at $times")

  fun frameReadLead(rate: FrameRate): Duration = rate.period / 4

  suspend fun forgetStaleSeamExport(composition: Composition): Boolean = false

  val writesHeldTail: Boolean get() = true
}

abstract class ShortClipCellReader(
  backend: ShortClipBackend,
) : ShortClipBackend by backend {
  internal fun assertCell(
    rate: FrameRate = frameRate,
    source: suspend () -> MediaSource = { movingSource() },
    sourceRate: FrameRate = rate,
    build: suspend (MediaSource) -> Cell,
  ) = contractTest(SHORT_CLIP_BUDGET) { scope ->
    val media = source()
    assertRunsAt(media, sourceRate)
    val cell = build(media)
    val references = referencesOf(scope, media, cell.reads.map { it.sourceFrame }.toSet(), sourceRate)
    val shown = mutableMapOf<Long, TestFrame>()
    runSides(
      "file" to { assertFile(media, cell, references, rate) },
      "preview" to { assertPreview(scope, cell, references, shown, rate) },
      "agreement" to { assertAgreement(cell.edit, shown, rate) },
      "seam" to { assertSeam(cell, shown, rate) },
    )
  }

  internal fun readOf(
    placed: PlacedClip,
    slot: Long,
    rate: FrameRate = frameRate,
    sourceRate: FrameRate = rate,
  ): Read =
    Read(
      slot,
      checkNotNull(nearestSourceFrame(sourceFrameTimes(sourceRate), sourceTimeAt(placed, slot, rate))).toLong(),
    )

  internal fun sourceTimeAt(
    placed: PlacedClip,
    slot: Long,
    rate: FrameRate = frameRate,
  ): Duration =
    sourceTimeOfSlot(
      placed.cut.trim.start,
      placed.span.start,
      steadySpeedSteps(placed.cut.speed, Duration.INFINITE),
      slot,
      rate,
      placed.runStart,
    )

  internal fun neighbourReads(run: List<PlacedClip>): List<Read> =
    listOf(
      readOf(run.first(), outputSlotsOf(run.first().span, frameRate).last),
      readOf(run.last(), outputSlotsOf(run.last().span, frameRate).first),
    )

  private suspend fun assertRunsAt(
    source: MediaSource,
    rate: FrameRate,
  ) {
    val probed =
      filmstrip
        .probe(source)
        .shouldBeInstanceOf<ProbeResult.Success>()
        .info.video
    withClue("the source does not run at $rate") { probed?.frameRate shouldBe rate }
  }

  private suspend fun assertFile(
    source: MediaSource,
    cell: Cell,
    references: Map<Long, TestFrame>,
    rate: FrameRate,
  ) {
    val duration = checkNotNull(cell.edit.duration)
    withClue("the frames in the file") {
      writtenFrameCount(cell.edit) shouldBe (cell.writtenFrames ?: videoSlotsOf(duration, rate))
    }
    try {
      assertFileReads(cell, references, rate)
    } catch (stale: AssertionError) {
      if (!cell.joinsClips || !forgetStaleSeamExport(cell.edit)) throw stale
      println("Exporting the cell again after a stale frame: ${stale.message}")
      assertFileReads(cell, references, rate)
    }
    cell.writtenAtSpeed?.let { speed -> assertWrittenLength(source, cell.edit, duration, speed) }
  }

  private suspend fun assertFileReads(
    cell: Cell,
    references: Map<Long, TestFrame>,
    rate: FrameRate,
  ) = cell.reads.forEach { read ->
    val frame = exportFrame(cell.edit, outputSlotTime(read.slot, rate))
    assertSameFrame(references.getValue(read.sourceFrame), frame, read.slot) {
      "the file at slot ${read.slot}, ${closestOf(references, frame)},"
    }
  }

  private suspend fun assertPreview(
    scope: CoroutineScope,
    cell: Cell,
    references: Map<Long, TestFrame>,
    shown: MutableMap<Long, TestFrame>,
    rate: FrameRate,
  ) {
    val duration = checkNotNull(cell.edit.duration)
    val windows = if (readsEveryWindow) (0 until videoSlotsOf(duration, rate)).toList() else emptyList()
    val landed = mutableMapOf<Long, Duration>()
    val engine = createEngine(scope)
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(cell.edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the edit to be presentable") { recorder.lastState.hasComposition }
      recorder.lastState.duration shouldBe duration
      (cell.reads.map { it.slot } + windows).toSet().forEach { slot ->
        val frame = engine.readback.awaitFrame(outputSlotTime(slot, rate))
        shown[slot] = frame.asTestFrame()
        landed[slot] = frame.presentationTime
      }
    }
    cell.reads.forEach { read ->
      val frame = shown.getValue(read.slot)
      val where = "the preview at slot ${read.slot}, landed at ${landed.getValue(read.slot)}"
      assertSameFrame(references.getValue(read.sourceFrame), frame, read.slot) {
        "$where and ${closestOf(references, frame)},"
      }
    }
  }

  private fun closestOf(
    references: Map<Long, TestFrame>,
    frame: TestFrame,
  ): String {
    val (source, comparison) =
      references
        .map { (source, reference) -> source to compareFrames(comparedPart(reference), comparedPart(frame)) }
        .maxBy { (_, comparison) -> comparison.psnrDb }
    return "closest to source frame $source of ${references.keys.sorted()} at $comparison"
  }

  private suspend fun assertSeam(
    cell: Cell,
    shown: Map<Long, TestFrame>,
    rate: FrameRate,
  ) {
    val seam = cell.seam ?: return
    val before = seam.slot - 1
    if (seam.differs) {
      assertFramesDiffer(
        comparedPart(exportFrame(cell.edit, outputSlotTime(before, rate))),
        comparedPart(exportFrame(cell.edit, outputSlotTime(seam.slot, rate))),
        message = "the file shows one frame either side of the seam",
      )
    }
    val previewBefore = shown[before]
    val previewAfter = shown[seam.slot]
    if (seam.differs && previewBefore != null && previewAfter != null) {
      assertFramesDiffer(
        comparedPart(previewBefore),
        comparedPart(previewAfter),
        message = "the preview shows one frame either side of the seam",
      )
    }
    (before - 1..seam.slot + 1).forEach { slot ->
      val time = outputSlotTime(slot, rate)
      assertSameFrame(exportFrame(seam.whole, time), exportFrame(cell.edit, time), slot) {
        "the file at slot $slot, cut at the seam and played as one clip,"
      }
    }
  }

  private suspend fun assertAgreement(
    edit: Composition,
    shown: Map<Long, TestFrame>,
    rate: FrameRate,
  ) {
    shown.forEach { (slot, frame) ->
      val written = exportFrame(edit, outputSlotTime(slot, rate))
      assertSameFrame(written, frame, slot) { "the preview and the file at slot $slot" }
    }
  }

  private fun assertSameFrame(
    expected: TestFrame,
    actual: TestFrame,
    slot: Long,
    what: () -> String,
  ) {
    try {
      assertFramesSimilar(comparedPart(expected), comparedPart(actual), minPsnrDb, minSsimAt(slot))
    } catch (_: AssertionError) {
      assertFramesSimilar(
        expected = comparedPart(expected),
        actual = comparedPart(actual),
        minPsnrDb = minPsnrDb,
        minSsim = minSsimAt(slot),
        message = "${what()} is not the frame it should be",
      )
    }
  }

  private suspend fun referencesOf(
    scope: CoroutineScope,
    source: MediaSource,
    frames: Set<Long>,
    rate: FrameRate,
  ): Map<Long, TestFrame> {
    val run = TimeRange.of(Duration.ZERO, outputSlotTime(frames.max() + 2, rate))
    val plain = Composition(listOf(Track(listOf(Clip(source, run)))))
    val engine = createEngine(scope)
    val references = mutableMapOf<Long, TestFrame>()
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(plain).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the plain clip to be presentable") { recorder.lastState.hasComposition }
      frames.forEach { frame ->
        val at = outputSlotTime(frame, rate) + frameReadLead(rate)
        references[frame] = engine.readback.awaitFrame(at).asTestFrame()
      }
    }
    return references
  }
}

internal val SHORT_CLIP_BUDGET = 3.minutes

internal fun sourceFrameTimes(rate: FrameRate): List<Duration> {
  val frame = rate.period
  return (0..(checkNotNull(MOVING_RUN.duration) / frame).toInt()).map { frame * it }
}

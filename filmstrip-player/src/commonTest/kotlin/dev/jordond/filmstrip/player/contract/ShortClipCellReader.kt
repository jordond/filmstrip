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
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What a backend says about its own file and preview to the short clip contract, on top of its [ClipParityBackend].
 *
 * Each backend implements this once and hands it to every short clip contract class.
 */
interface ShortClipBackend : ClipParityBackend {
  /**
   * How many video samples the file [composition] exports to holds.
   */
  suspend fun writtenFrameCount(composition: Composition): Long

  /**
   * A source running at [rate], with audio and at least a [MOVING_RUN] of picture at the fixture's rate.
   */
  suspend fun sourceAt(rate: FrameRate): MediaSource

  /**
   * Whether every slot of a cell is read through the preview, for a backend whose read opens its own window on the
   * source, which can land elsewhere than a read forward from the head.
   */
  val readsEveryWindow: Boolean get() = false

  /**
   * The presentation times of the sync samples in [source], or null for a backend that cannot read them.
   */
  suspend fun syncSampleTimes(source: MediaSource): List<Duration>? = null

  /**
   * Ends a cell built on a sync sample at [at] in the moving source, which holds its sync samples at [times] only.
   *
   * Fails by default. A backend whose encoder can't write a sync sample there overrides this to skip the cell, naming
   * that encoder's limit.
   */
  fun noSyncSampleAt(
    at: Duration,
    times: List<Duration>,
  ): Nothing = fail("the source holds no sync sample at $at, only at $times")

  /**
   * How far past a source frame's own time a read of a plain clip lands on that frame at [rate].
   *
   * A quarter of a frame, where picking the frame at or before a time and picking the nearest both read it. It names
   * that backend's limit where it overrides this.
   */
  fun frameReadLead(rate: FrameRate): Duration = rate.period / 4

  /**
   * Drops the file [composition] exported to after a cell that joins clips read the wrong frame from it, so the next
   * read exports it again, and says whether it did.
   *
   * False by default, so a wrong frame fails the cell. A backend whose platform now and then hands its export a stale
   * decoded picture at a seam overrides this, naming that limit, and the cell reads one fresh export.
   */
  suspend fun forgetStaleSeamExport(composition: Composition): Boolean = false

  /**
   * Whether the file holds the primary's last frame over the slots a longer track runs past it, and the preview with
   * it.
   *
   * A backend that writes no frame there overrides this and names that limit, and its file then holds the primary's
   * own slots alone.
   */
  val writesHeldTail: Boolean get() = true
}

/**
 * Reads one short clip cell on a backend, the file, the preview and how the two agree, each slot against the source
 * frame [nearestSourceFrame] picks for its [sourceTimeOfSlot].
 *
 * A slot the planner says a clip covers holds exactly one frame, in the preview and in the file, on every backend. The
 * cells are split by theme across [ShortClipSlotContractTest], [ShortClipEverySlotContractTest],
 * [ShortClipTieContractTest] and [ShortClipOffGridContractTest], so a backend runs each class and every cell with it.
 * Each test is one edit named for its cell, runs every side of it here, and reports each side that failed.
 *
 * Camel case test names, for the reason [PlayerEngineContractTest] gives.
 */
abstract class ShortClipCellReader(
  backend: ShortClipBackend,
) : ShortClipBackend by backend {
  /**
   * Runs the cell [build] makes from [source], on a grid of [rate] from a source running at [sourceRate].
   */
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

  /**
   * The read of [slot] in [placed], the frame of a source at [sourceRate] nearest that slot's source time on a grid of
   * [rate].
   */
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

  /**
   * The source time [slot] shows in [placed] on a grid of [rate].
   */
  internal fun sourceTimeAt(
    placed: PlacedClip,
    slot: Long,
    rate: FrameRate = frameRate,
  ): Duration =
    sourceTimeOfSlot(
      placed.cut.trim.start,
      placed.span.start,
      placed.cut.speed,
      slot,
      rate,
      placed.runStart,
    )

  /**
   * The read of the last slot of the first clip of [run] and of the first slot of its last.
   */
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
    val closest = closestOf(references, frame)
    assertSameFrame(references.getValue(read.sourceFrame), frame, read.slot, "the file at slot ${read.slot}, $closest,")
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
      val closest = closestOf(references, frame)
      assertSameFrame(references.getValue(read.sourceFrame), frame, read.slot, "$where and $closest,")
    }
  }

  // Which of the cell's source frames [frame] reads closest to, so a wrong frame is named.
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

  // The slots either side of the seam show different frames, in the file and the preview, and the file reads as the
  // same run played as one clip over the slots around the seam.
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
      assertSameFrame(
        exportFrame(seam.whole, time),
        exportFrame(cell.edit, time),
        slot,
        "the file at slot $slot, cut at the seam and played as one clip,",
      )
    }
  }

  private suspend fun assertAgreement(
    edit: Composition,
    shown: Map<Long, TestFrame>,
    rate: FrameRate,
  ) {
    shown.forEach { (slot, frame) ->
      val written = exportFrame(edit, outputSlotTime(slot, rate))
      assertSameFrame(written, frame, slot, "the preview and the file at slot $slot")
    }
  }

  private fun assertSameFrame(
    expected: TestFrame,
    actual: TestFrame,
    slot: Long,
    what: String,
  ) = assertFramesSimilar(
    expected = comparedPart(expected),
    actual = comparedPart(actual),
    minPsnrDb = minPsnrDb,
    minSsim = minSsimAt(slot),
    message = "$what is not the frame it should be",
  )

  // Each source frame as a plain clip of the source shows it, read through [frameReadLead].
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

/**
 * How long one short clip cell may run, every side of it included.
 */
internal val SHORT_CLIP_BUDGET = 3.minutes

/**
 * Every frame of a source at [rate] that holds a [MOVING_RUN] of picture, on its own time.
 */
internal fun sourceFrameTimes(rate: FrameRate): List<Duration> {
  val frame = rate.period
  return (0..(checkNotNull(MOVING_RUN.duration) / frame).toInt()).map { frame * it }
}

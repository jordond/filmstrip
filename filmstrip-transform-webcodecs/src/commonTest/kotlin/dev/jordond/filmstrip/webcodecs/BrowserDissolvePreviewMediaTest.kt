package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserDissolvePreviewMediaTest : BrowserPreviewCase() {
  @Test
  fun aMiddleWindowSlotEqualsTheExportAndTheSharedMix() =
    runTest {
      val run = twoClips()

      try {
        val slot = run.edge(1).slots.first + MIDDLE_OF_FIVE
        run.assertShownEqualsExport(slot, "the middle")
        run.assertShownIsTheSharedMix(1, slot, "the middle")
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun anExactSeekToTheFirstMiddleAndLastWindowSlotsEqualsTheExport() =
    runTest {
      val run = twoClips()

      try {
        val edge = run.edge(1)
        run.assertShownEqualsExport(edge.slots.first, "first")
        run.assertShownEqualsExport(edge.slots.first + MIDDLE_OF_FIVE, "middle")
        run.assertShownEqualsExport(edge.slots.last, "last")
        run.assertShownIsTheSharedMix(1, edge.slots.last, "last")
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun incomingFramesAreBufferedBeforeTheWindowAndItsFirstSlotOpensNoReadbackSampler() =
    runTest {
      val run = twoClips()
      val control = previewOf(Composition(tracks = listOf(Track(listOf(Clip(clipA())))), audio = AudioSpec.Remove))

      try {
        val first = run.edge(1).slots.first
        control.fillAhead(run.timeOf(first - FEW))
        run.preview.fillAhead(run.timeOf(first - FEW))

        withClue("the incoming clip was not decoded ahead of its window") {
          (run.preview.buffered > control.buffered) shouldBe true
        }
        run.preview.readbackSamplerCount shouldBe 0
        run.assertShownEqualsExport(first, "the first slot")
        run.preview.readbackSamplerCount shouldBe 0
      } finally {
        control.release()
        run.preview.release()
      }
    }

  @Test
  fun aFlushInsideTheWindowClosesEveryFrameBothSidesOpened() =
    runTest {
      val run = twoClips()

      try {
        val middle = run.edge(1).slots.first + MIDDLE_OF_FIVE
        run.preview.fillAhead(run.timeOf(middle))
        run.assertShownEqualsExport(middle, "before the flush")
        withClue("nothing was decoded ahead") { (run.preview.openedFrames > 0) shouldBe true }

        run.preview.flush()

        run.preview.buffered shouldBe 0
        run.preview.closedFrames shouldBe run.preview.openedFrames
        run.assertShownEqualsExport(middle, "after the flush")
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun releasingInsideTheWindowClosesEveryFrameBothSidesOpened() =
    runTest {
      val run = twoClips()
      val middle = run.edge(1).slots.first + MIDDLE_OF_FIVE

      run.preview.fillAhead(run.timeOf(middle))
      run.assertShownEqualsExport(middle, "before the release")
      withClue("nothing was decoded ahead") { (run.preview.openedFrames > 0) shouldBe true }

      run.preview.release()

      run.preview.buffered shouldBe 0
      run.preview.closedFrames shouldBe run.preview.openedFrames
    }

  @Test
  fun aPauseInsideThePreSeatLeavesTheWindowEmpty() =
    runTest {
      val run = twoClips()

      try {
        val filling = launch { run.preview.fillAhead(run.timeOf(run.edge(1).slots.first - FEW)) }
        yield()
        run.preview.flush()
        filling.join()

        run.preview.buffered shouldBe 0
        run.preview.closedFrames shouldBe run.preview.openedFrames
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun aRelaxedSeekIntoTheWindowLandsInsideItAndShowsTheExportsFrameThere() =
    runTest {
      val run = twoClips(keyed = true)

      try {
        val edge = run.edge(1)
        for (slot in edge.slots) {
          val position = run.timeOf(slot)
          val landed = run.preview.syncSampleAt(position)
          val landedSlot = outputSlotOf(landed, RATE)

          withClue("a relaxed seek to $position landed on $landed before the window opens") {
            (landedSlot >= edge.slots.first) shouldBe true
          }
          withClue("a relaxed seek to $position landed on $landed after it") { (landed <= position) shouldBe true }
          run.assertShownEqualsExport(landedSlot, "the landing of $position")
        }
        val late = run.preview.syncSampleAt(run.timeOf(edge.slots.last))
        withClue("the fixture never lands past the window's first slot") {
          (late > run.timeOf(edge.slots.first)) shouldBe true
        }
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun aTransitionOutOnTheIncomingClipShowsTheExportsTailSlots() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val tail = Transition(TransitionKind.Dissolve, TAIL)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(clipA()), Clip(clipB()).withTransitionIn(fade).withTransitionOut(tail)))),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val run = runOf(composition)

      try {
        val out =
          run.plan.tracks
            .first()
            .clips[1]
            .transitionOut
            .shouldNotBeNull()
        run.assertShownEqualsExport(run.edge(1).slots.first + MIDDLE_OF_FIVE, "the window before the tail")
        run.assertShownEqualsExport(out.slots.first + 1, "the middle of the tail")
        run.assertShownEqualsExport(out.slots.last, "the last slot of the tail")
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun aLoopingPrimaryDissolvesBetweenItsPasses() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, LOOP_WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(clipA()).withTransitionIn(fade)), looping = true),
              Track(listOf(Clip(clipC(BED_FRAMES))), content = TrackContent.Audio),
            ),
          audio = AudioSpec.Remove,
        )
      val run = runOf(composition)

      try {
        withClue("the loop laid ${run.passes} passes") { (run.passes >= 3) shouldBe true }
        for (into in 1 until run.passes) {
          val slot = run.edge(into).slots.first + 1
          run.assertShownEqualsExport(slot, "the pass joining at $into")
          run.assertShownIsTheSharedMix(into, slot, "the pass joining at $into")
        }
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun twoAdjacentDissolvesPlayThroughBothWindowsWithoutAReadbackSampler() =
    runTest {
      val run = adjacentDissolves(clips = 3, frames = FRAMES, window = WINDOW)

      try {
        run.play()
        run.assertShownIsTheSharedMix(2, run.edge(2).slots.first + MIDDLE_OF_FIVE, "the second window")
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun everyClipTheLookAheadCoversIsSeatedAcrossThreeAdjacentDissolves() =
    runTest {
      val run = adjacentDissolves(clips = 4, frames = SHORT, window = TAIL)

      try {
        run.play()
        for (into in 1 until run.passes) {
          run.assertShownIsTheSharedMix(into, run.edge(into).slots.first + 1, "the window into $into")
        }
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun aFlushAndAReleaseAfterTheNextWindowIsSeatedCloseEveryFrame() =
    runTest {
      val run = adjacentDissolves(clips = 3, frames = FRAMES, window = WINDOW)
      val second = run.edge(2).slots.first

      try {
        run.preview.fillAhead(run.timeOf(second - 1))
        run.assertShownEqualsExport(second, "the second window before the flush")
        run.preview.readbackSamplerCount shouldBe 0

        run.preview.flush()

        run.preview.buffered shouldBe 0
        run.preview.closedFrames shouldBe run.preview.openedFrames

        run.preview.fillAhead(run.timeOf(second - 1))
        withClue("nothing was decoded ahead after the flush") { (run.preview.buffered > 0) shouldBe true }
      } finally {
        run.preview.release()
      }
      run.preview.buffered shouldBe 0
      run.preview.closedFrames shouldBe run.preview.openedFrames
    }

  @Test
  fun aPlainCutStillPlaysWhileTheNextClipIsSeatedAhead() =
    runTest {
      val composition =
        Composition(tracks = listOf(Track(listOf(Clip(clipA()), Clip(clipB())))), audio = AudioSpec.Remove)
      val run = runOf(composition)

      try {
        val cutSlot =
          outputSlotOf(
            run.plan.tracks
              .first()
              .clips[1]
              .span.start,
            RATE,
          )
        run.preview.fillAhead(run.timeOf(cutSlot - FEW))

        run.assertShownEqualsExport(cutSlot - 1, "the slot before the cut")
        run.assertShownEqualsExport(cutSlot, "the cut")
        run.assertShownEqualsExport(cutSlot + FEW, "after the cut")
        run.preview.readbackSamplerCount shouldBe 0
      } finally {
        run.preview.release()
      }
    }

  @Test
  fun theNextClipIsSeatedOnlyOnceItsFirstSlotIsInsideTheLookAhead() =
    runTest {
      val long =
        Composition(tracks = listOf(Track(listOf(Clip(clipA(LONG)), Clip(clipB(LONG))))), audio = AudioSpec.Remove)
      val alone = Composition(tracks = listOf(Track(listOf(Clip(clipA(LONG))))), audio = AudioSpec.Remove)
      val preview = previewOf(long)
      val control = previewOf(alone)

      try {
        preview.fillAhead(Duration.ZERO)
        control.fillAhead(Duration.ZERO)
        preview.buffered shouldBe control.buffered

        val near = outputSlotTime(LONG - FEW, RATE)
        preview.fillAhead(near)
        control.fillAhead(near)
        withClue("the next clip was not seated ahead of the cut") {
          (preview.buffered > control.buffered) shouldBe true
        }
      } finally {
        preview.release()
        control.release()
      }
    }

  private inner class Run(
    val plan: ResolvedComposition,
    val preview: BrowserPreview,
    val frames: List<OutputFrame>,
    val decoded: List<List<OutputFrame>>,
  ) {
    val passes: Int get() =
      plan.tracks
        .first()
        .clips.size

    fun edge(into: Int): ResolvedTransition =
      plan.tracks
        .first()
        .clips[into]
        .transitionIn
        .shouldNotBeNull()

    fun timeOf(slot: Long): Duration = outputSlotTime(slot, RATE)

    suspend fun play() {
      for (slot in 0 until frames.size.toLong()) {
        if (slot % FILL_EVERY == 0L) preview.fillAhead(timeOf(slot))
        assertShownEqualsExport(slot, "playing")
        withClue("slot $slot opened a read-back sampler") { preview.readbackSamplerCount shouldBe 0 }
      }
    }

    suspend fun assertShownEqualsExport(
      slot: Long,
      where: String,
    ) {
      val shown = preview.frameAt(timeOf(slot)).shouldNotBeNull().at(MIDDLE, MIDDLE)
      val exported = frames[slot.toInt()].at(MIDDLE, MIDDLE)
      withClue("$where: the preview showed $shown at slot $slot where the export wrote $exported") {
        shown.isNear(exported, ENCODE) shouldBe true
      }
    }

    suspend fun assertShownIsTheSharedMix(
      into: Int,
      slot: Long,
      where: String,
    ) {
      val edge = edge(into)
      val weight = transitionProgressAt(slot, edge.slots, edge.easing)
      val expected = dissolvedRgb(sourceRead(into - 1, slot), sourceRead(into, slot), weight)
      val shown = preview.frameAt(timeOf(slot)).shouldNotBeNull().at(MIDDLE, MIDDLE)
      withClue("$where: slot $slot showed $shown where the shared mix at $weight is $expected") {
        shown.isNear(expected, ENCODE) shouldBe true
      }
    }

    private fun sourceRead(
      clipIndex: Int,
      slot: Long,
    ): Rgb {
      val clip = plan.tracks.first().clips[clipIndex]
      val source = decoded[clip.sourceIndex]
      val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, RATE, clip.runStart)
      val index = nearestSourceFrame(source.map { it.timestampUs.microseconds }, time).shouldNotBeNull()
      return source[index].at(MIDDLE, MIDDLE)
    }
  }

  private suspend fun twoClips(keyed: Boolean = false): Run {
    val fade = Transition(TransitionKind.Dissolve, WINDOW)
    val incoming = if (keyed) Clip(keyedClipB(), trim = TimeRange.from(KEY_TRIM)) else Clip(clipB())
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(clipA()), incoming.withTransitionIn(fade)))),
        audio = AudioSpec.Remove,
      )
    return runOf(composition)
  }

  private suspend fun adjacentDissolves(
    clips: Int,
    frames: Int,
    window: Duration,
  ): Run {
    val fade = Transition(TransitionKind.Dissolve, window)
    val sources = listOf(clipA(frames), clipB(frames), clipC(frames))
    val laid = List(clips) { index -> Clip(sources[index % sources.size]) }
    val composition =
      Composition(
        tracks = listOf(Track(listOf(laid.first()) + laid.drop(1).map { it.withTransitionIn(fade) })),
        audio = AudioSpec.Remove,
      )
    return runOf(composition)
  }

  private suspend fun runOf(composition: Composition): Run {
    val plan = resolve(composition, RATE)
    val preview = plan.toBrowserPreview(composition)
    val frames = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)))
    val decoded =
      composition.tracks
        .first()
        .clips
        .map { decodeFrames(it.source) }
    return Run(plan, preview, frames, decoded)
  }

  private suspend fun clipA(frames: Int = FRAMES): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, frames, RATE) { index, _ -> colourA(index) })

  private suspend fun clipB(frames: Int = FRAMES): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, frames, RATE) { index, _ -> colourB(index) })

  private suspend fun clipC(frames: Int = FRAMES): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, frames, RATE) { index, _ -> colourC(index) })

  private suspend fun keyedClipB(): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, RATE, KEYED) { index, _ -> colourB(index) })

  private companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.None,
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        frameRate = RATE,
      )
    val WINDOW = 200.milliseconds
    val LOOP_WINDOW = 120.milliseconds
    val TAIL = 120.milliseconds
    val KEY_TRIM = 160.milliseconds
    const val KEYED = 0.12
    const val FRAMES = 10
    const val LONG = 40
    const val SHORT = 6
    const val FILL_EVERY = 4L
    const val BED_FRAMES = 40
    const val FEW = 3L
    const val MIDDLE = 0.5
    const val MIDDLE_OF_FIVE = 2L
    const val ENCODE = 4
    const val STEP = 26
    const val FIRST = 8
    val FILL = ArgbColor(0xFF204060)

    fun colourA(index: Int) = Rgb(FIRST + STEP * index, 242 - STEP * index, 20)

    fun colourB(index: Int) = Rgb(20, FIRST + STEP * index, 242 - STEP * index)

    fun colourC(index: Int) = Rgb(242 - STEP * index, 20, FIRST + STEP * index)
  }
}

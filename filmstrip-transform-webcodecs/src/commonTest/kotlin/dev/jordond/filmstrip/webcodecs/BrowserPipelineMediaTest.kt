@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.diagnostics.CodecRole
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserPipeline
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.FrameStream
import dev.jordond.filmstrip.webcodecs.internal.PipelineResult
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.browserRenderOf
import dev.jordond.filmstrip.webcodecs.internal.failure.CodecSite
import dev.jordond.filmstrip.webcodecs.internal.failure.webCodecsFailure
import dev.jordond.filmstrip.webcodecs.internal.interop.muxAudioCodecKey
import dev.jordond.filmstrip.webcodecs.internal.verify
import dev.jordond.filmstrip.webcodecs.internal.verifyAudio
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserPipelineMediaTest {
  @Test
  fun aRunEncodesEverySlotThePlanCountedOnTheSharedGrid() =
    runTest {
      val render = renderOf(compositionOf(makeClip(frames = FRAMES)))

      val (result, progress) = runAndRecord(render)

      result.encodedFrames shouldBe render.estimatedFrames
      progress.map { it.first } shouldBe (1L..render.estimatedFrames).toList()
      progress.map { it.second } shouldBe (0L until render.estimatedFrames).map(render::slotUs)
      result.file
        .verify()
        .shouldNotBeNull()
        .decodedFrames shouldBe result.encodedFrames
    }

  @Test
  fun aLateTrackEncodesItsLeadAheadOfTheClip() =
    runTest {
      val start = outputSlotTime(LEAD_SLOTS, FrameRate.of(FRAME_RATE))
      val render = renderOf(compositionOf(makeClip(frames = FRAMES), start = start))

      val (result, progress) = runAndRecord(render)

      render.leadFrames shouldBe outputSlotOf(start, FrameRate.of(FRAME_RATE))
      withClue("the lead was ${render.leadFrames} slots") {
        (render.leadFrames in 1 until render.estimatedFrames) shouldBe true
      }
      result.encodedFrames shouldBe render.estimatedFrames
      progress[(render.leadFrames - 1).toInt()].second shouldBe render.slotUs(render.leadFrames - 1)
      progress[render.leadFrames.toInt()].second shouldBe render.slotUs(render.leadFrames)
      result.file
        .verify()
        .shouldNotBeNull()
        .decodedFrames shouldBe result.encodedFrames
    }

  @Test
  fun aRunThatStopsBetweenFramesEncodesNoFurther() =
    runTest {
      val render = renderOf(compositionOf(makeClip(frames = FRAMES)))
      var reported = 0L

      val sources = SourceCache()
      try {
        assertFailsWith<Stopped> {
          BrowserPipeline(render, sources).run { count, _ ->
            reported = count
            if (count == STOP_AT) throw Stopped()
          }
        }
      } finally {
        sources.close()
      }

      reported shouldBe STOP_AT
    }

  @Test
  fun aRunCancelledDuringItsFirstDecodeClosesTheStream() =
    runTest {
      val render = renderOf(compositionOf(makeClip(frames = FRAMES)))
      val pulled = CompletableDeferred<Unit>()
      var closes = 0
      val stream =
        FrameStream(
          stubIterator(
            next = {
              pulled.complete(Unit)
              pendingStep()
            },
            close = {
              closes++
              resolvedStep(true, null)
            },
          ),
        ) { it.close() }

      val sources = SourceCache()
      try {
        val job = launch { BrowserPipeline(render, sources) { stream }.run { _, _ -> } }
        pulled.await()
        job.cancelAndJoin()
      } finally {
        sources.close()
      }

      closes shouldBe 1
    }

  @Test
  fun aRunWhoseFirstDecodeFailsClosesTheStream() =
    runTest {
      val render = renderOf(compositionOf(makeClip(frames = FRAMES)))
      var closes = 0
      val stream =
        FrameStream(
          stubIterator(
            next = { rejectedStep("the decoder gave up") },
            close = {
              closes++
              resolvedStep(true, null)
            },
          ),
        ) { it.close() }

      val sources = SourceCache()
      try {
        assertFailsWith<Throwable> { BrowserPipeline(render, sources) { stream }.run { _, _ -> } }
      } finally {
        sources.close()
      }

      closes shouldBe 1
    }

  @Test
  fun aChainOfDissolvesNeverHoldsMoreThanTwoStreamsOpen() =
    runTest {
      val render = renderOf(dissolvingOf(3))
      val streams = CountedStreams()

      val result = runWith(render, streams)

      streams.opened shouldBe 3
      streams.peak shouldBe 2
      streams.live shouldBe 0
      result.encodedFrames shouldBe render.estimatedFrames
    }

  @Test
  fun aRunCancelledInsideTheWindowClosesBothStreams() =
    runTest {
      val render = renderOf(dissolvingOf(2))
      val window =
        render.clips[1]
          .transitionIn
          .shouldNotBeNull()
          .slots
      val streams = CountedStreams()
      val inside = CompletableDeferred<Unit>()
      val sources = SourceCache()

      try {
        val job =
          launch {
            BrowserPipeline(render, sources) { streams.open() }.run { _, outputUs ->
              if (outputUs >= render.slotUs(window.first + 1)) {
                inside.complete(Unit)
                awaitCancellation()
              }
            }
          }
        inside.await()
        streams.live shouldBe 2
        job.cancelAndJoin()
      } finally {
        sources.close()
      }

      streams.opened shouldBe 2
      streams.live shouldBe 0
    }

  @Test
  fun aFailureOnTheSecondStreamsFirstFrameClosesBothAndNamesTheDecoder() =
    runTest {
      val render = renderOf(dissolvingOf(2))
      val streams = CountedStreams(failingOpen = 2)

      val thrown = assertFailsWith<Throwable> { runWith(render, streams) }

      webCodecsFailure(thrown).codecRole shouldBe CodecRole.Decoder
      streams.opened shouldBe 2
      streams.live shouldBe 0
    }

  @Test
  fun aSolidSideOpensNoStreamOfItsOwn() =
    runTest {
      val solid = MediaSource.Solid(ArgbColor(0xFFE6B428), SOLID_LENGTH)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.ofBytes(makeClip(frames = FRAMES))),
                  Clip(solid, effects = listOf(Invert())).withTransitionIn(Transition(TransitionKind.Dissolve, WINDOW)),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val render = renderWithSolids(composition, solid)
      val streams = CountedStreams()

      val result = runWith(render, streams)

      streams.opened shouldBe 1
      streams.peak shouldBe 1
      streams.live shouldBe 0
      result.encodedFrames shouldBe render.estimatedFrames
    }

  private suspend fun dissolvingOf(clips: Int): Composition {
    val fade = Transition(TransitionKind.Dissolve, WINDOW)
    val sources = List(clips) { MediaSource.ofBytes(makeClip(frames = FRAMES)) }
    return Composition(
      tracks =
        listOf(
          Track(
            sources.mapIndexed { index, source ->
              if (index ==
                0
              ) {
                Clip(source)
              } else {
                Clip(source).withTransitionIn(fade)
              }
            },
          ),
        ),
      audio = AudioSpec.Remove,
    )
  }

  private suspend fun renderWithSolids(
    composition: Composition,
    solid: MediaSource.Solid,
  ): BrowserRender {
    val browser = BrowserProber()
    val prober =
      object : SourceProber {
        override suspend fun read(source: MediaSource): SourceRead =
          if (source === solid) SourceRead.Read(solidMediaInfoOf(solid)) else browser.read(source)
      }
    val resolved =
      webCodecsExportEngine(
        components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
        prober = prober,
      ).resolve(composition, autoAudioSpec())
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition
    return browserRenderOf(resolved, composition)
  }

  private suspend fun runWith(
    render: BrowserRender,
    streams: CountedStreams,
  ): PipelineResult {
    val sources = SourceCache()
    try {
      return BrowserPipeline(render, sources) { streams.open() }.run { _, _ -> }
    } finally {
      sources.close()
    }
  }

  private class CountedStreams(
    private val failingOpen: Int = 0,
  ) {
    var opened = 0
    var live = 0
    var peak = 0

    fun open(): FrameStream {
      opened++
      live++
      peak = maxOf(peak, live)
      val fails = opened == failingOpen
      var index = 0
      return FrameStream(
        stubIterator(
          next = { if (fails) rejectedStep("the decoder gave up") else resolvedStep(false, greyFrame(index++)) },
          close = {
            live--
            resolvedStep(true, null)
          },
        ),
        CodecSite(CodecRole.Decoder, "vp09.00.10.08"),
      ) { it.close() }
    }
  }

  @Test
  fun anAudioOnlyRunMixesWithoutReportingProgress() =
    runTest {
      val composition = compositionOf(makeClipWithAudio(frames = FRAME_RATE), audio = AudioSpec.AudioOnly)
      val render = renderOf(composition, autoAudioSpec())

      val (result, progress) = runAndRecord(render)

      result.encodedFrames shouldBe 0L
      withClue("an audio-only run reported $progress") { progress.isEmpty() shouldBe true }
      val verified = withClue("the audio-only file did not read back") { result.file.verifyAudio().shouldNotBeNull() }
      verified.video.shouldBeNull()
      verified.audio.shouldNotBeNull().codec shouldBe muxAudioCodecKey(plannedAudioOf(composition, autoAudioSpec()))
    }

  private suspend fun runAndRecord(render: BrowserRender): Pair<PipelineResult, List<Pair<Long, Double>>> {
    val progress = mutableListOf<Pair<Long, Double>>()
    val sources = SourceCache()
    try {
      val result = BrowserPipeline(render, sources).run { count, outputUs -> progress += count to outputUs }
      return result to progress
    } finally {
      sources.close()
    }
  }

  private fun compositionOf(
    bytes: ByteArray,
    start: Duration = Duration.ZERO,
    audio: AudioSpec = AudioSpec.Remove,
  ): Composition =
    Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))), start = start)), audio = audio)

  private class Stopped : Exception("stopped")

  private companion object {
    const val FRAMES = 12
    const val FRAME_RATE = 30
    const val LEAD_SLOTS = 4L
    const val STOP_AT = 3L
    val WINDOW = 150.milliseconds
    val SOLID_LENGTH = 400.milliseconds
  }
}

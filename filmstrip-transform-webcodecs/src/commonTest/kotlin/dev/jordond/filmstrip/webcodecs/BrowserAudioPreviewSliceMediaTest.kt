@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.OfflineAudioContext
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import io.kotest.matchers.floats.plusOrMinus as floatPlusOrMinus

@OptIn(ExperimentalFilmstripApi::class)
class BrowserAudioPreviewSliceMediaTest : BrowserAudioPreviewCase() {
  @Test
  fun slicesOfASpedClipJoinWithNoClickOrGap() =
    runTest {
      listOf(1.0 / 32.0, 0.7, 1.5, 32.0).forEach { speed ->
        val source = MediaSource.ofBytes(makeClipWithAudio(frames = if (speed > 10.0) 480 else 30))
        val clip = spedClip(source, speed, end = if (speed > 10.0) 16.seconds else 1.seconds)

        val slices = scheduledFrom(clip, Duration.ZERO, pumps = 2)

        withClue("at speed $speed") {
          slices.zipWithNext().forEach { (before, after) ->
            after.opensAtSeconds shouldBe
              ((before.opensAtSeconds + before.frames.toDouble() / RATE) plusOrMinus JOIN_TOLERANCE_SECONDS)
          }
          val samples = slices.joined()
          val largest = (1 until samples.size).maxOf { abs(samples[it] - samples[it - 1]) }
          withClue("the largest step was $largest") { (largest < MAX_STEP) shouldBe true }
        }
      }
    }

  @Test
  fun everySliceOfASpedClipAddsUpToTheSharedOutputLength() =
    runTest {
      val clip = spedClip(steppedSource(), speed = 1.5)

      val slices = scheduledFrom(clip, Duration.ZERO, pumps = 20)

      slices.sumOf { it.frames } shouldBe
        audioFramesOf(clip.speed.outputLength, RATE).toInt()
    }

  @Test
  fun aClipAtSpeedOneIsNeverStretched() =
    runTest {
      val clip = spedClip(steppedSource(), speed = 1.0)

      scheduledFrom(clip, Duration.ZERO, pumps = 2).shouldBeEmpty()
    }

  @Test
  fun aFadeAcrossThreeSlicesIsScheduledAsItsOwnCurve() =
    runTest {
      val gain =
        ResolvedGain(
          listOf(GainSegment(Duration.ZERO, FADE, 0f, 1f), GainSegment(FADE, STEPPED_LENGTH, 1f, 1f)),
        )
      val clip = spedClip(steppedSource(), speed = 1.0, gain = gain)

      val given = gainsGiven(listOf(clip), pumps = 1)

      given.size shouldBe 3
      given.forEach { it.assertFollows() }
      given.forEach { (it.curve.isConstant) shouldBe false }
    }

  @Test
  fun aFadeThroughDipIsScheduledAsItsOwnCurve() =
    runTest {
      val gain =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, DIP_DOWN, 1f, 0f),
            GainSegment(DIP_DOWN, DIP_UP, 0f, 1f),
            GainSegment(DIP_UP, STEPPED_LENGTH, 1f, 1f),
          ),
        )
      val clip = spedClip(steppedSource(), speed = 1.0, gain = gain)

      val given = gainsGiven(listOf(clip), pumps = 2)

      given.size shouldBe 4
      given.forEach { it.assertFollows() }
      given.first { it.opensAt == SLICE }.curve.gainAt(SLICE / 2) shouldBe
        (gain.gainAt(SLICE + SLICE / 2) floatPlusOrMinus GAIN_DRIFT)
    }

  @Test
  fun theSliceHoldingACutsMiddleIsGivenTheStep() =
    runTest {
      val gain =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, CUT_AT, LOW_GAIN, LOW_GAIN),
            GainSegment(CUT_AT, STEPPED_LENGTH, 1f, 1f),
          ),
        )
      val clip = spedClip(steppedSource(), speed = 1.0, gain = gain)

      val given = gainsGiven(listOf(clip), pumps = 2)

      given.forEach { it.assertFollows() }
      val holding = given.single { it.opensAt <= CUT_AT && CUT_AT < it.opensAt + SLICE }
      val into = CUT_AT - holding.opensAt
      holding.curve.segments shouldHaveSize 2
      holding.curve.gainAt(into / 2) shouldBe (LOW_GAIN floatPlusOrMinus GAIN_DRIFT)
      holding.curve.gainAt(into + (SLICE - into) / 2) shouldBe (1f floatPlusOrMinus GAIN_DRIFT)
      given.filter { it !== holding }.forEach { it.curve.isConstant shouldBe true }
    }

  @Test
  fun eachOfTwoOverlappingClipsFollowsItsOwnGain() =
    runTest {
      val source = steppedSource()
      val out = ResolvedGain(listOf(GainSegment(Duration.ZERO, STEPPED_LENGTH, 1f, 0f)))
      val into = ResolvedGain(listOf(GainSegment(Duration.ZERO, STEPPED_LENGTH, 0f, 1f)))
      val outgoing = spedClip(source, speed = 1.0, gain = out)
      val incoming = spedClip(source, speed = 1.0, gain = into, opensAt = OVERLAP_AT)

      val given = gainsGiven(listOf(outgoing, incoming), pumps = 4)

      given.map { it.clip }.toSet().size shouldBe 2
      given.forEach { it.assertFollows() }
      given.filter { it.clip === incoming }.minOf { it.opensAt } shouldBe OVERLAP_AT
    }

  @Test
  fun twoOverlappingClipsFromThePlannerEachGetTheirOwnCurve() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, PLANNED_FADE)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(plannedSource()), Clip(plannedSource()).withTransitionIn(fade)))),
          audio = AudioSpec.Keep,
        )
      val engine =
        webCodecsExportEngine(
          components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
          prober = BrowserProber(),
        )
      val clips =
        engine
          .resolve(composition, autoAudioSpec())
          .shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition.tracks
          .first()
          .clips
      val (outgoing, incoming) = clips
      val overlap = TimeRange.of(incoming.span.start, outgoing.span.start + outgoing.outputDuration)

      val given = gainsGiven(clips, pumps = PLANNED_PUMPS)

      given.forEach { it.assertFollows(it.curve.end) }
      val inside = given.filter { it.opensAt in overlap }
      withClue("slices opened at ${given.map { it.opensAt }} against an overlap of $overlap") {
        inside.any { it.clip === outgoing } shouldBe true
        inside.any { it.clip === incoming } shouldBe true
      }
      inside.any { !it.curve.isConstant } shouldBe true
    }

  @Test
  fun aFadeSoundsNoLargerStepAtASliceEdgeThanItsOwnStepBetweenSamples() =
    runTest {
      val gain = ResolvedGain(listOf(GainSegment(Duration.ZERO, SLICE * 4, 0f, 1f)))
      val frames = audioFramesOf(SLICE * 4, RATE).toInt()
      val per = audioFramesOf(SLICE, RATE).toInt()
      val context = OfflineAudioContext(1, frames, RATE.toFloat())
      repeat(4) { index ->
        val buffer = context.createBuffer(1, per, RATE.toFloat())
        buffer.copyToChannel(FloatArray(per) { 1f }.toFloat32Array(), 0, 0)
        val opens = SLICE * index
        BrowserAudioMix.schedule(
          context,
          buffer,
          BrowserAudioMix.curveFor(gain, opens, SLICE),
          opens.toDouble(DurationUnit.SECONDS),
        )
      }

      val samples = context.startRendering().await().getChannelData(0)

      val own = 1f / frames
      (1 until frames).forEach { at ->
        val step = abs(samples.at(at) - samples.at(at - 1))
        withClue("the step into sample $at was $step against a curve step of $own") {
          (step <= own * 2) shouldBe true
        }
      }
    }
}

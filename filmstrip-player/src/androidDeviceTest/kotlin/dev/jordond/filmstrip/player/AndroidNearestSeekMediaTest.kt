package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.bounds.syncNeighbours
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.frameRate
import dev.jordond.filmstrip.player.internal.lastSeekAccuracy
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.player.internal.platformPosition
import dev.jordond.filmstrip.player.internal.seekLandingOf
import dev.jordond.filmstrip.player.internal.toMediaMs
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

class AndroidNearestSeekMediaTest {
  @Test
  fun aRelaxedSeekLandsWhereTheSharedRuleDoesOnKeysTheDeviceRead() =
    landsWhereTheSharedRuleDoes(androidFixtureComposition(), TARGETS)

  @Test
  fun aRelaxedSeekOnAnOffGridClipLandsWhereTheSharedRuleDoes() =
    landsWhereTheSharedRuleDoes(
      Composition(listOf(Track(listOf(Clip(androidFixture(NtscClip.FILE_NAME)))))),
      OFF_GRID_TARGETS,
    )

  private fun landsWhereTheSharedRuleDoes(
    composition: Composition,
    targets: List<Duration>,
  ) = contractTest { scope ->
    val planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
    val resolved =
      planner
        .plan(composition, PreviewQualityPolicy.Full, ExportSpec())
        .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
        .plan.resolved
    val subject = AndroidEngineUnderTest(scope)
    withEngine(subject.engine) { recorder ->
      subject.engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

      for (target in targets) {
        val expected =
          resolved.nearestSeekLanding(
            target,
            Duration.INFINITE,
          ) { source, ask -> source.syncNeighbours(ask) }
        val seeks = recorder.seekCompletions.size
        subject.engine.seekTo(target, SeekAccuracy.Nearest)
        awaitContract("the relaxed seek to $target to complete") { recorder.seekCompletions.size > seeks }
        val landed = recorder.seekCompletions.last().position
        withClue("a relaxed seek to $target") { landed shouldBe expected.time }
        subject.engine.lastSeekAccuracy shouldBe SeekAccuracy.Nearest
        val rounded = (if (expected.onKey) expected.keyAt else expected.time).toMediaMs()
        subject.engine.platformPosition shouldBe rounded.milliseconds
        if (expected.onKey) {
          val key =
            resolved.primarySource
              .syncNeighbours(KeyAsk(expected.time, Duration.ZERO, expected.time))
              .shouldBeInstanceOf<SyncNeighbours>()
              .before
              .shouldNotBeNull()
          (subject.engine.platformPosition >= key.toMediaMs().milliseconds) shouldBe true
        }

        val shown = subject.engine.readback.awaitFrame(landed)
        val exacts = recorder.seekCompletions.size
        subject.engine.seekTo(expected.time, SeekAccuracy.Exact)
        awaitContract("the exact seek to ${expected.time} to complete") { recorder.seekCompletions.size > exacts }
        assertFramesSimilar(
          expected =
            subject.engine.readback
              .awaitFrame(expected.time)
              .asTestFrame(),
          actual = shown.asTestFrame(),
          message = "the relaxed seek to $target and an exact seek to ${expected.time}",
        )
      }
    }
  }

  @Test
  fun aRelaxedSeekNearAKeyTheDeviceReadLandsOnThatKey() =
    contractTest { scope ->
      val composition = androidFixtureComposition()
      val planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
      val resolved =
        planner
          .plan(composition, PreviewQualityPolicy.Full, ExportSpec())
          .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
          .plan.resolved
      val key =
        resolved.primarySource
          .syncNeighbours(KeyAsk(FIXTURE_SYNC_INTERVAL, Duration.ZERO, FIXTURE_SYNC_INTERVAL * 2))
          .shouldBeInstanceOf<SyncNeighbours>()
          .let { checkNotNull(it.before ?: it.after) }
      val target = key + 100.milliseconds
      val expected = resolved.nearestSeekLanding(target, Duration.INFINITE) { read, ask -> read.syncNeighbours(ask) }
      withClue("the seek to $target snaps off the exact landing") {
        expected.time shouldNotBe resolved.seekLandingOf(target)
        expected.onKey shouldBe true
      }
      val subject = AndroidEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        subject.engine.seekTo(target, SeekAccuracy.Nearest)
        awaitContract("the relaxed seek to $target to complete") { recorder.seekCompletions.isNotEmpty() }

        recorder.seekCompletions.last().position shouldBe expected.time
        subject.engine.platformPosition shouldBe expected.keyAt.toMediaMs().milliseconds
      }
    }

  @Test
  fun aScrubOntoAKeyAtAFractionalMillisecondSettlesOnTheKeysSlot() = scrubsOntoAKey(SCRUB_RATE, Duration.ZERO)

  @Test
  fun aScrubOntoAKeyOfASlowerSourceSettlesOnTheKeysSlot() = scrubsOntoAKey(FrameRate.of(SLOWER_RATE), LEAD)

  private fun opening(lead: Duration): List<Clip> =
    if (lead == Duration.ZERO) emptyList() else listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, lead)))

  private fun scrubsOntoAKey(
    sourceRate: FrameRate,
    lead: Duration,
  ) = onHeldSurfaceOf(
    if (lead == Duration.ZERO) Case.Full else Case.Slower,
    { source, _ ->
      Composition(listOf(Track(opening(lead) + Clip(source))))
    },
    sourceOf = { AndroidShortClips.keyedSourceAt(sourceRate) },
  ) { rig ->
    rig.ready()
    val resolved =
      Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
        .plan(rig.edit, PreviewQualityPolicy.Full, ExportSpec())
        .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
        .plan.resolved
    val clip =
      resolved.tracks
        .first()
        .clips
        .last()
    val frames =
      (0 until SCRUB_FRAMES).map {
        (it * MICROS_PER_SECOND * sourceRate.denominator / sourceRate.numerator).microseconds
      }

    fun timeOf(slot: Long) =
      sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, resolved.frameRate, clip.runStart)

    fun repeatsAt(key: Duration): Boolean {
      val slot = (0L..SCRUB_SLOTS).first { timeOf(it) >= key }
      return nearestSourceFrame(frames, timeOf(slot - 1)) == nearestSourceFrame(frames, timeOf(slot))
    }
    val keys = AndroidShortClips.syncSampleTimes(clip.source).filter { it > Duration.ZERO }
    val key =
      withClue("no key of the source has a repeat of its frame in the slot before it, keys $keys") {
        keys.firstOrNull { lead == Duration.ZERO || repeatsAt(it) }.shouldNotBeNull()
      }
    val at = clip.span.start + key
    val targets = listOf(at + 40.milliseconds, at - 40.milliseconds, at + 1.milliseconds, at)

    val shown = mutableListOf<Pair<Duration, TestFrame>>()
    rig.player.beginScrub()
    for (target in targets) {
      val expected =
        resolved.nearestSeekLanding(
          target,
          Duration.INFINITE,
        ) { source, ask -> source.syncNeighbours(ask) }
      withClue("the scrub to $target snaps to the key at $at") {
        expected.onKey shouldBe true
        (expected.time.inWholeNanoseconds % NANOS_PER_MS) shouldNotBe 0L
      }
      val seeks = rig.seeksCompleted
      rig.player.seekTo(target, SeekAccuracy.Nearest)
      awaitOrFail("the scrub to $target to settle") { rig.seeksCompleted > seeks }
      rig.events
        .filterIsInstance<PlaybackEvent.SeekCompleted>()
        .last()
        .position shouldBe expected.time
      shown += expected.time to
        rig.engine.readback
          .awaitFrame(expected.time)
          .asTestFrame()
    }
    rig.player.endScrub()
    for ((landing, frame) in shown) {
      val exacts = rig.seeksCompleted
      rig.player.seekTo(landing, SeekAccuracy.Exact)
      awaitOrFail("the exact seek to $landing to settle") { rig.seeksCompleted > exacts }
      assertFramesSimilar(
        expected =
          rig.engine.readback
            .awaitFrame(landing)
            .asTestFrame(),
        actual = frame,
        message = "the scrub landing on $landing and an exact seek there",
      )
    }
  }

  private val ResolvedComposition.primarySource: MediaSource
    get() =
      tracks
        .first()
        .clips
        .first()
        .source

  private companion object {
    val SCRUB_RATE: FrameRate = FrameRate.ntsc(24)
    const val NANOS_PER_MS = 1_000_000L
    const val MICROS_PER_SECOND = 1_000_000L
    const val SCRUB_FRAMES = 240
    const val SCRUB_SLOTS = 600L

    val OFF_GRID_TARGETS: List<Duration> =
      listOf(150.milliseconds, 400.milliseconds, 700.milliseconds, 1_000.milliseconds, 1_500.milliseconds)

    val TARGETS: List<Duration> =
      listOf(
        FIXTURE_SYNC_INTERVAL + 117.milliseconds,
        FIXTURE_SYNC_INTERVAL - 200.milliseconds,
        FIXTURE_SYNC_INTERVAL - 600.milliseconds,
      )
  }
}

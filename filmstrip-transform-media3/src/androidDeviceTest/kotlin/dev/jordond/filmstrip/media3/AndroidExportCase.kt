package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSinkArm
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.runLengthOf
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the Android export suites share: the engine an export runs through, the probe that reads the file
 * back, and the helpers that build a composition and export it.
 */
abstract class AndroidExportCase {
  internal val probe = Media3ExportProbe()

  // The engine `filmstrip` exports through, built again here because only it can hand back the
  // lowered composition. A test that wants the gain an export applies has to read the plan's own
  // fold rather than multiply the levels a second time.
  internal val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
  internal val engine = media3ExportEngine(components)

  /**
   * The graph an export of [composition] would run, which is where the folded gain curves live.
   *
   * A curve is indexed by its own clip's time, so a caller sampling one converts from the
   * composition timeline itself rather than being handed a number for a fixed instant.
   */
  internal suspend fun lowered(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    when (val result = engine.resolve(composition, spec)) {
      is ResolveResult.Resolved -> result.composition
      is ResolveResult.Refused -> throw AssertionError("the mix would not lower: ${result.error.message}")
    }

  /**
   * The tone each fixture carries, measured rather than assumed.
   *
   * What every assertion here compares is a gain, so the level the two sines happen to be written
   * at has to divide out along with the codec's. Read past the head of the file, where an AAC
   * decoder emits its priming samples.
   */
  internal fun sourceTones(
    primary: File,
    bed: File,
  ): SourceTones =
    SourceTones(
      primary = decodeAudio(primary).amplitudeOver(EARLY_AT, WINDOW, PRIMARY_HZ),
      bed = decodeAudio(bed).amplitudeOver(EARLY_AT, WINDOW, BED_HZ),
    )

  /**
   * How loud each source's own tone is before anything is done to it.
   */
  internal class SourceTones(
    val primary: Float,
    val bed: Float,
  )

  /**
   * The gain the bed plays at over the [window] centred on [at], on the scale the plan folds to.
   *
   * Both tones ride the same encode, so dividing one by the other cancels whatever the codec did to
   * the absolute level and leaves the ratio the two gains stand in. [primaryGain] is what the plan
   * folded for the track being divided by, so a primary that is itself scaled cannot read as a
   * louder bed.
   *
   * A window over a linear ramp reads its mean, which for a window centred on the point being asked
   * about is the value at that point.
   */
  internal fun DecodedAudio.bedGainAt(
    at: Duration,
    window: Duration,
    tones: SourceTones,
    primaryGain: Float,
  ): Float {
    val from = at - window / 2
    val bed = amplitudeOver(from, window, BED_HZ)
    val primary = amplitudeOver(from, window, PRIMARY_HZ)
    // Guards the division rather than bounding an error. The primary plays across every window
    // measured here, so one that reads nothing is a decode that stopped, not a bed that behaved.
    withClue("the primary reads $primary at $at, so nothing was decoded there") {
      (primary > tones.primary * AUDIBLE) shouldBe true
    }
    return bed / primary * primaryGain * (tones.primary / tones.bed)
  }

  /**
   * Pins every laid pass of this track by which clip of the track it plays and by the span it holds,
   * against the run [passesCovering] derives for [lengths] over a composition of [duration].
   *
   * Whether the track loops decides how much of that composition it covers, so a track laid down
   * once is held to its own clips rather than to the whole run.
   */
  internal fun ResolvedTrack.pinSchedule(
    lengths: List<Duration>,
    duration: Duration,
  ) {
    val expected =
      passesCovering(lengths, runLengthOf(looping, start, lengths, duration)).map { pass ->
        Triple(pass.index, start + pass.offset, start + pass.offset + pass.length)
      }

    withClue("the laid clips are not the run passesCovering derives") {
      clips.map { Triple(it.sourceIndex, it.span.start, it.span.endExclusive) } shouldBe expected
    }
  }

  /**
   * Reads the bed's level at [reading] and holds it to the gain [laid] folded for that pass.
   */
  internal fun DecodedAudio.readBed(
    laid: List<ResolvedClip>,
    reading: LoopingCases.Reading,
    tones: SourceTones,
    under: ResolvedClip,
  ): Float {
    val clip = laid[reading.pass]
    val at = clip.span.start + reading.into
    val expected = clip.gain.gainAt(reading.into)
    val measured = bedGainAt(at, LOOP_WINDOW, tones, under.gain.gainAt(at))
    withClue(
      "the bed read $measured at $at, ${reading.into} into pass ${reading.pass + 1} of ${laid.size}, " +
        "where the plan folded $expected",
    ) {
      (abs(measured - expected) <= MEASURED_GAIN_TOLERANCE) shouldBe true
    }
    return measured
  }

  /**
   * Holds the written duration to [plan]'s, within one output frame short and one output frame plus
   * one AAC access unit long, and holds whatever was written past one frame to silence.
   *
   * The two allowances differ because a muxer tail only ever adds. Nothing may hide inside the long
   * one, so the stretch past a frame is read for both tones against the levels [tones] says the
   * sources were recorded at. Both the access unit and the frame come off what was written rather
   * than off a figure repeated here: the unit from [decoded]'s own rate, the frame from [plan] or
   * from what [written] reports.
   */
  internal fun assertRunsFor(
    written: MediaInfo,
    decoded: DecodedAudio,
    tones: SourceTones,
    plan: ExportPlan,
  ) {
    val rate = plan.output.frameRate
    val frame = (MILLIS_PER_SECOND / rate).milliseconds
    val accessUnit = AAC_UNIT_SAMPLES.seconds / decoded.sampleRate
    withClue(
      "the file runs ${written.duration} and decodes ${decoded.duration} of audio, where the plan is " +
        "${plan.duration} and the allowance is one $frame frame plus one $accessUnit access unit",
    ) {
      (written.duration >= plan.duration - frame && written.duration <= plan.duration + frame + accessUnit) shouldBe
        true
    }

    // Measured off the end of the decode rather than from an instant the container named, since the
    // two clocks are what this is comparing in the first place.
    val tail = written.duration - plan.duration - frame
    if (tail <= Duration.ZERO) return
    val from = decoded.duration - tail
    val bed = decoded.amplitudeOver(from, tail, BED_HZ)
    val primary = decoded.amplitudeOver(from, tail, PRIMARY_HZ)
    withClue(
      "the last $tail of the decode carries $bed at $BED_HZ and $primary at $PRIMARY_HZ, so the file " +
        "runs long with sound still in it rather than on an encoder's flush",
    ) {
      (bed <= tones.bed * SILENT_TAIL && primary <= tones.primary * SILENT_TAIL) shouldBe true
    }
  }

  // Collected off the test scheduler, whose virtual clock would spin the backend's progress poll
  // instead of pacing it.
  internal suspend fun export(plan: ExportPlan): MediaInfo {
    val statuses = withContext(Dispatchers.Default) { probe.filmstrip.export(plan, MediaSink.temporary()).toList() }

    withClue("the first status is always Started") { (statuses.first() is ExportStatus.Started) shouldBe true }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")

    val success = finished.shouldBeInstanceOf<ExportStatus.Success>()
    // Close, not equal. The plan measures the first encoder the codec list advertises for the MIME
    // type, media3 picks its own and clamps again to what that one accepts.
    success.info.video
      ?.displaySize
      ?.height shouldBeCloseTo plan.output.size.height
    // Read it back the way a caller would, without trusting what the encoder reported.
    return probe.infoOf(success.output.asSource()).also {
      withClue("the written file has no video track") { it.video.shouldNotBeNull() }
    }
  }

  internal fun composition(source: MediaSource) = Composition(listOf(Track(listOf(Clip(source)))))

  internal fun composition(clip: Clip) = Composition(listOf(Track(listOf(clip))))

  internal fun MediaSink.asSource(): MediaSource =
    when (val arm = arm()) {
      is MediaSinkArm.Path -> MediaSource.of(arm.source.path)
      is MediaSinkArm.Uri -> MediaSource.ofUri(arm.source.uri)
      is MediaSinkArm.Temporary -> throw AssertionError("Temporary resolves to a real path on success")
    }

  internal infix fun Duration.shouldBeCloseTo(expected: Duration) =
    withClue("expected about $expected, got $this") {
      ((this - expected).absoluteValue <= DURATION_TOLERANCE) shouldBe true
    }

  internal infix fun Int?.shouldBeCloseTo(expected: Int) =
    withClue("expected about $expected, got $this") {
      (this != null && abs(this - expected) <= SIZE_TOLERANCE) shouldBe true
    }

  internal companion object {
    const val CLIP_LONG = "android_export_long.mp4"
    const val CLIP_ROTATED = "android_export_rotated.mp4"
    const val CLIP_BED = "tone_bed_880.mp4"

    // The one frequency the bed carries and no other fixture does, against the one every other
    // fixture carries. Separating them is what lets a level in the mix be read back to a source.
    const val PRIMARY_HZ = 440
    const val BED_HZ = 880

    // Two windows into the primary's two seconds: one in the gap before the bed opens, one in a
    // stretch the bed only covers when its passes run back to back. A period that counted the gap
    // in would be silent across the second of them. Both sit 100ms clear of a boundary, which is
    // more than the priming an AAC decoder can shift the whole run by.
    val EARLY_AT = 100.milliseconds
    val MIDDLE_AT = 1_200.milliseconds
    val WINDOW = 200.milliseconds

    // The floor a window's primary tone has to clear against its own source level for the division
    // that recovers a gain to mean anything. Not an accuracy bound, which is
    // ToneAnalysis.MEASURED_GAIN_TOLERANCE and shared with the other three backends.
    const val AUDIBLE = 0.5f

    // A trim lands on frame boundaries, and a container's reported duration rounds.
    val DURATION_TOLERANCE = 150.milliseconds

    // Encoders align to their own multiple, which is 2 on most and 16 on some.
    const val SIZE_TOLERANCE = 16

    // Long enough to hold every tone in a window without reaching a pass boundary, and a whole
    // number of cycles of both frequencies so neither leaks into the other's reading.
    val LOOP_WINDOW = 200.milliseconds

    const val MILLIS_PER_SECOND = 1_000

    // The samples one AAC access unit carries, divided by the rate the decode ran at to give media3
    // its own limit on how far past the plan a file may run, which is the only allowance made.
    // The clipping configuration is set in milliseconds (Media3Composition's setStartPositionMs), so
    // a clip opening part way through an access unit opens on the unit before it and that whole unit
    // reaches the muxer, and the encoder's flush rounds up what is left. Measured on the emulator:
    // the case one bed trimmed from 200ms wrote 7.348s against a 7.300s plan, and the same pass
    // length trimmed from zero wrote 7.327s, one unit shorter.
    const val AAC_UNIT_SAMPLES = 1_024

    // What the tail may carry of either source's own level and still count as silence. The measured
    // tails read under half a percent, and a pass that ran on past the plan would read most of one.
    const val SILENT_TAIL = 0.01f
  }
}

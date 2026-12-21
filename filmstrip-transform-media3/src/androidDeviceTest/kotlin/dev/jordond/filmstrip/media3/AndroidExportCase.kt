package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.toSourceOrNull
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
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

abstract class AndroidExportCase(
  routes: Media3RoutePicker = deviceRoutes(),
) {
  internal val probe = Media3ExportProbe(routes)

  internal val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
  internal val engine = media3ExportEngine(components, routes = routes)

  internal suspend fun lowered(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    when (val result = engine.resolve(composition, spec)) {
      is ResolveResult.Resolved -> result.composition
      is ResolveResult.Refused -> throw AssertionError("the mix would not lower: ${result.error.message}")
    }

  internal fun sourceTones(
    primary: File,
    bed: File,
  ): SourceTones =
    SourceTones(
      primary = decodeAudio(primary).amplitudeOver(EARLY_AT, WINDOW, PRIMARY_HZ),
      bed = decodeAudio(bed).amplitudeOver(EARLY_AT, WINDOW, BED_HZ),
    )

  internal class SourceTones(
    val primary: Float,
    val bed: Float,
  )

  internal fun DecodedAudio.bedGainAt(
    at: Duration,
    window: Duration,
    tones: SourceTones,
    primaryGain: Float,
  ): Float {
    val from = at - window / 2
    val bed = amplitudeOver(from, window, BED_HZ)
    val primary = amplitudeOver(from, window, PRIMARY_HZ)
    withClue("the primary reads $primary at $at, so nothing was decoded there") {
      (primary > tones.primary * AUDIBLE) shouldBe true
    }
    return bed / primary * primaryGain * (tones.primary / tones.bed)
  }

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

  internal fun assertRunsFor(
    written: MediaInfo,
    decoded: DecodedAudio,
    tones: SourceTones,
    plan: ExportPlan,
  ) {
    val rate = plan.output.frameRate
    val frame = rate.period
    val accessUnit = AAC_UNIT_SAMPLES.seconds / decoded.sampleRate
    withClue(
      "the file runs ${written.duration} and decodes ${decoded.duration} of audio, where the plan is " +
        "${plan.duration} and the allowance is one $frame frame plus one $accessUnit access unit",
    ) {
      (written.duration >= plan.duration - frame && written.duration <= plan.duration + frame + accessUnit) shouldBe
        true
    }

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

  internal suspend fun export(
    plan: ExportPlan,
    through: Media3ExportProbe = probe,
  ): MediaInfo {
    val statuses = withContext(Dispatchers.Default) { through.filmstrip.export(plan, MediaSink.temporary()).toList() }

    withClue("the first status is always Started") { (statuses.first() is ExportStatus.Started) shouldBe true }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")

    val success = finished.shouldBeInstanceOf<ExportStatus.Success>()
    success.info.video
      ?.displaySize
      ?.height shouldBeCloseTo plan.output.size.height
    return probe.infoOf(success.output.asSource()).also {
      withClue("the written file has no video track") { it.video.shouldNotBeNull() }
    }
  }

  internal fun composition(source: MediaSource) = Composition(listOf(Track(listOf(Clip(source)))))

  internal fun composition(clip: Clip) = Composition(listOf(Track(listOf(clip))))

  internal fun MediaOutput.asSource(): MediaSource =
    toSourceOrNull() ?: throw AssertionError("a finished export on Android is a file or a uri, and gave $this")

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

    const val PRIMARY_HZ = 440
    const val BED_HZ = 880

    val EARLY_AT = 100.milliseconds
    val MIDDLE_AT = 1_200.milliseconds
    val WINDOW = 200.milliseconds

    const val AUDIBLE = 0.5f

    val DURATION_TOLERANCE = 150.milliseconds

    const val SIZE_TOLERANCE = 16

    val LOOP_WINDOW = 200.milliseconds

    const val AAC_UNIT_SAMPLES = 1_024

    const val SILENT_TAIL = 0.01f
  }
}

package dev.jordond.filmstrip.media3

import android.content.Context
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.installContext
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.test.firstEightBitFrame
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import org.junit.AssumptionViolatedException
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

internal class Media3ExportProbe(
  routes: Media3RoutePicker = deviceRoutes(),
  pipeline: VideoPipeline? = null,
  extras: FilmstripBuilder.() -> Unit = {},
) {
  val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

  init {
    Filmstrip.installContext(context)
  }

  val filmstrip: Filmstrip =
    Filmstrip {
      if (pipeline == null) install(Media3Registrar(routes)) else videoPipeline(pipeline).media3Backend()
      extras()
    }

  suspend fun export(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): File = export(plan(composition, spec))

  suspend fun export(
    source: MediaSource,
    effects: List<EffectSpec>,
  ): File = export(Composition(listOf(Track(listOf(Clip(source)))), effects))

  suspend fun export(plan: ExportPlan): File =
    when (val output = finish(plan).output) {
      is MediaOutput.File -> File(output.path)
      else -> throw AssertionError("a finished export resolves to a real path, and gave $output")
    }

  suspend fun written(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): Written = writtenBy(finish(plan(composition, spec)))

  fun writtenBy(finished: ExportStatus.Success): Written {
    val file = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
    val (matrix, fullRange) = colorTagOf(file)
    return Written(firstEightBitFrame(file), matrix, fullRange, rotationOf(file))
  }

  suspend fun finish(plan: ExportPlan): ExportStatus.Success {
    val statuses = withContext(Dispatchers.Default) { filmstrip.export(plan, MediaSink.temporary()).toList() }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")
    return finished.shouldBeInstanceOf<ExportStatus.Success>()
  }

  suspend fun plan(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): ExportPlan =
    when (val verdict = filmstrip.plan(composition, spec)) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> throw AssertionError("refused: ${verdict.reasons.map { it.message }}")
    }

  suspend fun infoOf(source: MediaSource): MediaInfo =
    filmstrip.probe(source).shouldBeInstanceOf<ProbeResult.Success>().info

  fun frame(
    video: File,
    at: Duration = MID_CLIP,
  ): Bitmap = eightBitFrameAt(video, at)

  fun fixture(name: String = CLIP): MediaSource = MediaSource.ofPath(fixtureFile(name).path)

  fun fixtureFile(name: String = CLIP): File {
    val stream =
      javaClass.classLoader?.getResourceAsStream(name)
        ?: throw AssumptionViolatedException("the fixture $name is not among the test APK's resources")
    val file = File(context.cacheDir, name)
    stream.use { input -> file.writeAtomically { input.copyTo(it) } }
    return file
  }

  fun watermark(
    corner: Corner,
    margin: Float = WATERMARK_MARGIN,
    visibleDuring: TimeRange? = null,
    animation: OverlayAnimation? = null,
  ) = ImageOverlay(
    ImageSource.ofPath(badgeFile(context).path),
    corner,
    margin,
    BADGE_SCALE,
    1f,
    visibleDuring,
    animation,
  )

  companion object {
    val TIMEOUT = 5.minutes
    val SPEC = ExportSpec(heightPx = 240)

    val MID_CLIP = 1_000.milliseconds

    const val CLIP = "android_export_a.mp4"
    const val CLIP_B = "android_export_b.mp4"

    const val HDR_CLIP = "android_export_hdr.mp4"
    const val HLG_CLIP = "android_export_hdr_hlg.mp4"

    const val WATERMARK_MARGIN = 0.02f
  }
}

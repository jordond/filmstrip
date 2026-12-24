package dev.jordond.filmstrip.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.transformer.CompositionPlayer
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.installContext
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.media3.internal.route.media3Routes
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.media3.media3ExportEngine
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.test.eightBitFrameCovering
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import org.junit.AssumptionViolatedException
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal fun contractContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

@OptIn(ExperimentalFilmstripApi::class)
internal fun contractFilmstrip(
  routes: Media3RoutePicker? = null,
  tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
  block: FilmstripBuilder.() -> Unit = {},
): Filmstrip {
  Filmstrip.installContext(contractContext())
  return Filmstrip {
    videoPipeline(contractPipeline())
    media3Backend()
    addEffectResolver(SmearResolver)
    addEffectResolver(StallResolver)
    block()
    if (routes !=
      null
    ) {
      addPlayerEngineFactory { config, components -> media3PlayerEngine(config, components, routes, tunePlayer) }
    }
  }
}

internal fun contractPipeline(): VideoPipeline {
  val asked = InstrumentationRegistry.getArguments().getString(PIPELINE_ARGUMENT) ?: return VideoPipeline.SingleInput
  return VideoPipeline.entries.firstOrNull { it.name == asked }
    ?: throw IllegalArgumentException("pipeline is one of ${VideoPipeline.entries.map { it.name }}, not $asked")
}

internal fun contractRoutes(): Media3RoutePicker =
  FilmstripBuilder().videoPipeline(contractPipeline()).media3Routes().value

internal fun pickerOf(route: Media3Route): Media3RoutePicker =
  when (route) {
    Media3Route.Single -> Media3RoutePicker.SingleInput
    Media3Route.TwoInput -> Media3RoutePicker.TwoInputOnly
  }

internal fun assumeTwoClipsMix(routes: Media3RoutePicker = contractRoutes()) {
  twoClipsLimit(routes)?.let { limit -> throw AssumptionViolatedException(limit) }
}

internal fun twoClipsLimit(routes: Media3RoutePicker = contractRoutes()): String? =
  routes.limit(Build.VERSION.SDK_INT, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, ::deviceGlIsSurfaceless)

internal const val PIPELINE_ARGUMENT = "pipeline"

internal fun androidFixtureClip(): MediaSource = androidFixture(CLIP_NAME)

internal fun androidFixture(name: String): MediaSource {
  val file = File(contractContext().cacheDir, name)
  if (!file.exists()) {
    val loader = AndroidContractFixtures::class.java.classLoader ?: fail("the test APK has no class loader")
    val stream = loader.getResourceAsStream(name) ?: fail("$name was not packaged into the test APK")
    stream.use { input -> file.writeAtomically { input.copyTo(it) } }
  }
  return MediaSource.ofPath(file.path)
}

internal fun androidSdTaggedClip(): MediaSource {
  androidFixtureClip()
  val cache = contractContext().cacheDir
  val tagged = File(cache, "sd-tagged-$CLIP_NAME")
  val extractor = MediaExtractorCompat().apply { setDataSource(Uri.fromFile(File(cache, CLIP_NAME)), 0L) }
  val muxer = MediaMuxer(tagged.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
  try {
    val video =
      (0 until extractor.trackCount).first {
        extractor
          .getTrackFormat(it)
          .getString(MediaFormat.KEY_MIME)
          .orEmpty()
          .startsWith("video/")
      }
    extractor.selectTrack(video)
    val format =
      extractor.getTrackFormat(video).apply {
        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
      }
    val track = muxer.addTrack(format)
    muxer.start()
    val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
    val info = MediaCodec.BufferInfo()
    while (true) {
      val size = extractor.readSampleData(buffer, 0)
      if (size < 0) break
      info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
      muxer.writeSampleData(track, buffer, info)
      extractor.advance()
    }
    muxer.stop()
  } finally {
    muxer.release()
    extractor.release()
  }
  val written = MediaExtractor().apply { setDataSource(tagged.path) }
  try {
    written.getTrackFormat(0).getInteger(MediaFormat.KEY_COLOR_STANDARD) shouldBe MediaFormat.COLOR_STANDARD_BT601_NTSC
  } finally {
    written.release()
  }
  return MediaSource.ofPath(tagged.path)
}

private const val SAMPLE_BUFFER_BYTES = 1 shl 20

internal fun androidFixtureComposition(
  effects: List<EffectSpec> = emptyList(),
  fill: Fill = Fill.Black,
): Composition =
  Composition(
    tracks = listOf(Track(listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH))))),
    effects = effects,
    fill = fill,
  )

internal fun androidFixtureBytesComposition(): Composition {
  val named = androidFixtureClip().shouldBeInstanceOf<MediaSource.Path>()
  val bytes = File(named.path).readBytes()
  return Composition(
    tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), TimeRange.of(Duration.ZERO, CLIP_LENGTH))))),
  )
}

internal suspend fun androidExportFrame(
  composition: Composition,
  position: Duration,
): TestFrame = eightBitFrameAt(androidExportedFile(composition), position).toTestFrame()

internal suspend fun androidExportFrameCovering(
  composition: Composition,
  position: Duration,
): TestFrame = eightBitFrameCovering(androidExportedFile(composition), position).toTestFrame()

internal suspend fun androidExportedFile(composition: Composition): File =
  exports.getOrPut(composition) { export(composition) }

internal val staleSeamExportsHappen: Boolean get() = runsOnEmulator

internal val lateFramesDropUnreported: Boolean get() = runsOnEmulator

internal fun forgetAndroidExport(composition: Composition): Boolean = exports.remove(composition)?.delete() != null

internal suspend fun androidToneMappedExportFrame(
  composition: Composition,
  position: Duration,
  routes: Media3RoutePicker = contractRoutes(),
): TestFrame = eightBitFrameAt(export(composition, HdrMode.ToneMapToSdr, routes), position).toTestFrame()

internal suspend fun export(
  composition: Composition,
  hdr: HdrMode = ExportSpec().hdr,
  routes: Media3RoutePicker = contractRoutes(),
): File = export(composition, ExportSpec(videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE), hdr = hdr), routes)

internal suspend fun export(
  composition: Composition,
  spec: ExportSpec,
  routes: Media3RoutePicker = contractRoutes(),
): File {
  val engine = media3ExportEngine(CONTRACT_COMPONENTS, routes = routes)
  val plan =
    when (val verdict = engine.plan(composition, spec)) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> fail("the export refused the fixture: ${verdict.reasons.map { it.message }}")
    }

  val finished = engine.export(plan, MediaSink.temporary()).toList().last()
  if (finished is ExportStatus.Failure) fail("the export failed: ${finished.error.message}")
  val success = finished as? ExportStatus.Success ?: fail("the export ended on $finished")
  return when (val output = success.output) {
    is MediaOutput.File -> File(output.path)
    else -> fail("a finished export resolves to a real path, and gave $output")
  }
}

internal fun Bitmap.toTestFrame(): TestFrame {
  val colors = IntArray(width * height)
  getPixels(colors, 0, width, 0, 0, width, height)

  val pixels = ByteArray(colors.size * CHANNELS)
  for (index in colors.indices) {
    val color = colors[index]
    val base = index * CHANNELS
    pixels[base] = (color shr RED_SHIFT).toByte()
    pixels[base + 1] = (color shr GREEN_SHIFT).toByte()
    pixels[base + 2] = color.toByte()
    pixels[base + 3] = OPAQUE
  }
  return TestFrame(pixels, Size(width, height))
}

internal val CONTRACT_COMPONENTS: ComponentRegistry =
  ComponentRegistry
    .Builder()
    .addEffectResolver(
      BuiltInEffectResolver(),
    ).addEffectResolver(SmearResolver)
    .addEffectResolver(StallResolver)
    .build()

internal val CLIP_LENGTH: Duration = 1500.milliseconds

internal fun androidPannedClipComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH), effects = listOf(FIXTURE_PAN)),
          ),
        ),
      ),
  )

internal val PANNED_CLIP_START: Duration = CLIP_LENGTH

internal val FIXTURE_PAN: KenBurns =
  KenBurns(
    from = NormalizedRect(0f, 0f, 0.4f, 1f),
    to = NormalizedRect(0.6f, 0f, 1f, 1f),
    easing = Easing.Linear,
  )

internal val PAN_FRACTIONS: List<Double> = listOf(0.4, 0.6)

internal val FIXTURE_FRAME: Size = Size(640, 360)

internal val PROBE_POSITIONS: List<Duration> = listOf(300.milliseconds, 900.milliseconds)

internal const val ENCODED_MIN_SSIM: Double = 0.985

internal const val TWO_PREVIEW_MIN_SSIM: Double = 0.99

internal const val FIXTURE_FRAME_RATE = 30

internal val FIXTURE_FRAME_STEP: Duration = 1.seconds / FIXTURE_FRAME_RATE

internal val FIXTURE_SYNC_INTERVAL: Duration = 1.seconds

internal val MID_GOP_POSITION: Duration = 700.milliseconds

private const val CLIP_NAME = "apple_export_a.mp4"
private const val CHANNELS = 4
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val OPAQUE = 0xFF.toByte()

private val exports = mutableMapOf<Composition, File>()

private object AndroidContractFixtures

internal fun androidFixtureBrokenComposition(): Composition =
  Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("/does/not/exist/filmstrip.mp4"))))))

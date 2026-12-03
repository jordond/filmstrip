package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.composition.AvCompositorInstruction
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleExportCancelMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val cancelled = temporaryPath("cancelled")
  private val following = temporaryPath("following")

  @AfterTest
  fun removeOutputs() {
    NSFileManager.defaultManager.removeItemAtPath(cancelled, error = null)
    NSFileManager.defaultManager.removeItemAtPath(following, error = null)
  }

  @Test
  fun `cancelling on Started leaves no file and the next export succeeds`() =
    runTest(timeout = TIMEOUT) {
      drawsThroughCompositor(sdrClip(), SDR_SPEC) shouldBe false
      cancelOn<ExportStatus.Started>(sdrClip(), SDR_SPEC)

      NSFileManager.defaultManager.fileExistsAtPath(cancelled) shouldBe false
      exportsAfterwards()
    }

  @Test
  fun `cancelling on the first Progress leaves no file and the next export succeeds`() =
    runTest(timeout = TIMEOUT) {
      drawsThroughCompositor(sdrClip(), SDR_SPEC) shouldBe false
      cancelOn<ExportStatus.Progress>(sdrClip(), SDR_SPEC)

      NSFileManager.defaultManager.fileExistsAtPath(cancelled) shouldBe false
      exportsAfterwards()
    }

  @Test
  fun `cancelling a tone mapped export on Started leaves no file and the next export succeeds`() =
    runTest(timeout = TIMEOUT) {
      drawsThroughCompositor(gradedClip(), TONE_MAP_SPEC) shouldBe true
      cancelOn<ExportStatus.Started>(gradedClip(), TONE_MAP_SPEC)

      NSFileManager.defaultManager.fileExistsAtPath(cancelled) shouldBe false
      exportsAfterwards()
    }

  @Test
  fun `cancelling a tone mapped export on the first Progress leaves no file and the next export succeeds`() =
    runTest(timeout = TIMEOUT) {
      drawsThroughCompositor(gradedClip(), TONE_MAP_SPEC) shouldBe true
      cancelOn<ExportStatus.Progress>(gradedClip(), TONE_MAP_SPEC)

      NSFileManager.defaultManager.fileExistsAtPath(cancelled) shouldBe false
      exportsAfterwards()
    }

  @Test
  fun `cancelling a tone mapped export with a held tail leaves no file and the next export succeeds`() =
    runTest(timeout = TIMEOUT) {
      val composition = heldTailClip()
      resolved(composition, TONE_MAP_SPEC).heldTail.isEmpty() shouldBe false
      drawsThroughCompositor(composition, TONE_MAP_SPEC) shouldBe true
      cancelOn<ExportStatus.Progress>(composition, TONE_MAP_SPEC)

      NSFileManager.defaultManager.fileExistsAtPath(cancelled) shouldBe false
      exportsAfterwards()
    }

  private suspend inline fun <reified S : ExportStatus> cancelOn(
    composition: Composition,
    spec: ExportSpec,
  ) {
    val last =
      withContext(Dispatchers.Default) {
        val reached = CompletableDeferred<ExportStatus>()
        val job =
          launch {
            filmstrip.export(composition, spec, MediaSink.ofPath(cancelled)).collect {
              if (it is S || it is ExportStatus.Success || it is ExportStatus.Failure) reached.complete(it)
            }
          }
        reached.await().also { job.cancelAndJoin() }
      }

    last.shouldBeInstanceOf<S>()
  }

  private fun sdrClip(): Composition = passesOf("apple_export_long.mp4", count = 3)

  private fun gradedClip(): Composition = passesOf(hdrFixtureName(HdrTransfer.Pq), count = 12)

  private fun heldTailClip(): Composition {
    val graded = MediaSource.ofPath(hdrFixture(HdrTransfer.Hlg))
    val bed = MediaSource.ofPath(fixture("tone_bed_880.mp4"))
    return compositionOf {
      clip(graded) { trim(Duration.ZERO, 500.milliseconds) }
      track(TrackContent.Audio) { repeat(BED_PASSES) { clip(bed) } }
    }
  }

  private fun passesOf(
    name: String,
    count: Int,
  ): Composition {
    val source = MediaSource.ofPath(fixture(name))
    return compositionOf { repeat(count) { clip(source) } }
  }

  private suspend fun drawsThroughCompositor(
    composition: Composition,
    spec: ExportSpec,
  ): Boolean =
    resolved(composition, spec)
      .toAvComposition()
      .videoComposition
      .shouldNotBeNull()
      .instructions
      .any { it is AvCompositorInstruction }

  private suspend fun resolved(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, spec)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun exportsAfterwards() {
    val short = MediaSource.ofPath(fixture("apple_export_a.mp4"))
    val composition = compositionOf { clip(short) { trim(0.seconds, 1.seconds) } }

    val statuses =
      withContext(Dispatchers.Default) {
        filmstrip.export(composition, ExportSpec(heightPx = 180), MediaSink.ofPath(following)).toList()
      }

    statuses.last().shouldBeInstanceOf<ExportStatus.Success>()
  }

  private fun temporaryPath(name: String): String =
    "${TestScratch.directory}filmstrip-apple-cancel-$name-${NSUUID().UUIDString}.mp4"

  private companion object {
    const val BED_PASSES = 4
    val TIMEOUT = 2.minutes
    val SDR_SPEC = ExportSpec(heightPx = 360)
    val TONE_MAP_SPEC = ExportSpec(heightPx = 720, hdr = HdrMode.ToneMapToSdr)
  }
}

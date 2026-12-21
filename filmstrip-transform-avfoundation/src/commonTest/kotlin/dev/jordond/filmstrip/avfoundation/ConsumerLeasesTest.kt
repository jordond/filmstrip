package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.test.ThreeAudioMatroska
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSUUID
import platform.Foundation.dateWithTimeIntervalSinceNow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalForeignApi::class)
class ConsumerLeasesTest {
  private val root = TestScratch.directory + "filmstrip-consumer-leases-" + NSUUID().UUIDString
  private val clip = "$root/clip.mkv"
  private val source = MediaSource.ofPath(clip)
  private val files = NSFileManager.defaultManager
  private var touches = 0

  init {
    files.createDirectoryAtPath(root, true, null, null)
    SystemFileSystem.sink(Path(clip)).buffered().use { it.write(readBytes(fixture(ThreeAudioMatroska.fileName))) }
  }

  @AfterTest
  fun removeRoot() {
    files.removeItemAtPath(root, null)
  }

  private suspend fun remuxedForTheClip(under: String = root): String {
    val leases = SourceLeases()
    val path =
      AppleScratch
        .openableUrl(source, leases, under)
        .shouldNotBeNull()
        .path
        .shouldNotBeNull()
    leases.close()
    return path
  }

  private suspend fun stillHeld(
    remuxed: String,
    under: String = root,
  ): Boolean {
    touches++
    files.setAttributes(
      mapOf(NSFileModificationDate to NSDate.dateWithTimeIntervalSinceNow(touches * 60.0)),
      clip,
      null,
    )
    val bystander = SourceLeases()
    AppleScratch.openableUrl(source, bystander, under).shouldNotBeNull()
    bystander.close()
    return files.fileExistsAtPath(remuxed)
  }

  private suspend fun resolved(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, ExportSpec())) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private fun driver() = AvDriver(UNUSED_PROBER, ComponentRegistry.Builder().build(), bytesRoot = root)

  @Test
  fun `a composition nobody discarded still holds its source`() =
    runTest(timeout = TIMEOUT) {
      val remuxed = remuxedForTheClip()
      val built = resolved(compositionOf { clip(source) }).toAvComposition(root)

      stillHeld(remuxed) shouldBe true

      built.discard()

      stillHeld(remuxed) shouldBe false
    }

  @Test
  fun `a composition replaced and discarded gives its source back`() =
    runTest(timeout = TIMEOUT) {
      val remuxed = remuxedForTheClip()
      val resolved = resolved(compositionOf { clip(source) })
      val first = resolved.toAvComposition(root)
      val second = resolved.toAvComposition(root)

      first.discard()
      stillHeld(remuxed) shouldBe true

      second.discard()
      stillHeld(remuxed) shouldBe false
    }

  @Test
  fun `an export that fails gives its source back`() =
    runTest(timeout = TIMEOUT) {
      val remuxed = remuxedForTheClip()
      val resolved = resolved(compositionOf { clip(source) })

      val finished =
        withContext(Dispatchers.Default) {
          driver().export(resolved, MediaSink.ofPath("relative/filmstrip-consumer-leases.mp4")).toList()
        }

      finished.last().shouldBeInstanceOf<ExportStatus.Failure>()
      stillHeld(remuxed) shouldBe false
    }

  @Test
  fun `an export that is cancelled after it starts gives its source back`() =
    runTest(timeout = TIMEOUT) {
      val remuxed = remuxedForTheClip()
      val resolved = resolved(compositionOf { clip(source) })
      val output = MediaSink.ofPath(TestScratch.directory + "filmstrip-consumer-leases-cancelled.mp4")

      withContext(Dispatchers.Default) { driver().export(resolved, output).first() }

      stillHeld(remuxed) shouldBe false
    }

  @Test
  fun `a probe gives its source back`() =
    runTest(timeout = TIMEOUT) {
      val remuxed = remuxedForTheClip(AppleScratch.defaultRoot)

      Filmstrip { avFoundationBackend() }.probe(source).shouldBeInstanceOf<ProbeResult.Success>()

      stillHeld(remuxed, AppleScratch.defaultRoot) shouldBe false
    }

  private companion object {
    val TIMEOUT = 5.minutes
    val UNUSED_PROBER = MediaProber { error("No probe is expected here.") }
  }
}

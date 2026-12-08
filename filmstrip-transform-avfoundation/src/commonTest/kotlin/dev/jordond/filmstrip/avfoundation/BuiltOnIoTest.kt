package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.builtOnIo
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVMutableComposition
import platform.Foundation.NSFileManager
import kotlin.coroutines.coroutineContext
import kotlin.test.Test

class BuiltOnIoTest {
  private val root = TestScratch.directory + "filmstrip-built-on-io/"
  private var file: String? = null

  private suspend fun built(): AvComposition {
    val leases = SourceLeases()
    val lease = MediaBytesFile.leaseDerivedFile(root, "key", "mp4", FAMILY, 0) { it.write(byteArrayOf(1)) }
    file = lease.path
    leases.hold(lease)
    return AvComposition(
      composition = AVMutableComposition(),
      videoComposition = null,
      encodesHdr = false,
      transfer = null,
      laidSpans = emptyList(),
      chain = null,
      drawnByCompositor = false,
      timedByGrid = false,
      leases = leases,
    )
  }

  @Test
  fun `a composition handed back keeps its claims`() =
    runTest {
      val handed = builtOnIo { built() }

      NSFileManager.defaultManager.fileExistsAtPath(file!!) shouldBe true

      handed.discard()

      supersededAndGone() shouldBe true
    }

  @Test
  fun `a caller cancelled as the build returns gives its claims back`() =
    runTest {
      val outcome = CompletableDeferred<Throwable?>()
      val caller =
        launch {
          val self = coroutineContext[Job]!!
          outcome.complete(
            try {
              builtOnIo {
                self.cancel()
                built()
              }
              null
            } catch (cancelled: CancellationException) {
              cancelled
            },
          )
        }
      caller.join()

      (outcome.await() is CancellationException) shouldBe true
      supersededAndGone() shouldBe true
    }

  private suspend fun supersededAndGone(): Boolean {
    MediaBytesFile.leaseDerivedFile(root, "newer", "mp4", FAMILY, 0) { it.write(byteArrayOf(2)) }.close()
    return !NSFileManager.defaultManager.fileExistsAtPath(file!!)
  }

  private companion object {
    const val FAMILY = "built-on-io"
  }
}

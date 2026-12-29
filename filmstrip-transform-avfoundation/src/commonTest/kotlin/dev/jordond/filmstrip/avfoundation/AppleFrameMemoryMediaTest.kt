package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.longs.shouldBeLessThan
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.darwin.KERN_SUCCESS
import platform.darwin.TASK_VM_INFO
import platform.darwin.integer_tVar
import platform.darwin.mach_msg_type_number_tVar
import platform.darwin.mach_task_self_
import platform.darwin.natural_tVar
import platform.darwin.task_info
import platform.darwin.task_vm_info_data_t
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class AppleFrameMemoryMediaTest : AppleExportCase() {
  private val source = temporaryPath("frame-memory-source")
  private val output = temporaryPath("frame-memory")

  @AfterTest
  fun removeFiles() {
    remove(source)
    remove(output)
  }

  @Test
  fun `an export lets go of the frames it drew`() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) { assertGrowsUnderTheLimit() }
    }

  private suspend fun assertGrowsUnderTheLimit() =
    coroutineScope {
      writeOffGridClip(source, side = SIDE)
      val composition = compositionOf { track { repeat(PASSES) { clip(MediaSource.ofPath(source)) } } }

      val before = footprint()
      var peak = before
      val watch =
        launch {
          while (isActive) {
            peak = maxOf(peak, footprint())
            delay(SAMPLE)
          }
        }
      loopExported(composition, SPEC, output)
      watch.cancel()
      val grown = (peak - before) / MEGABYTE
      withClue("the export grew the process by $grown MB") {
        grown shouldBeLessThan LIMIT_MEGABYTES
      }
    }

  private fun footprint(): Long =
    memScoped {
      val info = alloc<task_vm_info_data_t>()
      val count = alloc<mach_msg_type_number_tVar>()
      count.value = (sizeOf<task_vm_info_data_t>() / sizeOf<natural_tVar>()).toUInt()
      val asked = task_info(mach_task_self_, TASK_VM_INFO.toUInt(), info.ptr.reinterpret<integer_tVar>(), count.ptr)
      check(asked == KERN_SUCCESS) { "task_info gave $asked" }
      info.phys_footprint.toLong()
    }

  private companion object {
    val SAMPLE = 20.milliseconds
    val SPEC = ExportSpec(heightPx = SIDE)
    const val SIDE = 2160
    const val PASSES = 12
    const val MEGABYTE = 1024L * 1024
    const val LIMIT_MEGABYTES = 800L
  }
}

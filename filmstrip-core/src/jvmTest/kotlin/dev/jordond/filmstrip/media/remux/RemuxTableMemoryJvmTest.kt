package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory
import kotlin.test.Test

class RemuxTableMemoryJvmTest {
  private fun track() =
    RemuxTrack(
      1,
      RemuxKind.Video,
      "V_MPEG4/ISO/AVC",
      byteArrayOf(1, 0x42, 0, 0x1E),
      0,
      true,
      null,
      1000,
      null,
      RemuxVideo(16, 16, 16, 16, null, null),
      null,
      ByteArray(0),
    )

  private fun allocatedBytes(): Long =
    (ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean).getThreadAllocatedBytes(
      Thread.currentThread().id,
    )

  private fun tablesOf(count: Int): SampleTables {
    val tables = SampleTables(listOf(track(), track()))
    var group = 0
    var left = 0
    var current = 1
    for (i in 0 until count) {
      if (left == 0) {
        current = 1 - current
        left = GROUPS[group++ % GROUPS.size]
      }
      left--
      val reordered = if (i % 2 == 0) i + 1 else i - 1
      val jitter = (i * JITTER_STEP) % JITTER_SPAN
      val pts = reordered * 40L + jitter
      tables.add(RemuxPacket(current, pts, if (i % 3 == 0) -1 else 40, true, ByteArray(0), 1000L + i, 0))
    }
    return tables
  }

  private fun listsIn(type: Class<*>): Int = type.declaredFields.count { it.type == LongList::class.java }

  private fun capacityOf(list: LongList): Int {
    val field = LongList::class.java.getDeclaredField("items")
    field.isAccessible = true
    return (field.get(list) as LongArray).size
  }

  @Test
  fun `the tables hold the number of lists the cap counts`() {
    (listsIn(SampleTables::class.java) + listsIn(TrackSamples::class.java)).toLong() shouldBe SAMPLE_LISTS
  }

  @Test
  fun `a list never holds more than the growth the cap counts`() {
    val tables = tablesOf(SAMPLES)

    listOf(tables.arrival, tables.samples[0].pts, tables.samples[1].sizes).forEach { list ->
      capacityOf(list).toLong() shouldBeLessThanOrEqual LIST_GROWTH * list.size
    }
  }

  @Test
  fun `the timing arrays a track builds are the ones the cap counts`() {
    val tables = tablesOf(SAMPLES)
    val before = allocatedBytes()
    val timings = tables.samples.mapIndexed { index, table -> TrackTiming(tables.tracks[index], table) }
    val perSample = (allocatedBytes() - before) / SAMPLES

    perSample shouldBeLessThanOrEqual TIMING_ARRAYS * LONG_BYTES
    timings.size shouldBe 2
  }

  @Test
  fun `the boxes a sample table writes are the bytes the cap counts`() {
    val tables = tablesOf(SAMPLES)
    val written =
      tables.samples.mapIndexed { index, table -> TrackTiming(tables.tracks[index], table).sampleTable(true, 0).size }

    (written.sum() / SAMPLES) shouldBeLessThanOrEqual BOX_BYTES_PER_SAMPLE
  }

  private companion object {
    const val SAMPLES = 400_000
    const val JITTER_STEP = 7919
    const val JITTER_SPAN = 13
    val GROUPS = intArrayOf(1, 2, 1, 3, 1, 1, 2)
  }
}

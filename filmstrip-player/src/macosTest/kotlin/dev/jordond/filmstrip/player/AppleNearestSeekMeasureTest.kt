package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.interop.AvSyncReader
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.bgraVideoOutput
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemOutput
import platform.AVFoundation.AVPlayerItemVideoOutput
import platform.AVFoundation.addOutput
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.CoreMedia.CMTime
import platform.CoreVideo.CVPixelBufferRelease
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
class AppleNearestSeekMeasureTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a nearest seek near a key is no slower than an exact one`() =
    contractTest(timeout = 30.minutes) { scope ->
      val path =
        AppleClipParity.export(
          Composition(
            tracks =
              listOf(
                Track(
                  List(REPEATS) {
                    Clip(MediaSource.ofPath(appleFixture(LONG)), TimeRange.of(Duration.ZERO, 5.seconds))
                  },
                ),
              ),
          ),
          ExportSpec(keyFrameInterval = KEY_SPACING),
        )
      val source = MediaSource.ofPath(path)
      val keys = keysOf(source)
      keys.zipWithNext { a, b -> b - a }.forEach { it shouldBeGreaterThanOrEqualTo KEY_SPACING - 1.seconds }
      keys shouldHaveAtLeastSize MIN_KEYS

      val interior = keys.drop(1).dropLast(1)
      val targets =
        interior
          .flatMap { key ->
            listOf(
              Target(Spot.AfterKey, key + NEAR),
              Target(Spot.BeforeKey, key - NEAR),
              Target(Spot.Deep, key + DEEP),
            )
          }.shuffled(Random(SEED))
      val resets = interior.map { it + DEEP }

      val exact = mutableMapOf<Spot, MutableList<Long>>()
      val nearest = mutableMapOf<Spot, MutableList<Long>>()
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        engine
          .awaitComposition(Composition(tracks = listOf(Track(listOf(Clip(source))))))
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
        val output = bgraVideoOutput()
        item.addOutput(output as AVPlayerItemOutput)

        suspend fun timed(
          to: Duration,
          accuracy: SeekAccuracy,
        ): Long = engine.timedSeek(recorder, item, output, to, accuracy)

        targets.forEach { timed(it.at, SeekAccuracy.Exact) }
        repeat(ROUNDS) { round ->
          targets.forEachIndexed { index, target ->
            val order = if ((index + round) % 2 == 0) EXACT_FIRST else NEAREST_FIRST
            for (accuracy in order) {
              timed(resets[(index + round) % resets.size], SeekAccuracy.Exact)
              val into = if (accuracy == SeekAccuracy.Exact) exact else nearest
              into.getOrPut(target.spot) { mutableListOf() } += timed(target.at, accuracy)
            }
          }
        }
      }

      fun Map<Spot, List<Long>>.near(): List<Long> = (get(Spot.AfterKey).orEmpty() + get(Spot.BeforeKey).orEmpty())
      println("MEASURE keys $keys")
      println("MEASURE exact deep ${exact.getValue(Spot.Deep).summary()}")
      println("MEASURE exact after key ${exact.getValue(Spot.AfterKey).summary()}")
      println("MEASURE exact before key ${exact.getValue(Spot.BeforeKey).summary()}")
      println("MEASURE exact near key ${exact.near().summary()}")
      println("MEASURE nearest after key ${nearest.getValue(Spot.AfterKey).summary()}")
      println("MEASURE nearest before key ${nearest.getValue(Spot.BeforeKey).summary()}")
      println("MEASURE nearest near key ${nearest.near().summary()}")
      println("MEASURE nearest deep ${nearest.getValue(Spot.Deep).summary()}")
      nearest.near().median() shouldBeLessThanOrEqual exact.near().median()
    }

  private suspend fun keysOf(source: MediaSource): List<Duration> {
    val reader = AvSyncReader(AppleScratch.defaultRoot)
    try {
      val keys = mutableListOf<Duration>()
      var at = Duration.ZERO
      while (true) {
        val neighbours = reader.read(source, KeyAsk(at, Duration.ZERO, FILE_END)) ?: fail("no keys read at $at")
        if (keys.isEmpty()) keys += neighbours.before ?: fail("no key at the start")
        keys += neighbours.after ?: return keys
        at = keys.last()
      }
    } finally {
      reader.close()
    }
  }

  private suspend fun AvPlayerEngine.timedSeek(
    recorder: ContractRecorder,
    item: AVPlayerItem,
    output: AVPlayerItemVideoOutput,
    to: Duration,
    accuracy: SeekAccuracy,
  ): Long {
    val before = recorder.seekCompletions.size
    val start = TimeSource.Monotonic.markNow()
    seekTo(to, accuracy)
    awaitContract("the seek to $to to complete", timeout = 30.seconds) { recorder.seekCompletions.size > before }
    drainCallbacks()
    val time = item.currentTime()
    val reached = time.toDuration()
    awaitContract("the frame of the seek to $to", timeout = 30.seconds) {
      memScoped {
        val display = alloc<CMTime>()
        val buffer = output.copyPixelBufferForItemTime(time, itemTimeForDisplay = display.ptr)
        if (buffer == null) {
          false
        } else {
          CVPixelBufferRelease(buffer)
          display.readValue().toDuration() >= reached - 1.milliseconds
        }
      }
    }
    return start.elapsedNow().inWholeMilliseconds
  }

  private enum class Spot { AfterKey, BeforeKey, Deep }

  private class Target(
    val spot: Spot,
    val at: Duration,
  )

  private fun List<Long>.median(): Long = sorted()[size / 2]

  private fun List<Long>.summary(): String {
    val sorted = sorted()
    return "median ${sorted[size / 2]} ms, p90 ${sorted[size * 9 / 10]} ms, max ${sorted.last()} ms, n $size"
  }

  private companion object {
    const val LONG = "apple_export_long.mp4"
    const val REPEATS = 6
    const val ROUNDS = 3
    const val SEED = 7
    val EXACT_FIRST = listOf(SeekAccuracy.Exact, SeekAccuracy.Nearest)
    val NEAREST_FIRST = EXACT_FIRST.reversed()
    const val MIN_KEYS = 4
    val KEY_SPACING: Duration = 6.seconds
    val NEAR: Duration = 100.milliseconds
    val DEEP: Duration = 3.seconds
    val FILE_END: Duration = 10.minutes
  }
}

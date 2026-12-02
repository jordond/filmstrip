package dev.jordond.filmstrip.avfoundation.internal.still

import dev.jordond.filmstrip.avfoundation.internal.chain.CoreImageChain
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.FrameRate
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.naturalSize
import platform.AVFoundation.naturalTimeScale
import platform.AVFoundation.nominalFrameRate
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.posix.rename
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal class StillSeed(
  val track: AVAssetTrack,
  val length: Duration,
)

internal sealed interface SeedAttempt {
  class Opened(
    val asset: AVURLAsset,
  ) : SeedAttempt

  data object Slow : SeedAttempt

  data object Failed : SeedAttempt
}

@OptIn(ExperimentalForeignApi::class)
internal fun stillSeed(
  frameRate: FrameRate,
  root: String = AppleScratch.defaultRoot,
): StillSeed? {
  val lock = seedLockFor(frameRate)
  lock.lock()
  try {
    val asset = seedAsset(frameRate, root) ?: return null
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
    val length = asset.duration.toDuration()
    return if (length <= Duration.ZERO) null else StillSeed(track, length)
  } finally {
    lock.unlock()
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun seedAsset(
  frameRate: FrameRate,
  root: String,
): AVURLAsset? {
  val path = stillSeedPath(frameRate, root)
  withSeeds { if (seeds.containsKey(path)) return seeds[path] }
  return openSeed(frameRate, root)
}

@OptIn(ExperimentalForeignApi::class)
private fun openSeed(
  frameRate: FrameRate,
  root: String,
): AVURLAsset? {
  val asset =
    when (val attempt = stillSeedAsset(frameRate, root)) {
      is SeedAttempt.Opened -> attempt.asset
      SeedAttempt.Slow -> return null
      SeedAttempt.Failed -> null
    }
  withSeeds { seeds[stillSeedPath(frameRate, root)] = asset }
  return asset
}

internal fun stillSeedPath(
  frameRate: FrameRate,
  root: String = AppleScratch.defaultRoot,
): String = root + SEED_NAME + frameRate.numerator + "-" + frameRate.denominator + SEED_EXTENSION

@OptIn(ExperimentalForeignApi::class)
internal fun stillSeedAsset(
  frameRate: FrameRate,
  root: String = AppleScratch.defaultRoot,
): SeedAttempt {
  val path = stillSeedPath(frameRate, root)
  return finishedSeed(path, frameRate)?.let(SeedAttempt::Opened) ?: writeStillSeed(path, frameRate, root)
}

internal fun seedLockFor(frameRate: FrameRate): NSLock = withSeeds { seedLocks.getOrPut(frameRate) { NSLock() } }

private inline fun <T> withSeeds(block: () -> T): T {
  tableLock.lock()
  try {
    return block()
  } finally {
    tableLock.unlock()
  }
}

private val tableLock = NSLock()

private val seeds = mutableMapOf<String, AVURLAsset?>()

private val seedLocks = mutableMapOf<FrameRate, NSLock>()

@OptIn(ExperimentalForeignApi::class)
private fun finishedSeed(
  path: String,
  frameRate: FrameRate,
): AVURLAsset? {
  if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null

  val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
  val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
  val frames = seedFrames(frameRate)

  val sized = track.naturalSize.useContents { width == SEED_SIDE.toDouble() && height == SEED_SIDE.toDouble() }
  val held = (asset.duration.toDuration() - STILL_SEED_LENGTH).absoluteValue <= STILL_SEED_LENGTH / frames
  val paced = abs(track.nominalFrameRate - frames / STILL_SEED_LENGTH.toDouble(DurationUnit.SECONDS)) < HALF_FRAME
  val timed = track.naturalTimeScale == MEDIA_TIMESCALE

  return asset.takeIf { sized && held && paced && timed }
}

@OptIn(ExperimentalForeignApi::class)
private fun writeStillSeed(
  path: String,
  frameRate: FrameRate,
  root: String,
): SeedAttempt {
  val staging = root + STAGING_NAME + NSUUID().UUIDString() + SEED_EXTENSION
  val write = writeSeedMovie(staging, frameRate)
  if (write != SeedWrite.Written || rename(staging, path) != 0) {
    NSFileManager.defaultManager.removeItemAtPath(staging, error = null)
    return if (write == SeedWrite.Slow) SeedAttempt.Slow else SeedAttempt.Failed
  }
  return SeedAttempt.Opened(AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null))
}

private const val SEED_NAME = "filmstrip-still-seed-"
private const val STAGING_NAME = SEED_NAME + "staging-"
private const val SEED_EXTENSION = ".mov"

private const val HALF_FRAME = 0.5

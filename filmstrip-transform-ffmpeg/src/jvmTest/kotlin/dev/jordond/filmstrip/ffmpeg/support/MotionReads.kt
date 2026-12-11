package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.motionFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.motionRuns
import dev.jordond.filmstrip.ffmpeg.internal.process.resolve
import kotlin.time.Duration

internal suspend fun <T> FilterFrames.withInputs(
  invocation: Invocation,
  toolchain: Toolchain,
  scratch: Scratch,
  at: Duration,
  feeds: LiveFeeds? = null,
  read: (List<String>) -> T,
): T {
  val motion = invocation.motionFeeds(scratch) { count -> engine.runtime.bindMotion(toolchain, count) }
  return try {
    val inputs = invocation.inputs.map { scratch.resolve(it.source, feeds, motion) }
    motion?.start(invocation.motionRuns(toolchain, scratch, inputs, at), at)
    read(inputs.map { it.path })
  } finally {
    motion?.close()
  }
}

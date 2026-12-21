package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.media.describe
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

internal class ResolvedInput(
  val path: String,
  val source: String?,
  val file: String = path,
)

internal fun Scratch.resolve(
  input: InputSource,
  feeds: LiveFeeds? = null,
  motion: MotionFeeds? = null,
): ResolvedInput =
  when (input) {
    is InputSource.OfPath -> {
      ResolvedInput(input.path, input.description)
    }
    is InputSource.OfPasses -> {
      val list = write(input.read.listText().encodeToByteArray(), PASS_LIST_EXTENSION)
      ResolvedInput(list, input.description, file = input.path)
    }
    is InputSource.OfImage -> {
      val path = materialise(input.image)
      ResolvedInput(path, input.image.describe().takeUnless { path.contains("://") })
    }
    is InputSource.Generated -> {
      ResolvedInput(input.description, source = null)
    }
    is InputSource.Live -> {
      ResolvedInput(checkNotNull(feeds) { UNBOUND_LIVE_INPUT }.urlOf(input), source = null)
    }
    is InputSource.Moving -> {
      ResolvedInput(checkNotNull(motion) { UNBOUND_MOTION }.urlOf(input), source = null)
    }
  }

private const val PASS_LIST_EXTENSION = "ffconcat"
private const val UNBOUND_MOTION = "A moving clip was resolved with no feeds bound for it."
private const val UNBOUND_LIVE_INPUT = "A live input was resolved with no feeds bound for it."

internal fun List<ResolvedInput>.missingSource(): String? =
  firstOrNull { it.source != null && !SystemFileSystem.exists(Path(it.file)) }?.source

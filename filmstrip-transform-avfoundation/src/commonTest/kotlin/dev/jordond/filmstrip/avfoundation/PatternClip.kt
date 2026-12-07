package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager

private const val PATTERN_CELL = 4
private const val PATTERN_CHECKER = 30
private const val PATTERN_COLUMN_RISE = 40
private const val PATTERN_ROW_RISE = 30

internal suspend fun patternClip(
  base: Int,
  name: String,
  frames: Int,
  size: Size = WIPE_SIZE,
): MediaSource {
  val path = TestScratch.directory + "filmstrip-apple-pattern-$name-${size.width}x${size.height}-$frames.mp4"
  if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
    withContext(Dispatchers.Default) {
      writePatternClip(path, frames, size.width, size.height) { x, y ->
        val checker = if ((x / PATTERN_CELL + y / PATTERN_CELL) % 2 == 0) PATTERN_CHECKER else 0
        val grey = base + PATTERN_COLUMN_RISE * x / size.width + PATTERN_ROW_RISE * y / size.height + checker
        Triple(grey, grey, grey)
      }
    }
  }
  return MediaSource.ofPath(path)
}

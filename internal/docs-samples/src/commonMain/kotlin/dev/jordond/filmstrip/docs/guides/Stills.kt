package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.still.StillBytes
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillResult
import dev.jordond.filmstrip.still.StillSpec
import dev.jordond.filmstrip.still.encodeStill
import dev.jordond.filmstrip.still.still
import kotlin.time.Duration.Companion.seconds

internal fun photoOnTimeline(): Composition {
  // region timeline
  val composition =
    compositionOf {
      image(ImageSource.ofPath("/path/to/title.jpg"), duration = 3.seconds)
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
    }
  // endregion
  return composition
}

internal fun photoAsLayer(): Composition {
  // region still-layer
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
      track {
        placement(NormalizedRect(0.6f, 0.05f, 0.95f, 0.35f))
        image(ImageSource.ofPath("/path/to/badge.png"), duration = 3.seconds)
      }
    }
  // endregion
  return composition
}

internal fun solidOnTimeline(): Composition {
  // region solid
  val composition =
    compositionOf {
      solid(ArgbColor(0xFF000000), duration = 1.seconds)
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
      solid(ArgbColor(0xFF1E3A5F), duration = 2.seconds)
    }
  // endregion
  return composition
}

internal fun solidsAlone(): Composition {
  // region solids-alone
  val composition =
    compositionOf {
      solid(ArgbColor(0xFF1E3A5F), duration = 3.seconds)
      frame(OutputFrame.Fixed(Size(1920, 1080)))
    }
  // endregion
  return composition
}

internal fun photoSpec(): ExportSpec {
  // region timeline-spec
  val spec = ExportSpec(heightPx = 1080, frameRate = FrameRate.of(30))
  // endregion
  return spec
}

internal suspend fun writeStill(
  filmstrip: Filmstrip,
  composition: Composition,
) {
  // region still
  val result =
    filmstrip.still(
      composition = composition,
      at = 3.seconds,
      to = MediaSink.ofPath("/path/to/poster.jpg"),
      spec = StillSpec(format = StillFormat.Jpeg, quality = 85, heightPx = 720),
    )

  when (result) {
    is StillResult.Success -> println("Wrote ${result.size} to ${result.output}")
    is StillResult.Failure -> println(result.error.message)
  }
  // endregion
}

internal suspend fun stillOfASource(filmstrip: Filmstrip) {
  // region still-source
  filmstrip.still(MediaSource.ofPath("/path/to/clip.mp4"), at = 1.seconds, to = MediaSink.Temporary)
  // endregion
}

internal suspend fun encodeFrame(frame: FrameResult.Success): ByteArray? {
  // region encode
  val encoded = frame.image.encodeStill(StillSpec(format = StillFormat.Png))
  // endregion
  return (encoded as? StillBytes.Success)?.bytes
}

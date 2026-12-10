package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal fun clipSpeed(): Composition {
  // region clip-speed
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/wave.mp4")) {
        trim(2.seconds..<8.seconds)
        speed(0.5)
        fadeIn(1.seconds)
      }
    }
  // endregion
  return composition
}

internal fun clipSpeedRamp(): Composition {
  // region clip-speed-ramp
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/jump.mp4")) {
        trim(0.seconds..<9.seconds)
        speed(
          ClipSpeed.Ramp(
            listOf(
              SpeedPoint(3.seconds, 1.0, Easing.EaseInOut),
              SpeedPoint(4.5.seconds, 0.25, Easing.EaseInOut),
              SpeedPoint(6.seconds, 1.0),
            ),
          ),
        )
      }
    }
  // endregion
  return composition
}

internal fun singleClip(): Composition {
  // region single-clip
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
    }
  // endregion
  return composition
}

internal fun trimmedClips(): Composition {
  // region trimmed-clips
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/intro.mp4")) {
        trim(start = 2.seconds, endExclusive = 6.seconds)
      }
      clip(MediaSource.ofPath("/path/to/main.mp4")) {
        trim(10.seconds..<40.seconds)
        fadeOut(1.seconds)
      }
    }
  // endregion
  return composition
}

internal fun snappedTrim(): Composition {
  // region snap-within
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4")) {
        trim(start = 12.seconds, endExclusive = 30.seconds)
        snapWithin(500.milliseconds)
      }
    }
  // endregion
  return composition
}

internal fun musicBed(): Composition {
  // region music-bed
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4")) {
        audio(AudioLevel.Volume(0.5f))
      }
      track(TrackContent.Audio) {
        clip(MediaSource.ofPath("/path/to/music.m4a"))
        audio(AudioLevel.Volume(0.3f))
        looping()
        fadeOut(2.seconds)
      }
    }
  // endregion
  return composition
}

internal fun layerPip(): Composition {
  // region layer-pip
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/game.mp4"))
      track(TrackContent.Video) {
        start(2.seconds)
        placement(NormalizedRect(0.62f, 0.05f, 0.95f, 0.38f), opacity = 0.9f)
        clip(MediaSource.ofPath("/path/to/face.mp4"))
      }
    }
  // endregion
  return composition
}

internal fun layerSplit(): Composition {
  // region layer-split
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/left.mp4"))
      track {
        placement(NormalizedRect(0.5f, 0f, 1f, 1f))
        clip(MediaSource.ofPath("/path/to/right.mp4")) {
          effects { crop(AspectRatio(8, 9)) }
        }
      }
      track {
        placement(NormalizedRect(0.05f, 0.8f, 0.3f, 0.95f))
        clip(MediaSource.ofPath("/path/to/logo.mp4"))
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun layerEdges(): Composition {
  // region layer-edges
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/game.mp4"))
      track(TrackContent.Video) {
        start(2.seconds)
        placement(NormalizedRect(0.62f, 0.05f, 0.95f, 0.38f))
        clip(MediaSource.ofPath("/path/to/face.mp4")) {
          transitionIn(Transition(TransitionKind.Dissolve, 500.milliseconds))
        }
        clip(MediaSource.ofPath("/path/to/reaction.mp4")) {
          transitionIn(Transition(TransitionKind.Wipe(TransitionEdge.Start), 500.milliseconds))
          transitionOut(Transition(TransitionKind.Dissolve, 500.milliseconds))
        }
      }
    }
  // endregion
  return composition
}

internal fun layerLoop(): Composition {
  // region layer-loop
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/game.mp4"))
      track(TrackContent.Video) {
        placement(NormalizedRect(0.05f, 0.62f, 0.3f, 0.95f))
        looping()
        clip(MediaSource.ofPath("/path/to/bug.mp4"))
      }
    }
  // endregion
  return composition
}

internal fun removeAudio(): Composition {
  // region remove-audio
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
      audio(AudioSpec.Remove)
    }
  // endregion
  return composition
}

internal fun fadeThroughColour(): Composition {
  // region fade-through
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/intro.mp4")) {
        trim(0.seconds..<8.seconds)
      }
      clip(MediaSource.ofPath("/path/to/main.mp4")) {
        trim(10.seconds..<40.seconds)
        transitionIn(TransitionKind.FadeThrough(ArgbColor.Black), 1.seconds)
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun transitionEdges(): Composition {
  // region transition-edges
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/intro.mp4")) {
        trim(0.seconds..<8.seconds)
        transitionIn(Transition(TransitionKind.Dissolve, 500.milliseconds))
      }
      clip(MediaSource.ofPath("/path/to/main.mp4")) {
        trim(10.seconds..<40.seconds)
        transitionOut(
          Transition(
            kind = TransitionKind.FadeThrough(ArgbColor.Black),
            duration = 2.seconds,
            audio = AudioCrossfade.Cut,
          ),
        )
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun dissolveBetweenClips(): Composition {
  // region dissolve
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/first.mp4")) {
        trim(0.seconds..<10.seconds)
      }
      clip(MediaSource.ofPath("/path/to/second.mp4")) {
        trim(5.seconds..<20.seconds)
        transitionIn(Transition(TransitionKind.Dissolve, 1.seconds, Easing.EaseInOut))
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun crossfadeSongs(): Composition {
  // region crossfade
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/clip.mp4"))
      track(TrackContent.Audio) {
        clip(MediaSource.ofPath("/path/to/first.m4a"))
        clip(MediaSource.ofPath("/path/to/second.m4a")) {
          transitionIn(Transition(TransitionKind.Dissolve, 3.seconds, audio = AudioCrossfade.Linear))
        }
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun wipeBetweenClips(): Composition {
  // region wipe
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/first.mp4")) {
        trim(0.seconds..<10.seconds)
      }
      clip(MediaSource.ofPath("/path/to/second.mp4")) {
        trim(5.seconds..<20.seconds)
        transitionIn(Transition(TransitionKind.Wipe(TransitionEdge.Start), 1.seconds))
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun slideBetweenClips(): Composition {
  // region slide
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/first.mp4")) {
        trim(0.seconds..<10.seconds)
      }
      clip(MediaSource.ofPath("/path/to/second.mp4")) {
        trim(5.seconds..<20.seconds)
        transitionIn(Transition(TransitionKind.Slide(TransitionEdge.Bottom), 1.seconds, Easing.EaseInOut))
      }
    }
  // endregion
  return composition
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun pushBetweenClips(): Composition {
  // region push
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/first.mp4")) {
        trim(0.seconds..<10.seconds)
      }
      clip(MediaSource.ofPath("/path/to/second.mp4")) {
        trim(5.seconds..<20.seconds)
        transitionIn(Transition(TransitionKind.Push(TransitionEdge.End), 1.seconds))
        transitionOut(Transition(TransitionKind.Push(TransitionEdge.Top), 1.seconds))
      }
    }
  // endregion
  return composition
}

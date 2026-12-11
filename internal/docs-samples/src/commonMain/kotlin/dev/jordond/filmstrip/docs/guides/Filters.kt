package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.filters.betamax.BetaSpeed
import dev.jordond.filmstrip.effects.filters.betamax.betamax
import dev.jordond.filmstrip.effects.filters.bloom.Bloom
import dev.jordond.filmstrip.effects.filters.bloom.bloom
import dev.jordond.filmstrip.effects.filters.camcorder.ClockStyle
import dev.jordond.filmstrip.effects.filters.camcorder.DateStyle
import dev.jordond.filmstrip.effects.filters.camcorder.RecordedAt
import dev.jordond.filmstrip.effects.filters.camcorder.camcorder
import dev.jordond.filmstrip.effects.filters.crt.crt
import dev.jordond.filmstrip.effects.filters.digicam.Digicam
import dev.jordond.filmstrip.effects.filters.digicam.digicam
import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.effects.filters.film.film
import dev.jordond.filmstrip.effects.filters.glitch.glitch
import dev.jordond.filmstrip.effects.filters.hi8.Hi8Speed
import dev.jordond.filmstrip.effects.filters.hi8.hi8
import dev.jordond.filmstrip.effects.filters.lut.CubeLut
import dev.jordond.filmstrip.effects.filters.lut.lut
import dev.jordond.filmstrip.effects.filters.nightvision.nightVision
import dev.jordond.filmstrip.effects.filters.pixel.PixelPalette
import dev.jordond.filmstrip.effects.filters.pixel.pixel
import dev.jordond.filmstrip.effects.filters.tape.Wobble
import dev.jordond.filmstrip.effects.filters.tape.tapeAudio
import dev.jordond.filmstrip.effects.filters.vhs.TapeSpeed
import dev.jordond.filmstrip.effects.filters.vhs.Tracking
import dev.jordond.filmstrip.effects.filters.vhs.TrackingSettle
import dev.jordond.filmstrip.effects.filters.vhs.vhs
import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal fun pixelLook(): Composition {
  // region pixel
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/arcade.mp4"))
      effects {
        pixel(cells = 96, dither = 0.5f, palette = PixelPalette.GameBoy)
      }
    }
  // endregion
  return composition
}

internal fun filmLook(): Composition {
  // region film
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        film(grain = 0.6f, halation = 0.4f)
      }
    }
  // endregion
  return composition
}

internal fun fadedPrint(): Composition {
  // region fadedPrint
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        film(breath = 0.5f, fade = 0.6f)
      }
    }
  // endregion
  return composition
}

internal fun super8Looks(): List<Composition> {
  // region super8
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        add(Film.Super8)
      }
    }
  val wornReel =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        film(grain = 0.9f, weave = 0.8f, flicker = 0.6f, dust = 0.7f, gate = 0.5f, leak = 0.6f, seed = 8)
      }
    }
  // endregion
  return listOf(composition, wornReel)
}

internal fun crtLook(): Composition {
  // region crt
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/arcade.mp4"))
      effects {
        crt(intensity = 0.75f)
      }
    }
  // endregion
  return composition
}

internal fun filmLeakLook(): Composition {
  // region film-leak
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        film(leak = 0.5f, seed = 3)
      }
    }
  // endregion
  return composition
}

internal fun bloomLook(): Composition {
  // region bloom
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/city-at-night.mp4"))
      effects {
        bloom(intensity = 0.6f, threshold = 0.6f, spread = 0.8f)
      }
    }
  val dreamy =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/city-at-night.mp4"))
      effects {
        add(Bloom.Dreamy)
      }
    }
  // endregion
  return composition
}

internal fun digicamLook(): Composition {
  // region digicam
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/birthday.mp4"))
      effects {
        digicam {
          sharpness(0.8f)
          noise(0.4f)
          stamp(RecordedAt(2003, 8, 21))
        }
      }
    }
  val ccd =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/birthday.mp4"))
      effects {
        add(Digicam.Ccd)
      }
    }
  // endregion
  return composition
}

internal fun glitchLook(): Composition {
  // region glitch
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/teaser.mp4"))
      effects {
        glitch(intensity = 0.6f, blocks = 0.5f, seed = 7)
      }
    }
  // endregion
  return composition
}

internal fun vhsLook(): Composition {
  // region vhs
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
      effects {
        vhs {
          intensity(0.6f)
          tape(TapeSpeed.LP)
          rolling(period = 6.seconds) { snow(0.5f) }
        }
      }
    }
  // endregion
  return composition
}

internal fun sharpVhsLook(): Composition {
  // region vhs-motion-blur
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
      effects {
        vhs {
          // Half the smear of a camcorder's shutter.
          motionBlur(0.5f)
        }
      }
    }
  // endregion
  return composition
}

internal fun settlingVhsLook(): Composition {
  // region vhs-settle
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/intro.mp4"))
      clip(MediaSource.ofPath("/path/to/home-movie.mp4")) {
        effects {
          vhs {
            intensity(0.5f)
            // Starts at full strength on the clip's first frame and eases to the intensity over four seconds.
            settle(from = 1f, over = 4.seconds)
            // A band that rolls down once from the clip's first frame and is gone after six seconds.
            rolling(period = 6.seconds, settle = TrackingSettle(over = 6.seconds))
          }
        }
      }
    }
  // endregion
  return composition
}

internal fun snowyVhsLead(): Composition {
  // region vhs-snow
  val composition =
    compositionOf {
      solid(ArgbColor(0xFF1E3A5F), duration = 1600.milliseconds)
      solid(ArgbColor(0xFF1E3A5F), duration = 400.milliseconds) {
        effects {
          vhs {
            // Snow over the whole frame on the first frame, gone by the clip's last.
            intensity(0f)
            snow(1f)
            tracking(Tracking.Off)
            settle(from = 1f, over = 400.milliseconds)
          }
        }
      }
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
    }
  // endregion
  return composition
}

internal fun betamaxLook(): Composition {
  // region betamax
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
      effects {
        betamax {
          intensity(0.8f)
          tape(BetaSpeed.I)
        }
      }
    }
  // endregion
  return composition
}

internal fun hi8Look(): Composition {
  // region hi8
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        hi8 {
          tape(Hi8Speed.LP)
          camcorder {
            rec()
            tape(Hi8Speed.LP)
          }
        }
      }
      audioEffects { tapeAudio { tape(Hi8Speed.LP) } }
    }
  // endregion
  return composition
}

internal fun tapeSound(): Composition {
  // region tape-audio
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
      effects { vhs { tape(TapeSpeed.LP) } }
      audioEffects {
        tapeAudio {
          tape(TapeSpeed.LP)
          hiss(0.5f)
          wow(Wobble(depth = 0.8f, rateHz = 0.5f))
        }
      }
    }
  // endregion
  return composition
}

internal fun lutLook(cubeFileText: String): Composition {
  // region lut
  val table = CubeLut.parse(cubeFileText)
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/holiday.mp4"))
      effects {
        lut(table, intensity = 0.75f)
      }
    }
  // endregion
  return composition
}

internal fun camcorderLook(): Composition {
  // region camcorder
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/birthday.mp4"))
      effects {
        camcorder {
          rec()
          counter(withFrames = true)
          battery(level = 0.25f)
          date(RecordedAt(1997, 6, 14, 15, 32), style = DateStyle.DayMonthYear)
          clock(ClockStyle.TwentyFourHour)
        }
      }
    }
  // endregion
  return composition
}

internal fun camcorderOrder(): Composition {
  // region camcorder-order
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/home-movie.mp4"))
      effects {
        // Recorded on the tape, degraded with the picture.
        vhs {
          camcorder {
            rec()
            date(RecordedAt(1997, 6, 14, 15, 32))
          }
        }
        // The VCR's own display, clean over the playback.
        camcorder { play() }
      }
    }
  // endregion
  return composition
}

internal fun nightVisionLook(): Composition {
  // region night-vision
  val composition =
    compositionOf {
      clip(MediaSource.ofPath("/path/to/backyard.mp4"))
      effects {
        nightVision(intensity = 0.8f)
      }
    }
  // endregion
  return composition
}

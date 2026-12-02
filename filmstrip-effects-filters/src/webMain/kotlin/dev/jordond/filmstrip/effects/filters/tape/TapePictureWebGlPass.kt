package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep
import kotlin.time.DurationUnit

internal fun tapePicturePass(
  look: TapeLook,
  span: TimeRange,
  previewClock: PreviewClock? = null,
): WebGlPass =
  WebGlPass(
    look.id.value,
    listOf(
      WebGlStep(
        name = "tape",
        fragmentSource = TapePictureShader.FRAGMENT,
        reads = mapOf(TapePictureShader.TEXTURE to WebGlStep.INPUT),
      ) { time, width, height ->
        buildMap {
          val frame = TapePictureFrame.of(look, time.toDouble(DurationUnit.SECONDS), span, previewClock)
          TapePictureShader.uniforms(look, frame).forEach { (name, value) ->
            put(name, floatArrayOf(value))
          }
          put(TapePictureShader.RESOLUTION, floatArrayOf(width.toFloat(), height.toFloat()))
          put(TapePictureShader.FLIP_V, floatArrayOf(1f))
        }
      },
    ),
  )

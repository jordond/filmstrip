package dev.jordond.filmstrip.effects.filters.internal

import androidx.media3.common.VideoFrameProcessingException
import dev.jordond.filmstrip.effects.GlStep
import dev.jordond.filmstrip.effects.StepShaderProgram

internal fun requireGles3(
  name: String,
  contextMajorVersion: Long,
) {
  if (contextMajorVersion < MIN_GLES_MAJOR) {
    throw VideoFrameProcessingException(
      "$name needs OpenGL ES $MIN_GLES_MAJOR, and this device's context is OpenGL ES $contextMajorVersion.",
    )
  }
}

internal fun List<FilterStep>.toGlSteps(fixed: Map<String, FloatArray> = emptyMap()): List<GlStep> =
  map { step ->
    GlStep(
      step.name,
      step.fragment,
      step.reads.mapValues { (_, source) -> if (source == FilterStep.INPUT) StepShaderProgram.INPUT else source },
      step.targetAt,
    ) { seconds, width, height -> step.uniformsAt(seconds, width, height) + fixed }
  }

internal val FULL_FRAME_VERTEX_SHADER =
  """
  #version 300 es
  in vec4 aFramePosition;
  out vec2 vUv;
  void main() {
    gl_Position = aFramePosition;
    vUv = aFramePosition.xy * 0.5 + 0.5;
  }
  """.trimIndent()

private const val MIN_GLES_MAJOR = 3L

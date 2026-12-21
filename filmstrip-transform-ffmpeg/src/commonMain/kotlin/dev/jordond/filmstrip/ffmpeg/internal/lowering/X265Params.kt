package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.ffmpeg.FfmpegConfig

internal class ExtraArguments(
  val x265Params: List<String>,
  val tail: List<String>,
)

internal fun Invocation.extraArguments(config: FfmpegConfig): ExtraArguments {
  val merges = !copy && videoLabel != null && videoEncoder == "libx265" && x265Params().isNotEmpty()
  if (!merges) return ExtraArguments(emptyList(), config.extraArgs)

  val lifted = mutableListOf<String>()
  val tail = mutableListOf<String>()
  var index = 0
  while (index < config.extraArgs.size) {
    val argument = config.extraArgs[index]
    if (argument in X265_PARAMS_SPELLINGS && index + 1 < config.extraArgs.size) {
      lifted += config.extraArgs[index + 1]
      index += 2
    } else {
      tail += argument
      index++
    }
  }
  return ExtraArguments(lifted, tail)
}

internal fun Invocation.x265Params(): List<String> =
  buildList {
    hdrTransfer?.let {
      add("colorprim=$HDR_PRIMARIES")
      add("transfer=${it.ffmpegTag}")
      add("colormatrix=$HDR_MATRIX")
      add("hdr10=1")
      add("repeat-headers=1")
    }
    if (output.size.width in X265_CUTREE_CRASH_WIDTHS) add("cutree=0")
    if (output.keyFrameSpacing != null) add("scenecut=0")
  }

private val X265_CUTREE_CRASH_WIDTHS = 34..48

internal const val X265_PARAMS_FLAG = "-x265-params"

private val X265_PARAMS_SPELLINGS = setOf(X265_PARAMS_FLAG, "$X265_PARAMS_FLAG:v", "$X265_PARAMS_FLAG:v:0")

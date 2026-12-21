package dev.jordond.filmstrip.ffmpeg.support

import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val EXPRESSION_SAMPLE_RATE = 1000

internal fun evaluatedOverSecond(expression: String): FloatArray {
  val process =
    ProcessBuilder(
      hostFfmpeg,
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "aevalsrc=exprs='$expression':s=$EXPRESSION_SAMPLE_RATE:d=1",
      "-f",
      "f32le",
      "-",
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
  val bytes = process.inputStream.readAllBytes()
  withClue("ffmpeg could not evaluate $expression") { (process.waitFor() == 0).shouldBeTrue() }
  val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
  return FloatArray(buffer.remaining()).also { buffer.get(it) }
}

package dev.jordond.filmstrip.media3.internal.alpha

internal class AlphaPlane(
  val width: Int,
  val height: Int,
  val timeUs: Long,
  val codes: ByteArray,
)

internal interface AlphaPlaneSource : AutoCloseable {
  fun planeAt(sourceTimeUs: Long): AlphaPlane
}

package dev.jordond.filmstrip.media3.internal.alpha

import java.io.ByteArrayOutputStream

internal class SyntheticFrame(
  val timeMs: Long,
  val alpha: ByteArray?,
)

internal fun keyPayload(): ByteArray = byteArrayOf(0, 0, 0, 0)

internal fun deltaPayload(): ByteArray = byteArrayOf(1, 0, 0, 0)

internal fun syntheticWebm(
  frames: List<SyntheticFrame>,
  framesPerCluster: Int,
  width: Int = 64,
  height: Int = 48,
  secondVideoTrack: Boolean = false,
  cueTimeMs: (Long) -> Long = { it },
): ByteArray {
  val info =
    element(
      ids(0x15, 0x49, 0xA9, 0x66),
      uint(ids(0x2A, 0xD7, 0xB1), 1_000_000L) + element(ids(0x44, 0x89), doubleBytes(frames.last().timeMs + 100.0)),
    )
  val tracks =
    element(
      ids(0x16, 0x54, 0xAE, 0x6B),
      (1..(if (secondVideoTrack) 2 else 1))
        .map { number ->
          element(
            ids(0xAE),
            uint(ids(0xD7), number.toLong()) +
              uint(ids(0x83), 1) +
              element(ids(0x86), "V_VP8".toByteArray()) +
              element(ids(0xE0), uint(ids(0xB0), width.toLong()) + uint(ids(0xBA), height.toLong())),
          )
        }.fold(ByteArray(0)) { all, next -> all + next },
    )
  val groups = frames.chunked(framesPerCluster)
  val cuesSize = cues(groups.map { it.first().timeMs to 0L }).size
  var position = info.size + tracks.size + cuesSize
  val clusters = ByteArrayOutputStream()
  val cuePoints = mutableListOf<Pair<Long, Long>>()
  for (group in groups) {
    cuePoints += cueTimeMs(group.first().timeMs) to position.toLong()
    val cluster = cluster(group, secondVideoTrack)
    clusters.write(cluster)
    position += cluster.size
  }
  val segment = info + tracks + cues(cuePoints) + clusters.toByteArray()
  val header = element(ids(0x1A, 0x45, 0xDF, 0xA3), element(ids(0x42, 0x82), "webm".toByteArray()))
  return header + element(ids(0x18, 0x53, 0x80, 0x67), segment)
}

private fun cluster(
  group: List<SyntheticFrame>,
  secondVideoTrack: Boolean,
): ByteArray {
  val base = group.first().timeMs
  val body = ByteArrayOutputStream()
  body.write(uint(ids(0xE7), base))
  for (frame in group) {
    val relative = (frame.timeMs - base).toInt()
    val block = byteArrayOf(0x81.toByte(), (relative shr 8).toByte(), relative.toByte(), 0, 9, 9, 9, 9)
    var content = element(ids(0xA1), block)
    if (frame.alpha != null) {
      content +=
        element(ids(0x75, 0xA1), element(ids(0xA6), uint(ids(0xEE), 1) + element(ids(0xA5), frame.alpha)))
    }
    body.write(element(ids(0xA0), content))
    if (secondVideoTrack) {
      val other = byteArrayOf(0x82.toByte(), (relative shr 8).toByte(), relative.toByte(), 0, 9, 9, 9, 9)
      val stray = element(ids(0x75, 0xA1), element(ids(0xA6), uint(ids(0xEE), 1) + element(ids(0xA5), byteArrayOf(7))))
      body.write(element(ids(0xA0), element(ids(0xA1), other) + stray))
    }
  }
  return element(ids(0x1F, 0x43, 0xB6, 0x75), body.toByteArray())
}

private fun cues(points: List<Pair<Long, Long>>): ByteArray =
  element(
    ids(0x1C, 0x53, 0xBB, 0x6B),
    points
      .map { (timeMs, position) ->
        element(
          ids(0xBB),
          uint(ids(0xB3), timeMs) +
            element(ids(0xB7), uint(ids(0xF7), 1) + uint(ids(0xF1), position)),
        )
      }.fold(ByteArray(0)) { all, next -> all + next },
  )

private fun ids(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

private fun element(
  id: ByteArray,
  content: ByteArray,
): ByteArray {
  val size = ByteArray(8) { if (it == 0) 1 else (content.size.toLong() shr (8 * (7 - it))).toByte() }
  return id + size + content
}

private fun uint(
  id: ByteArray,
  value: Long,
): ByteArray = element(id, ByteArray(8) { (value shr (8 * (7 - it))).toByte() })

private fun doubleBytes(value: Double): ByteArray {
  val bits = java.lang.Double.doubleToLongBits(value)
  return ByteArray(8) { (bits shr (8 * (7 - it))).toByte() }
}

package dev.jordond.filmstrip.media.remux

import java.io.File

internal class OraclePacket(
  val stream: Int,
  val pts: Long,
  val dts: Long?,
  val size: Long,
  val isKey: Boolean,
)

internal class OracleStream(
  val index: Int,
  val codec: String,
  val startTime: Double,
  val isDefault: Boolean,
  val language: String?,
)

internal class Oracle(
  val packets: List<OraclePacket>,
  val streams: List<OracleStream>,
  val formatStart: Double,
)

internal fun fixtureFile(name: String): File = File(checkNotNull(System.getProperty("filmstrip.fixtures")), name)

internal fun oracleOf(fixture: String): Oracle {
  val text =
    checkNotNull(Oracle::class.java.getResourceAsStream("/remux/${resourceName(fixture)}")) {
      "no oracle for $fixture"
    }.readBytes().decodeToString()
  return parseOracle(JsonReader(text).value())
}

private fun resourceName(fixture: String): String =
  if (fixture.endsWith(".json")) fixture else "${fixture.substringBeforeLast('.')}.packets.json"

@Suppress("UNCHECKED_CAST")
private fun parseOracle(root: Any?): Oracle {
  val map = root as Map<String, Any?>
  val packets =
    (map["packets"] as List<Map<String, Any?>>).map {
      OraclePacket(
        stream = (it["stream_index"] as Long).toInt(),
        pts = it["pts"] as Long,
        dts = it["dts"] as Long?,
        size = (it["size"] as String).toLong(),
        isKey = (it["flags"] as String).startsWith("K"),
      )
    }
  val streams =
    (map["streams"] as List<Map<String, Any?>>).map {
      OracleStream(
        index = (it["index"] as Long).toInt(),
        codec = it["codec_name"] as String,
        startTime = (it["start_time"] as String).toDouble(),
        isDefault = ((it["disposition"] as Map<String, Any?>?)?.get("default") as Long?) == 1L,
        language = (it["tags"] as Map<String, Any?>?)?.get("language") as String?,
      )
    }
  return Oracle(packets, streams, ((map["format"] as Map<String, Any?>)["start_time"] as String).toDouble())
}

internal class JsonReader(
  private val text: String,
) {
  private var at = 0

  fun value(): Any? {
    space()
    return when (val c = text[at]) {
      '{' -> obj()
      '[' -> list()
      '"' -> string()
      else -> if (c == 'n') null.also { at += 4 } else number()
    }
  }

  private fun space() {
    while (text[at].isWhitespace()) at++
  }

  private fun obj(): Map<String, Any?> {
    at++
    val out = LinkedHashMap<String, Any?>()
    space()
    if (text[at] == '}') return out.also { at++ }
    while (true) {
      space()
      val key = string()
      space()
      at++
      out[key] = value()
      space()
      if (text[at++] == '}') return out
    }
  }

  private fun list(): List<Any?> {
    at++
    val out = ArrayList<Any?>()
    space()
    if (text[at] == ']') return out.also { at++ }
    while (true) {
      out += value()
      space()
      if (text[at++] == ']') return out
    }
  }

  private fun string(): String {
    val start = ++at
    while (text[at] != '"') at++
    return text.substring(start, at++)
  }

  private fun number(): Any {
    val start = at
    while (at < text.length && (text[at].isDigit() || text[at] in "-+.eE")) at++
    val raw = text.substring(start, at)
    return raw.toLongOrNull() ?: raw.toDouble()
  }
}

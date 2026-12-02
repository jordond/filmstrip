package dev.jordond.filmstrip.test

public enum class HevcVui(
  public val videoSignalType: Boolean,
  public val fullRange: Boolean,
  public val color: CicpTag?,
  internal val configuration: String,
) {
  Unsignalled(
    videoSignalType = false,
    fullRange = false,
    color = null,
    configuration =
      HVCC_HEADER + HVCC_VPS +
        "a10001002542010103700000030090000003000003001ea020810596ea4932b80400000fa000000fa020" + HVCC_PPS,
  ),

  FullRange(
    videoSignalType = true,
    fullRange = true,
    color = null,
    configuration =
      HVCC_HEADER + HVCC_VPS +
        "a10001002642010103700000030090000003000003001ea020810596ea4932b9b02000007d000003007d01" + HVCC_PPS,
  ),

  FullRangeBt709(
    videoSignalType = true,
    fullRange = true,
    color = CicpTag(1, 13, 1, true),
    configuration =
      HVCC_HEADER + HVCC_VPS +
        "a10001002942010103700000030090000003000003001ea020810596ea4932b9b80868082000007d000003007d01" + HVCC_PPS,
  ),

  LimitedRangeBt709(
    videoSignalType = true,
    fullRange = false,
    color = CicpTag(1, 13, 1, false),
    configuration =
      HVCC_HEADER + HVCC_VPS +
        "a10001002942010103700000030090000003000003001ea020810596ea4932b9a80868082000007d000003007d01" + HVCC_PPS,
  ),

  FullRangeDisplayP3(
    videoSignalType = true,
    fullRange = true,
    color = CicpTag(12, 13, 1, true),
    configuration =
      HVCC_HEADER + HVCC_VPS +
        "a10001002942010103700000030090000003000003001ea020810596ea4932b9b86068082000007d000003007d01" + HVCC_PPS,
  ),
}

private const val HVCC_HEADER = "0103700000009000000000001ef000fcfdf8f800000f03"
private const val HVCC_VPS = "a00001001840010c01ffff03700000030090000003000003001eba0240"
private const val HVCC_PPS = "a2000100064401c1718112"

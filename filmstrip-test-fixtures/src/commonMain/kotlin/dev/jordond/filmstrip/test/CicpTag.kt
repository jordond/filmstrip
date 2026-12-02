package dev.jordond.filmstrip.test

public class CicpTag(
  public val primaries: Int,
  public val transfer: Int,
  public val matrix: Int,
  public val fullRange: Boolean,
) {
  override fun toString(): String = "$primaries/$transfer/$matrix ${if (fullRange) "full" else "limited"}"
}

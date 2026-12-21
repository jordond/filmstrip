package android.util

class Rational(
  val numerator: Int,
  val denominator: Int,
) {
  override fun equals(other: Any?): Boolean =
    other is Rational && numerator.toLong() * other.denominator == other.numerator.toLong() * denominator

  override fun hashCode(): Int = (numerator.toDouble() / denominator).hashCode()

  override fun toString(): String = "$numerator/$denominator"
}

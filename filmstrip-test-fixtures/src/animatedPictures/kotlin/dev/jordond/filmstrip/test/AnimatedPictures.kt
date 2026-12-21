package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public object AnimatedPictures {
  public enum class Disposal { None, Background, Previous }

  public enum class Blend { Source, Over }

  public class Tile internal constructor(
    public val name: String,
    public val width: Int,
    public val height: Int,
    private val paint: (x: Int, y: Int) -> Int,
    internal val webp: String?,
  ) {
    public fun texel(
      x: Int,
      y: Int,
    ): Int = paint(x, y)

    public val hasHole: Boolean
      get() = (0 until height).any { y -> (0 until width).any { x -> texel(x, y) ushr 24 == 0 } }

    public val isBinaryAlpha: Boolean
      get() = (0 until height).all { y -> (0 until width).all { x -> texel(x, y) ushr 24 in listOf(0, 255) } }

    override fun toString(): String = name
  }

  public class Op(
    public val x: Int,
    public val y: Int,
    public val tile: Tile,
    public val disposal: Disposal = Disposal.None,
    public val blend: Blend = Blend.Over,
    public val delayMillis: Int = FRAME_MILLIS,
  ) {
    override fun toString(): String = "${tile.name} at $x,$y $disposal $blend"
  }

  public class Fraction(
    public val numerator: Int,
    public val denominator: Int,
  ) {
    public val storedMillis: Int get() = numerator * MILLIS_PER_SECOND / (if (denominator == 0) 100 else denominator)

    override fun toString(): String = "$numerator/$denominator"
  }

  public object Tiles {
    public val RED: Tile = flat("red", 16, 12, 0xFFE02020.toInt(), WebpTileChunks.RED)

    public val GREEN: Tile = flat("green", 12, 12, 0xFF20C020.toInt(), WebpTileChunks.GREEN)

    public val YELLOW: Tile = flat("yellow", 10, 10, 0xFFE0E020.toInt(), WebpTileChunks.YELLOW)

    public val BLUE_HALF: Tile = flat("blue half", 8, 8, 0x802040E0.toInt(), WebpTileChunks.BLUE_HALF)

    public val GREEN_HOLE: Tile =
      Tile(
        "green hole",
        12,
        12,
        { x, y -> if (x in 4..7 && y in 4..7) 0 else 0xFF20C020.toInt() },
        WebpTileChunks.GREEN_HOLE,
      )

    public val FULL: Tile = flat("full", CANVAS_WIDTH, CANVAS_HEIGHT, 0xFF20E0E0.toInt(), null)

    public fun counter(index: Int): Tile {
      require(index in 0 until COUNTER_FRAMES) { "A counter tile is 0 to ${COUNTER_FRAMES - 1}, not $index." }
      return Tile(
        "counter $index",
        COUNTER_WIDTH,
        COUNTER_HEIGHT,
        { x, y -> CounterCells.texel(index, x, y) },
        WebpTileChunks.COUNTERS[index],
      )
    }

    public fun lossy(still: LossyWebpStill): Tile {
      val truth = still.truth()

      fun channel(
        x: Int,
        y: Int,
        offset: Int,
      ): Int = truth[(y * still.width + x) * 4 + offset].toInt() and BYTE_MASK
      return Tile(
        "lossy ${still.name}",
        still.width,
        still.height,
        { x, y ->
          (channel(x, y, 3) shl 24) or (channel(x, y, 0) shl 16) or (channel(x, y, 1) shl 8) or channel(x, y, 2)
        },
        still.frame,
      )
    }

    public fun solid(
      width: Int,
      height: Int,
      argb: Int,
    ): Tile = flat("solid ${argb.toUInt().toString(HEX)}", width, height, argb, null)

    public fun noisy(
      width: Int,
      height: Int,
      seed: Int,
    ): Tile =
      Tile("noisy $seed", width, height, { x, y ->
        var h = seed * -1640531535 + x * -2048144777 + y * -1028477379
        h = (h xor (h ushr 15)) * 739982445
        h xor (h ushr 12)
      }, null)

    private fun flat(
      name: String,
      width: Int,
      height: Int,
      argb: Int,
      webp: String?,
    ): Tile = Tile(name, width, height, { _, _ -> argb }, webp)
  }

  public val CANVAS: Size = Size(CANVAS_WIDTH, CANVAS_HEIGHT)

  public val COUNTER_CANVAS: Size = Size(96, 96)

  public val COUNTER_CELL: Size = Size(COUNTER_WIDTH, COUNTER_HEIGHT)

  public const val COUNTER_FRAMES: Int = 60

  public val SHARED: List<Op> =
    listOf(
      Op(0, 0, Tiles.RED),
      Op(8, 6, Tiles.GREEN_HOLE),
      Op(20, 4, Tiles.GREEN_HOLE, Disposal.Background),
      Op(4, 4, Tiles.GREEN_HOLE),
      Op(10, 8, Tiles.GREEN, Disposal.Background),
      Op(16, 12, Tiles.RED),
    )

  public val WITH_PREVIOUS: List<Op> =
    listOf(
      Op(0, 0, Tiles.RED, Disposal.Previous),
      Op(4, 4, Tiles.YELLOW),
      Op(8, 8, Tiles.GREEN, Disposal.Previous),
      Op(16, 12, Tiles.RED),
      Op(2, 2, Tiles.YELLOW, Disposal.Previous),
      Op(6, 6, Tiles.GREEN_HOLE),
    )

  public val WITH_SOURCE: List<Op> =
    listOf(
      Op(0, 0, Tiles.RED, blend = Blend.Source),
      Op(4, 4, Tiles.BLUE_HALF, blend = Blend.Source),
      Op(8, 4, Tiles.GREEN_HOLE, blend = Blend.Source),
      Op(24, 16, Tiles.BLUE_HALF),
      Op(12, 10, Tiles.YELLOW, Disposal.Background, Blend.Source),
      Op(0, 12, Tiles.RED),
    )

  public val DEFAULT_IS_FRAME: List<Op> =
    listOf(
      Op(0, 0, Tiles.FULL),
      Op(4, 4, Tiles.RED),
      Op(10, 10, Tiles.YELLOW, Disposal.Background),
    )

  public val LOSSY_FRAMES: List<Op> =
    listOf(
      Op(0, 0, Tiles.lossy(LossyWebpStills.EVEN)),
      Op(10, 8, Tiles.lossy(LossyWebpStills.ODD_WIDTH), Disposal.Background, Blend.Source),
      Op(4, 12, Tiles.RED),
    )

  public val GIF_DELAYS: List<Int> = listOf(0, 10, 20, 30, 250)

  public val STORED_DELAYS: List<Int> = listOf(0, 8, 10, 20, 250)

  public val FRACTIONS: List<Fraction> = listOf(Fraction(5, 0), Fraction(0, 0), Fraction(3, 100))

  public fun delayOps(delays: List<Int>): List<Op> = delays.map { Op(0, 0, Tiles.RED, delayMillis = it) }

  public fun counterOps(count: Int = COUNTER_FRAMES): List<Op> {
    require(count in 1..COUNTER_FRAMES) { "A counter file holds 1 to $COUNTER_FRAMES frames, not $count." }
    return List(count) { Op(0, 0, Tiles.counter(it)) }
  }

  public fun canvases(
    canvas: Size,
    ops: List<Op>,
  ): List<IntArray> {
    var current = IntArray(canvas.width * canvas.height)
    var before = current.copyOf()
    var previous: Op? = null
    val shown = mutableListOf<IntArray>()
    for (op in ops) {
      when (previous?.disposal) {
        Disposal.Background -> forEachTexel(previous) { cx, cy, _ -> current[cy * canvas.width + cx] = 0 }
        Disposal.Previous -> current = before.copyOf()
        else -> Unit
      }
      before = current.copyOf()
      forEachTexel(op) { cx, cy, texel ->
        val at = cy * canvas.width + cx
        current[at] = if (op.blend == Blend.Source) texel else over(texel, current[at])
      }
      shown += current.copyOf()
      previous = op
    }
    return shown
  }

  private inline fun forEachTexel(
    op: Op,
    visit: (x: Int, y: Int, texel: Int) -> Unit,
  ) {
    for (ty in 0 until op.tile.height) {
      for (tx in 0 until op.tile.width) visit(op.x + tx, op.y + ty, op.tile.texel(tx, ty))
    }
  }

  private fun over(
    source: Int,
    under: Int,
  ): Int {
    val sa = source ushr 24
    val ua = under ushr 24
    if (sa == BYTE_MASK) return source
    if (sa == 0) return under
    val s = sa / BYTE_MASK.toDouble()
    val u = ua / BYTE_MASK.toDouble()
    val a = s + u * (1 - s)

    fun channel(shift: Int): Int {
      val value = (((source shr shift) and BYTE_MASK) * s + ((under shr shift) and BYTE_MASK) * u * (1 - s)) / a
      return (value + 0.5).toInt()
    }
    return ((a * BYTE_MASK + 0.5).toInt() shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
  }

  internal const val FRAME_MILLIS: Int = 40
  internal const val MILLIS_PER_SECOND: Int = 1000
}

private const val HEX = 16
private const val CANVAS_WIDTH = 32
private const val CANVAS_HEIGHT = 24
private const val COUNTER_WIDTH = 32
private const val COUNTER_HEIGHT = 16

public object CounterCells {
  private const val BITS = 8
  private const val SQUARE_STEP = 3
  private const val SQUARE_LEFT = 2
  private const val SQUARE_ROW = 7
  private const val RGB = 0xFFFFFF
  private const val BACKGROUND = 0xFF2040E0.toInt()

  public fun texel(
    index: Int,
    x: Int,
    y: Int,
  ): Int {
    for (bit in 0 until BITS) {
      val left = SQUARE_LEFT + bit * SQUARE_STEP
      if (y in SQUARE_ROW..SQUARE_ROW + 1 && x in left..left + 1) {
        return if ((index shr (BITS - 1 - bit)) and 1 == 1) WHITE else BLACK
      }
    }
    return BACKGROUND
  }

  public fun indexOf(cell: IntArray): Int {
    val size = AnimatedPictures.COUNTER_CELL
    require(cell.size == size.width * size.height) { "A counter cell is ${size.width}x${size.height} texels." }
    var index = 0
    for (bit in 0 until BITS) {
      val texel = cell[SQUARE_ROW * size.width + SQUARE_LEFT + bit * SQUARE_STEP] and RGB
      require(texel == RGB || texel == 0) { "Square $bit holds ${texel.toString(16)}, neither black nor white." }
      index = (index shl 1) or (if (texel == RGB) 1 else 0)
    }
    return index
  }

  private const val WHITE = 0xFFFFFFFF.toInt()
  private const val BLACK = 0xFF000000.toInt()
}

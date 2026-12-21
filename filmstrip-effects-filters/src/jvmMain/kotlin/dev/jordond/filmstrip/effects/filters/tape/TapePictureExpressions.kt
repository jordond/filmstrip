package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.filters.internal.FilterNoise
import dev.jordond.filmstrip.effects.filters.internal.HASH_RANGE
import dev.jordond.filmstrip.effects.filters.internal.HashExpression
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.motion.pacedExpression
import kotlin.math.max
import kotlin.math.min

internal class TapePictureExpressions(
  private val seed: Int,
  private val params: TapePictureParams,
  val figures: TapePictureFigures = TapePictureFigures.constant(params),
) {
  fun displace(
    width: Int,
    margin: Int,
  ): FilterNode {
    val alpha = "clip(X-ld(8)*$width,$margin,${margin + width - 1})"
    return FilterNode(
      "geq",
      "lum" to shifted("lum", "0", LUMA_BLACK, width, margin),
      "cb" to shifted("cb", chromaShift(), CHROMA_ZERO, width, margin),
      "cr" to shifted("cr", chromaShift(), CHROMA_ZERO, width, margin),
      "a" to "${rowOpening("st(8,${rowShift()})")};0.5+alpha($alpha,Y)",
    )
  }

  fun premultiply(): FilterNode =
    FilterNode(
      "lut2",
      "c0" to "$LUMA_BLACK+floor((x-$LUMA_BLACK)*y/$FULL_SCALE+0.5)",
      "c1" to "$CHROMA_ZERO+floor((x-$CHROMA_ZERO)*y/$FULL_SCALE+0.5)",
      "c2" to "$CHROMA_ZERO+floor((x-$CHROMA_ZERO)*y/$FULL_SCALE+0.5)",
      "c3" to "x",
    )

  fun divide(): FilterNode =
    FilterNode(
      "lut2",
      "c0" to dividedBy(LUMA_BLACK),
      "c1" to dividedBy(CHROMA_ZERO),
      "c2" to dividedBy(CHROMA_ZERO),
      "c3" to "x",
    )

  fun displaceChromaAlpha(
    width: Int,
    margin: Int,
  ): FilterNode {
    val row = rowOpening("st(8,${rowShift()})", "st(7,(ld(8)+${chromaShift()})*$width*$CHROMA_SCALE)")
    val picture = "clip(X-ld(7),${margin / 2},${(margin + width - 1) / 2})"
    return FilterNode("geq", "lum" to "$row;0.5+lum($picture,Y)")
  }

  fun shiftOpening(vararg more: String): String =
    if (figures.moves) {
      rowOpening("st(8,${rowShift()})", *more, "st(0,ld($LEVEL_REGISTER))")
    } else {
      rowOpening("st(8,${rowShift()})", *more)
    }

  private fun dividedBy(black: Int) =
    "if(gt(y,0),clip($black+floor((x-$black)*$FULL_SCALE/y+0.5),0,$FULL_SCALE),$black)"

  fun grainMap(): FilterNode =
    FilterNode(
      "geq",
      "lum" to lumaGrainPlane(),
      "cb" to chromaGrainPlane(PASS_CB_NOISE),
      "cr" to chromaGrainPlane(PASS_CR_NOISE),
    )

  fun dropMap(): FilterNode {
    if (figures.moves) return movingDropMap()
    val chromaRow = onEachRow(prelude(), "st(4,${dropEvent()})", "st(7,${band()})")
    val gain = "(1-${params.trackingChromaLoss}*ld(7))*(1-${figures.snowWeight(ROW_LEVEL, "ld(7)")})*(1-(${dropout()}))"
    return FilterNode(
      "geq",
      "lum" to "${onEachRow(prelude(), "st(4,${dropEvent()})")};0.5+$FULL_SCALE*(${dropout()})",
      "cb" to "$chromaRow;0.5+$FULL_SCALE*$gain",
      "cr" to "$chromaRow;0.5+$FULL_SCALE*$gain",
    )
  }

  private fun movingDropMap(): FilterNode {
    val level = figures.levelAt("ld(2)")
    val roll = "st(4,${dropEvent()}-${figures.squared(level) { dropoutChance }})"
    val chromaRow =
      onEachRow(
        prelude(),
        roll,
        "st(7,${band(level = level)})",
        "st(8,${figures.snowWeight(level, "ld(7)")})",
      )
    val gain = "(1-${figures.chromaLoss(level)}*ld(7))*(1-ld(8))*(1-(${dropout("0")}))"
    return FilterNode(
      "geq",
      "lum" to "${onEachRow(prelude(), roll)};0.5+$FULL_SCALE*(${dropout("0")})",
      "cb" to "$chromaRow;0.5+$FULL_SCALE*$gain",
      "cr" to "$chromaRow;0.5+$FULL_SCALE*$gain",
    )
  }

  fun snowMask(): FilterNode {
    val level = if (figures.moves) figures.levelAt("ld(2)") else ROW_LEVEL
    val weight = figures.snowWeight(level, "ld(5)")
    return FilterNode(
      "geq",
      "lum" to "${onEachRow(prelude(), "st(5,${band(level = level)})")};0.5+$FULL_SCALE*($weight)",
      "cb" to "$MID_SCALE",
      "cr" to "$MID_SCALE",
    )
  }

  fun snowMap(): FilterNode {
    val cell = Cell(4, 7, 8, state = 6)
    val level = if (figures.moves) figures.levelAt("ld(2)") else ROW_LEVEL
    val liftOpening = if (figures.moves) listOf("st(2,${figures.linear(level) { lift }})") else emptyList()
    val row =
      onEachRow(
        prelude(),
        "st(5,${figures.snowWeight(level, "(${band(level = level)})")})",
        "st(4,${streakPhase(PASS_SNOW)})",
        stateOf(PASS_SNOW, cell),
        *liftOpening.toTypedArray(),
      )
    val value = "st(9,${streakAt(PASS_SNOW, SNOW_CELL, cell)});clip(0.5+${SNOW_CONTRAST * 0.5}*ld(9),0,1)"
    val snow = if (figures.moves) "(ld(2)+($value)*(1-ld(2)))" else "(${params.lift}+($value)*${1.0 - params.lift})"
    return FilterNode(
      "geq",
      "lum" to "$row;if(gt(ld(5),0),0.5+ld(5)*($LUMA_BLACK+$LUMA_CODES*$snow),0)",
      "cb" to "$MID_SCALE",
      "cr" to "$MID_SCALE",
    )
  }

  fun takeSnowWeight(stopsWithFrame: Boolean = false): FilterNode = lut2(stopsWithFrame, "0.5+x*(1-y/$FULL_SCALE)", "x")

  fun addSnow(stopsWithFrame: Boolean = false): FilterNode = lut2(stopsWithFrame, "min(x+y,$FULL_SCALE)", "x")

  fun grade(stopsWithFrame: Boolean = false): FilterNode {
    check(!figures.moves) { "A look that settles is graded by the rampGrade." }
    val lift = params.lift
    val chroma = "0.5+$CHROMA_ZERO+(x-$CHROMA_ZERO+(y-$MID_SCALE)/$chromaGrainScale)*(1-${params.desaturation})"
    return lut2(
      stopsWithFrame,
      "max(0,0.5+$LUMA_BLACK+$LUMA_CODES*$lift+(x+(y-$MID_SCALE)/$lumaGrainScale-$LUMA_BLACK)*(1-$lift))",
      chroma,
    )
  }

  fun landDropout(stopsWithFrame: Boolean = false): FilterNode {
    val chroma = "0.5+$CHROMA_ZERO+(x-$CHROMA_ZERO)*y/$FULL_SCALE"
    return lut2(stopsWithFrame, "0.5+x+($LUMA_WHITE-x)*y/$FULL_SCALE", chroma)
  }

  private fun lut2(
    stopsWithFrame: Boolean,
    luma: String,
    chroma: String,
  ): FilterNode {
    val planes = listOf("c0" to luma, "c1" to chroma, "c2" to chroma)
    return FilterNode("lut2", *(if (stopsWithFrame) listOf("shortest" to "1") + planes else planes).toTypedArray())
  }

  fun hash(
    pass: Int,
    tick: String,
    cell: String,
  ): String = hasher.hash(pass, tick, cell)

  private val hasher = HashExpression(seed)

  private val noise = figures.noise

  val lumaGrainScale = grainScale(LUMA_CODES * (noise.lumaNoise + noise.trackingNoise))
  val chromaGrainScale = grainScale(CHROMA_CODES * noise.chromaNoise)

  private fun grainScale(mostCodes: Double) = GRAIN_REACH / max(mostCodes, MIN_GRAIN_CODES)

  private fun unit(hashExpression: String) = "(($hashExpression)/$HASH_RANGE)"

  private fun signed(hashExpression: String) = "(${unit(hashExpression)}*2-1)"

  private val clockTick = tickExpression("T")

  private fun rowOpening(vararg more: String): String {
    val level = if (figures.moves) listOf("st($LEVEL_REGISTER,${figures.levelAt("ld(2)")})") else emptyList()
    return onEachRow(prelude(), *level.toTypedArray(), *more)
  }

  private fun chromaShift() = figures.linear(ROW_LEVEL) { chromaShift }

  private fun prelude() = "st(2,$clockTick);st(3,floor(Y*$VIRTUAL_ROWS/H))"

  private fun chromaPrelude() = "st(2,$clockTick);st(3,floor(floor(Y*$VIRTUAL_ROWS/H)/$CHROMA_NOISE_ROWS))"

  private fun onEachRow(vararg steps: String): String = "if(X,0,${steps.joinToString(";")})"

  private val x = "((X+0.5)/W)"

  private fun chromaCell() = STREAK * CHROMA_COARSENESS

  private fun shifted(
    plane: String,
    chromaShift: String,
    black: Int,
    width: Int,
    margin: Int,
  ): String {
    val at = "(((X+0.5)/SW-$margin)/$width-ld(8)-$chromaShift)"
    val inside = "(clip($at*$width+0.5,0,1)*clip((1-$at)*$width+0.5,0,1))"
    val read = "$plane(X-ld(7),Y)"
    val row =
      rowOpening(
        "st(8,${rowShift()})",
        "st(7,(ld(8)+$chromaShift)*$width*SW)",
        "st(5,$margin*SW+ld(7)+0.5*SW-0.5)",
        "st(6,($margin+$width)*SW+ld(7)-0.5*SW-0.5)",
      )
    return "$row;if(gte(X,ld(5))*lte(X,ld(6)),0.5+$read,0.5+$black+($read-$black)*$inside)"
  }

  private fun rowShift(): String {
    val phase = FilterNoise.unorm(FilterNoise.hash24(seed, PASS_WAVE, 0, 0))
    val seconds = "(ld(2)/$TICK_RATE)"
    val y = "((ld(3)+0.5)/$VIRTUAL_ROWS)"
    val wave =
      "${figures.linear(ROW_LEVEL) { wave }}*($WAVE_FIRST*sin($TAU*($WAVE_CYCLES*$y+$WAVE_HZ*$seconds+$phase))" +
        "+${1.0 - WAVE_FIRST}*sin($TAU*(${WAVE_SECOND_CYCLES * WAVE_CYCLES}*$y+${WAVE_SECOND_HZ * WAVE_HZ}*$seconds" +
        "+2*$phase)))"
    val into = "(ld(3)-${VIRTUAL_ROWS - TapePictureSignal.headRows})"
    val head =
      "if(gte($into,0),${figures.linear(
        ROW_LEVEL,
      ) { headShift }}*(1+$HEAD_WOBBLE*${signed(hash(PASS_HEAD, "ld(2)", "0"))})" +
        "*pow(($into+$HEAD_OFFSET)/${TapePictureSignal.headRows},$HEAD_POWER),0)"
    val jitter = "${figures.linear(ROW_LEVEL) { jitter }}*${signed(hash(PASS_JITTER, "ld(2)", "ld(3)"))}"
    return listOf(
      "st(4,$jitter)",
      "st(4,ld(4)+$wave)",
      "st(4,ld(4)+$head)",
      "st(5,${band(level = ROW_LEVEL)})",
      "if(gt(ld(5),0),st(4,ld(4)+${figures.linear(
        ROW_LEVEL,
      ) { trackingShift }}*ld(5)*${signed(hash(PASS_TRACK_SHIFT, "ld(2)", "ld(3)"))}),0)",
      "ld(4)",
    ).joinToString(";")
  }

  private fun band(
    tick: String = "ld(2)",
    row: String = "ld(3)",
    level: String = ROW_LEVEL,
  ): String {
    val on = if (figures.moves) "*gt($level,0)" else ""
    val distance = "st(1,abs(($row+0.5)/$VIRTUAL_ROWS-ld(1)));st(1,min(ld(1),1-ld(1)))"
    val edge = "clip(ld(1)/${params.trackingHalfHeight},0,1)"
    val fade = "(1-$edge*$edge*(3-2*$edge))"
    if (params.trackingRolls) {
      val anchor = params.trackingAnchorTicks
      val elapsed = if (anchor == 0) tick else "($tick-$anchor)"
      val centre = "st(1,$elapsed/${params.trackingPeriodTicks});st(1,ld(1)-floor(ld(1)))"
      if (params.trackingSettleTicks == 0.0) return "$centre;$distance;$fade$on"
      val progress = "st(0,clip(($tick-$anchor)/${params.trackingSettleTicks},0,1))"
      return "$progress;$centre;$distance;$fade*(1-${params.trackingSettleEasing.pacedExpression("ld(0)")})$on"
    }
    val windowTicks = TapePictureSignal.trackWindowTicks
    val window = "floor($tick/$windowTicks)"
    val phase = "(mod($tick,$windowTicks)/$windowTicks)"
    val roll = unit(hash(PASS_TRACK_EVENT, window, "0"))
    val start = unit(hash(PASS_TRACK_EVENT, window, "1"))
    val centre = "st(1,$start);st(1,ld(1)+${TRACK_DRIFT * TRACK_WINDOW_SECONDS}*$phase);st(1,ld(1)-floor(ld(1)))"
    val chance = figures.squared(level) { trackingChance }
    val from = params.trackingChanceFrom
    val to = params.trackingChanceTo
    if (from == to) return "if(gte($roll,$chance),0,$centre;$distance;sin(PI*$phase)*$fade)"
    val low = min(from, to)
    val high = max(from, to)
    val progress = "clip(($chance-$low)/${high - low},0,1)"
    val arrival = "(ld(0)-$low)/${high - low}*${1.0 - EVENT_FADE}"
    val presence = "if(lt(ld(0),$low),1,clip(($progress-$arrival)/$EVENT_FADE,0,1))"
    return "$centre;$distance;sin(PI*$phase)*$fade*(st(0,$roll);if(lt(ld(0),$high),$presence,0))"
  }

  private fun lumaGrainPlane(): String {
    val tick = clockTick
    val row = "floor(Y*$VIRTUAL_ROWS/H)"
    val level = if (figures.moves) figures.levelAt(tick) else ROW_LEVEL
    val start =
      onEachRow(
        "st(4,${streakPhase(PASS_LUMA_NOISE, tick, row)})",
        "st(5,${band(tick, row, level)})",
        "if(gt(ld(5),0),st(2,${streakPhase(PASS_TRACK_NOISE, tick, row)}),0)",
      )
    val lumaTerm = "${noise.lumaNoise}*(${streakAt(PASS_LUMA_NOISE, STREAK, Cell(4, 7, 8), tick, row)})"
    val tracking =
      "${noise.trackingNoise}*ld(5)*(${streakAt(PASS_TRACK_NOISE, TRACK_NOISE_CELL, Cell(2, 3, 9), tick, row)})"
    val grain = "if(gt(ld(5),0),st(6,$lumaTerm);ld(6)+$tracking,$lumaTerm)"
    return "$start;$MID_SCALE+0.5+$lumaGrainScale*$LUMA_CODES*($grain)"
  }

  private fun chromaGrainPlane(pass: Int): String {
    val cell = Cell(4, 7, 8, state = 5)
    val row = onEachRow(chromaPrelude(), "st(4,${streakPhase(pass)})", stateOf(pass, cell))
    val streak = streakAt(pass, chromaCell(), cell)
    return "$row;$MID_SCALE+0.5+$chromaGrainScale*$CHROMA_CODES*${noise.chromaNoise}*($streak)"
  }

  private fun streakPhase(
    pass: Int,
    tick: String = "ld(2)",
    row: String = "ld(3)",
  ) = unit(hash(pass, tick, row))

  private fun stateOf(
    pass: Int,
    cell: Cell,
  ) = "st(${cell.state},${hasher.state(pass, "ld(2)")})"

  private fun streakAt(
    pass: Int,
    cellLength: Double,
    cell: Cell,
    tick: String = "ld(2)",
    row: String = "ld(3)",
  ): String {
    val at = "$x/$cellLength+ld(${cell.phase})"
    val before = "((X-0.5)/W)/$cellLength+ld(${cell.phase})"
    val endOf = { end: Int ->
      val cellAt = "$row+(floor($at)+$end)*$ROW_CELL_STRIDE"
      signed(if (cell.state == null) hash(pass, tick, cellAt) else hasher.hashFrom("ld(${cell.state})", cellAt))
    }
    val a = endOf(1)
    val b = endOf(2)
    val next = "st(${cell.a},ld(${cell.b}));st(${cell.b},$b)"
    val both = "st(${cell.a},$a);st(${cell.b},$b)"
    val read = "if(X*eq(floor($before),floor($at)),0,if(X*eq(floor($before)+1,floor($at)),$next,$both))"
    val blend = "st(0,ld(0)-floor(ld(0)));ld(${cell.a})+(ld(${cell.b})-ld(${cell.a}))*ld(0)*ld(0)*(3-2*ld(0))"
    return "$read;st(0,$at);$blend"
  }

  private class Cell(
    val phase: Int,
    val a: Int,
    val b: Int,
    val state: Int? = null,
  )

  private fun dropEvent() = unit(hash(PASS_DROP_EVENT, "ld(2)", "ld(3)"))

  private fun dropout(threshold: String = "${params.dropoutChance}"): String {
    val start = unit(hash(PASS_DROP_POS, "ld(2)", "ld(3)"))
    val length = "(${params.dropoutLength}*($DROPOUT_LENGTH_MIN+$DROPOUT_LENGTH_SPREAD*${unit(
      hash(PASS_DROP_LEN, "ld(2)", "ld(3)"),
    )}))"
    val rise = smoothstep("0", "$DROPOUT_RISE*ld(5)", "ld(6)")
    val fall = smoothstep("$DROPOUT_FALL*ld(5)", "ld(5)", "ld(6)")
    val body = "st(6,$x-$start);st(5,$length);if(lt(ld(6),0)+gt(ld(6),ld(5)),0,$rise*(1-$fall))"
    return "if(gte(ld(4),$threshold),0,$body)"
  }

  private fun smoothstep(
    from: String,
    to: String,
    value: String,
  ): String {
    val t = "clip(($value-$from)/($to-$from),0,1)"
    return "($t*$t*(3-2*$t))"
  }

  private companion object {
    const val LEVEL_REGISTER = 9
    const val ROW_LEVEL = "ld($LEVEL_REGISTER)"
    const val TAU = 6.283185307179586
    const val CHROMA_SCALE = 0.5
  }
}

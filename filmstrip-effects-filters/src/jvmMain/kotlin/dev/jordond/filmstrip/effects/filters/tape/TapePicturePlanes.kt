package dev.jordond.filmstrip.effects.filters.tape

internal class TapePicturePlanes(
  private val seed: Int,
  private val figures: TapePictureFigures,
  private val paramsAt: (tick: Int) -> TapePictureParams,
  private val width: Int,
  private val height: Int,
  private val lumaGrainScale: Double,
  private val chromaGrainScale: Double,
) {
  private val chromaWidth = (width + 1) / 2
  private val chromaHeight = (height + 1) / 2
  private val lumaAcross = DoubleArray(width) { (it + 0.5) / width }
  private val chromaAcross = DoubleArray(chromaWidth) { (it + 0.5) / chromaWidth }

  fun grainAt(tick: Int): ByteArray {
    val params = paramsAt(tick)
    val noise = figures.noise
    val frame = newFrame()
    var at = 0
    for (y in 0 until height) {
      val row = TapePictureSignal.virtualRow(y, height)
      val band = TapePictureSignal.trackingWeight(seed, tick, row, params)
      for (x in lumaAcross) {
        var grain = noise.lumaNoise * TapePictureSignal.streak(seed, PASS_LUMA_NOISE, tick, row, x, STREAK)
        if (band > 0.0) {
          grain +=
            noise.trackingNoise * band *
            TapePictureSignal.streak(seed, PASS_TRACK_NOISE, tick, row, x, TRACK_NOISE_CELL)
        }
        frame[at++] = (MID_CODE + lumaGrainScale * LUMA_CODES * grain).toInt().toByte()
      }
    }
    at = chromaGrain(frame, at, PASS_CB_NOISE, tick, noise)
    chromaGrain(frame, at, PASS_CR_NOISE, tick, noise)
    return frame
  }

  fun dropAt(tick: Int): ByteArray {
    val params = paramsAt(tick)
    val frame = newFrame()
    var at = 0
    for (y in 0 until height) {
      val row = TapePictureSignal.virtualRow(y, height)
      for (x in lumaAcross) {
        frame[at++] = (ROUNDING + FULL_SCALE * TapePictureSignal.dropout(seed, tick, row, x, params)).toInt().toByte()
      }
    }
    repeat(2) {
      for (y in 0 until chromaHeight) {
        val row = TapePictureSignal.virtualRow(y, chromaHeight)
        val band = TapePictureSignal.trackingWeight(seed, tick, row, params)
        val kept = (1.0 - params.trackingChromaLoss * band) * (1.0 - TapePictureSignal.snowWeight(band, params))
        for (x in chromaAcross) {
          val gain = kept * (1.0 - TapePictureSignal.dropout(seed, tick, row, x, params))
          frame[at++] = (ROUNDING + FULL_SCALE * gain).toInt().toByte()
        }
      }
    }
    return frame
  }

  fun snowAt(
    tick: Int,
    weightWidth: Int,
  ): ByteArray {
    val params = paramsAt(tick)
    val wide = width + weightWidth
    val frame = ByteArray(wide * height + 2 * ((wide + 1) / 2) * chromaHeight)
    for (y in 0 until height) {
      val row = TapePictureSignal.virtualRow(y, height)
      val weight = TapePictureSignal.snowWeight(TapePictureSignal.trackingWeight(seed, tick, row, params), params)
      val at = y * wide
      if (weight > 0.0) {
        lumaAcross.forEachIndexed { column, x ->
          val snow = params.lift + TapePictureSignal.snowValue(seed, tick, row, x) * (1.0 - params.lift)
          frame[at + column] = (ROUNDING + weight * (LUMA_BLACK + LUMA_CODES * snow)).toInt().toByte()
        }
      }
      frame.fill((ROUNDING + FULL_SCALE * weight).toInt().toByte(), at + width, at + wide)
    }
    frame.fill(MID_SCALE.toByte(), wide * height, frame.size)
    return frame
  }

  private fun chromaGrain(
    frame: ByteArray,
    from: Int,
    pass: Int,
    tick: Int,
    noise: TapePictureParams,
  ): Int {
    var at = from
    val cell = STREAK * CHROMA_COARSENESS
    for (y in 0 until chromaHeight) {
      val row = TapePictureSignal.virtualRow(y, chromaHeight) / CHROMA_NOISE_ROWS
      for (x in chromaAcross) {
        val streak = TapePictureSignal.streak(seed, pass, tick, row, x, cell)
        frame[at++] = (MID_CODE + chromaGrainScale * CHROMA_CODES * noise.chromaNoise * streak).toInt().toByte()
      }
    }
    return at
  }

  private fun newFrame() = ByteArray(width * height + 2 * chromaWidth * chromaHeight)
}

private const val ROUNDING = 0.5
private const val MID_CODE = MID_SCALE + ROUNDING

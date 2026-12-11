package dev.jordond.filmstrip.effects.filters.vhs

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effects.filters.tape.TapeAudioFigures
import dev.jordond.filmstrip.effects.filters.tape.TapeLook
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.effects.filters.tape.TapeStock
import dev.jordond.filmstrip.effects.filters.tape.audioFiguresOf
import dev.jordond.filmstrip.effects.filters.tape.pictureStock
import kotlin.time.Duration

/**
 * Makes the frame look like it was played back from a VHS tape.
 *
 * Softens luma and smears chroma along each line, wobbles the lines, bends the bottom of the frame like a head switch,
 * and adds streaky noise, dropouts and a [Tracking] band. The pattern is a function of the frame's composition time
 * and its height as a fraction, so a seek or a smaller preview shows the same tape. With [TapeClock.Wall] a preview
 * draws the pattern from its own clock instead, so the tape keeps moving while the preview is paused.
 *
 * A [settle] starts the look weaker or stronger on the first frame of its scope and eases it to [intensity], the way a
 * deck locks onto a recording. The look at any frame is the look at the strength it has then. A settle counts from
 * where a frame sits in its run, so on a track it starts again on every clip, and on a looping track on every lap.
 *
 * A [snow] fills the whole frame with the streaked noise a tracking band draws, and drops its colour by the same
 * amount, the way a deck shows before it finds a recording. It follows the look's strength like every other figure, so
 * a [settle] from `1f` to an intensity of `0f` eases it out.
 *
 * The effect runs over the fill and under any overlay at the same scope, so a caption added next to it stays clean. A
 * clip overlay under a composition [Vhs] is part of the clip's frame by then, and is burned in with it.
 *
 * An HDR source tone maps to SDR first. `HdrMode.Auto` reports that as a concession naming this effect, and
 * `HdrMode.KeepHdr` is refused.
 *
 * Register the renderer with `filters()` on the builder. Without it `plan` refuses the effect by name. An Apple device
 * that cannot compile a Core Image Metal kernel, which takes an Apple6 GPU on iOS or on macOS 12, refuses it by name
 * too.
 *
 * @property intensity How strong the look is, from `0f` which leaves the frame alone to `1f`.
 * @property tape The tape speed, which sets how soft the picture is.
 * @property seed Picks the pattern of noise and events. Equal seeds draw the same tape.
 * @property tracking The band of mistracked tape that runs through the picture.
 * @property clock What the pattern moves with in a preview. An export draws the same tape for either.
 * @property settle How the look eases to its intensity from another strength, or null when it keeps one strength
 * throughout.
 * @property snow How far the whole frame mixes toward snow at full strength, from `0f` which keeps the picture to `1f`.
 * A tracking band snows by the larger of this and its own [Tracking] snow.
 * @property motionBlur How far moving footage smears along its motion, from `0f` which keeps every frame sharp to `1f`
 * for the shutter of a home video camera. Only video clips blur, and [intensity] scales it.
 * @throws IllegalArgumentException when [intensity], [snow] or [motionBlur] is outside `0f..1f`.
 */
@Immutable
@Poko
public class Vhs(
  override val intensity: Float = 1f,
  public val tape: TapeSpeed = TapeSpeed.EP,
  override val seed: Int = DEFAULT_SEED,
  override val tracking: Tracking = Tracking.Events(),
  override val clock: TapeClock = TapeClock.Composition,
  override val settle: TapeSettle? = null,
  public val snow: Float = 0f,
  override val motionBlur: Float = 1f,
) : TapeLook {
  init {
    require(intensity in 0f..1f) { "A VHS intensity has to be within 0 to 1, not $intensity." }
    require(motionBlur in 0f..1f) { "A VHS motion blur has to be within 0 to 1, not $motionBlur." }
    require(snow in 0f..1f) { "A VHS snow has to be within 0 to 1, not $snow." }
  }

  override val id: EffectId get() = ID

  override val stage: EffectStage get() = EffectStage.Composite

  override val beneathOverlays: Boolean get() = true

  override val requiresSdr: Boolean get() = true

  override val isInert: Boolean get() = intensity == 0f && (settle?.from ?: 0f) == 0f

  override val redrawsWhileHeld: Boolean get() = clock == TapeClock.Wall

  @InternalFilmstripApi
  override fun pictureParams(
    level: Double,
    scopeStart: Duration?,
  ): TapePictureParams = TapePictureParams.at(level, tape.pictureStock, this, scopeStart, snow)

  public companion object {
    /**
     * The id every plan and notice names this effect by.
     */
    public val ID: EffectId = EffectId("filmstrip.filters.vhs")

    /**
     * The seed a [Vhs] uses unless it is given one.
     */
    public val DEFAULT_SEED: Int = TapeLook.DEFAULT_SEED
  }
}

/**
 * What a [TapeLook] pattern moves with.
 *
 * An export always draws from composition time, so two exports of one edit match whichever is chosen. Thumbnails and
 * frames read out of an edit do the same.
 */
public enum class TapeClock {
  /**
   * The frame's composition time. A paused preview holds still, and a seek shows the pattern an export draws there.
   */
  Composition,

  /**
   * The preview's own clock. The noise, dropouts and tracking band keep moving while the preview is paused, the way a
   * paused tape does, and no longer match the export frame for frame.
   *
   * The JVM desktop preview draws through ffmpeg, which has no such clock, so it draws from composition time and
   * holds still when paused.
   */
  Wall,
}

/**
 * How long a VHS tape was stretched, and so how much picture detail it kept.
 *
 *
 *
 * @property lumaMHz The luma bandwidth, in megahertz.
 * @property chromaMHz The chroma bandwidth, in megahertz.
 */
public enum class TapeSpeed(
  public val lumaMHz: Double,
  public val chromaMHz: Double,
) : TapeStock {
  /**
   * Standard play, the sharpest of the three.
   */
  SP(lumaMHz = 1.6, chromaMHz = 0.32),

  /**
   * Long play, between the other two.
   */
  LP(lumaMHz = 1.35, chromaMHz = 0.30),

  /**
   * Extended play, the softest of the three.
   */
  EP(lumaMHz = 1.1, chromaMHz = 0.28),
  ;

  override val label: String get() = name

  @InternalFilmstripApi
  override fun audioFigures(): TapeAudioFigures = audioFiguresOf(this)
}

package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.edit.AudioEffectsBuilder
import dev.jordond.filmstrip.edit.FilmstripDsl
import dev.jordond.filmstrip.effects.filters.vhs.TapeSpeed

/**
 * Adds a [TapeAudio] sound described by [block].
 *
 * ```
 * audioEffects {
 *   tapeAudio {
 *     tape(TapeSpeed.SP)
 *     hiss(0.5f)
 *     wow(Wobble(depth = 0.8f, rateHz = 0.5f))
 *   }
 * }
 * ```
 */
public fun AudioEffectsBuilder.tapeAudio(block: TapeAudioBuilder.() -> Unit = {}): AudioEffectsBuilder =
  add(TapeAudioBuilder().apply(block).build())

/**
 * Describes a [TapeAudio]. Every value starts at the one [TapeAudio] uses unless it is given one.
 */
@FilmstripDsl
public class TapeAudioBuilder internal constructor() {
  private var intensity: Float = 1f
  private var tape: TapeStock = TapeSpeed.EP
  private var seed: Int = TapeLook.DEFAULT_SEED
  private var bandLimit: Float = 1f
  private var hiss: Float = 1f
  private var wow: Wobble = Wobble()
  private var flutter: Wobble = Wobble()
  private var mono: Boolean = true

  /**
   * Sets how strong the sound is, from `0f` which leaves the audio alone to `1f`.
   */
  public fun intensity(intensity: Float): TapeAudioBuilder = apply { this.intensity = intensity }

  /**
   * Sets the tape format and speed, which sets the band, the hiss and how far the pitch bends.
   */
  public fun tape(tape: TapeStock): TapeAudioBuilder = apply { this.tape = tape }

  /**
   * Sets the seed, which picks the hiss and where the wow and flutter start. Equal seeds play the same tape.
   */
  public fun seed(seed: Int): TapeAudioBuilder = apply { this.seed = seed }

  /**
   * Sets how far the band narrows toward the tape's own, from `0f` for the full band to `1f`.
   */
  public fun bandLimit(bandLimit: Float): TapeAudioBuilder = apply { this.bandLimit = bandLimit }

  /**
   * Sets how loud the hiss is against the tape's own, from `0f` for none to `1f`.
   */
  public fun hiss(hiss: Float): TapeAudioBuilder = apply { this.hiss = hiss }

  /**
   * Sets the slow bend in pitch.
   */
  public fun wow(wow: Wobble): TapeAudioBuilder = apply { this.wow = wow }

  /**
   * Sets the fast bend in pitch.
   */
  public fun flutter(flutter: Wobble): TapeAudioBuilder = apply { this.flutter = flutter }

  /**
   * Sets whether the channels are folded to one sound.
   */
  public fun mono(mono: Boolean): TapeAudioBuilder = apply { this.mono = mono }

  internal fun build(): TapeAudio = TapeAudio(intensity, tape, seed, bandLimit, hiss, wow, flutter, mono)
}

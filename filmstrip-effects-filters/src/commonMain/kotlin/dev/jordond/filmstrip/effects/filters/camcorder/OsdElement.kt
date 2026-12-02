@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.effects.filters.camcorder

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effects.filters.tape.TapeStock
import dev.jordond.filmstrip.internal.unlisted
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Duration

/**
 * One line of a [Camcorder]'s on screen display.
 *
 * Each element sits in its [corner]. Elements sharing a corner stack in the order they are declared, the first one on
 * top.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface OsdElement {
  /**
   * Returns this member's arm of [OsdElementArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): OsdElementArm

  /**
   * The corner of the frame this element sits in.
   */
  public val corner: OsdCorner

  /**
   * A red record dot blinking once a second, followed by `REC`.
   */
  @Poko
  public class Rec(
    override val corner: OsdCorner = OsdCorner.TopLeft,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Rec(this)
  }

  /**
   * The tape transport's [mode] as an icon and its label, like `PLAY` or `PAUSE`.
   */
  @Poko
  public class Transport(
    public val mode: TransportMode,
    override val corner: OsdCorner = OsdCorner.TopLeft,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Transport(this)
  }

  /**
   * The date in [style], reading [Camcorder.recordedAt] plus the composition time.
   */
  @Poko
  public class Date(
    public val style: DateStyle = DateStyle.MonthDayYear,
    override val corner: OsdCorner = OsdCorner.BottomLeft,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Date(this)
  }

  /**
   * The time of day in [style], reading [Camcorder.recordedAt] plus the composition time.
   */
  @Poko
  public class Clock(
    public val style: ClockStyle = ClockStyle.TwelveHour,
    override val corner: OsdCorner = OsdCorner.BottomLeft,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Clock(this)
  }

  /**
   * A tape counter reading [start] plus the composition time, as `0:00:00`.
   *
   * @property start Where the counter starts. Never negative.
   * @property withFrames Whether a frame count follows the seconds, as `0:00:00:00`, counted at the output frame rate.
   * @throws IllegalArgumentException when [start] is negative or infinite.
   */
  @Poko
  public class Counter(
    public val start: Duration = Duration.ZERO,
    public val withFrames: Boolean = false,
    override val corner: OsdCorner = OsdCorner.TopRight,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Counter(this)

    init {
      require(!start.isNegative() && start.isFinite()) { "A counter start can not be negative, not $start." }
    }
  }

  /**
   * A four step battery icon.
   *
   * @property level How full the battery is, from `0f` to `1f`. It shows as zero to three bars, rounded up.
   * @property blinkWhenLow Whether the icon blinks once a second while it shows one bar or none.
   * @throws IllegalArgumentException when [level] is outside `0f..1f`.
   */
  @Poko
  public class Battery(
    public val level: Float,
    public val blinkWhenLow: Boolean = true,
    override val corner: OsdCorner = OsdCorner.TopRight,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Battery(this)

    init {
      require(level in 0f..1f) { "A battery level has to be within 0 to 1, not $level." }
    }
  }

  /**
   * The tape [speed] as its label, like `SP` for a VHS tape at standard play or `B2` for a Betamax tape at its second
   * speed.
   */
  @Poko
  public class Tape(
    public val speed: TapeStock,
    override val corner: OsdCorner = OsdCorner.TopRight,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Tape(this)
  }

  /**
   * Fixed [text] in capitals.
   *
   * @property text The text, drawn from `A` to `Z`, `0` to `9`, space and `: . / - ' +`.
   * @throws IllegalArgumentException when [text] holds a character outside that set, naming it.
   */
  @Poko
  public class Label(
    public val text: String,
    override val corner: OsdCorner = OsdCorner.BottomRight,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Label(this)

    init {
      OsdFont.requireDrawable(text)
    }
  }

  /**
   * A digital camera's date stamp, like `'97 6 14`, reading [Camcorder.recordedAt] plus the composition time.
   *
   * It shows the last two digits of the year behind an apostrophe, then the month and the day with no padding. Unlike
   * every other element it draws in orange and has no black edge.
   */
  @Poko
  public class Stamp(
    override val corner: OsdCorner = OsdCorner.BottomRight,
  ) : OsdElement {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OsdElementArm = OsdElementArm.Stamp(this)
  }
}

/**
 * The sealed view of [OsdElement] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [OsdElement] with the same name and is reached through [OsdElement.arm]. It shares no
 * supertype with [OsdElement], so a consumer's list of members still infers [OsdElement].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface OsdElementArm {
  /**
   * The arm of [OsdElement.Rec].
   */
  @InternalFilmstripApi
  public class Rec(
    public val source: OsdElement.Rec,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Transport].
   */
  @InternalFilmstripApi
  public class Transport(
    public val source: OsdElement.Transport,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Date].
   */
  @InternalFilmstripApi
  public class Date(
    public val source: OsdElement.Date,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Clock].
   */
  @InternalFilmstripApi
  public class Clock(
    public val source: OsdElement.Clock,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Counter].
   */
  @InternalFilmstripApi
  public class Counter(
    public val source: OsdElement.Counter,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Battery].
   */
  @InternalFilmstripApi
  public class Battery(
    public val source: OsdElement.Battery,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Tape].
   */
  @InternalFilmstripApi
  public class Tape(
    public val source: OsdElement.Tape,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Label].
   */
  @InternalFilmstripApi
  public class Label(
    public val source: OsdElement.Label,
  ) : OsdElementArm

  /**
   * The arm of [OsdElement.Stamp].
   */
  @InternalFilmstripApi
  public class Stamp(
    public val source: OsdElement.Stamp,
  ) : OsdElementArm
}

/**
 * A corner of the frame, inset by the title safe margin.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class OsdCorner {
  /**
   * The top left corner, lines aligned to its left edge.
   */
  TopLeft,

  /**
   * The top right corner, lines aligned to its right edge.
   */
  TopRight,

  /**
   * The bottom left corner, lines aligned to its left edge.
   */
  BottomLeft,

  /**
   * The bottom right corner, lines aligned to its right edge.
   */
  BottomRight,
}

/**
 * What the tape transport is doing, shown by [OsdElement.Transport].
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class TransportMode {
  /**
   * A play triangle and `PLAY`.
   */
  Play,

  /**
   * Two pause bars and `PAUSE`.
   */
  Pause,

  /**
   * A stop square and `STOP`.
   */
  Stop,

  /**
   * Two triangles pointing left and `REW`.
   */
  Rewind,

  /**
   * Two triangles pointing right and `FF`.
   */
  FastForward,
}

/**
 * The order an [OsdElement.Date] shows its parts in.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class DateStyle {
  /**
   * `JUN.14 1997`.
   */
  MonthDayYear,

  /**
   * `14.JUN 1997`.
   */
  DayMonthYear,

  /**
   * `1997.06.14`.
   */
  YearMonthDay,
}

/**
 * How an [OsdElement.Clock] shows the time of day.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class ClockStyle {
  /**
   * `PM 3:32:05`, with noon as `PM 12` and midnight as `AM 12`.
   */
  TwelveHour,

  /**
   * `15:32:05`.
   */
  TwentyFourHour,
}

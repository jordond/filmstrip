@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Duration

/**
 * Something to read media from.
 *
 * Construct one through the companion factories, which are also what a Swift caller uses.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface MediaSource {
  /**
   * Returns this member's arm of [MediaSourceArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): MediaSourceArm

  /**
   * A file on disk.
   *
   * @property path A filesystem path, readable by the calling process.
   */
  @Poko
  public class Path(
    public val path: String,
  ) : MediaSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSourceArm = MediaSourceArm.Path(this)
  }

  /**
   * A platform-native content reference.
   *
   * @property uri An `android.net.Uri` string on Android, such as `content://` or `file://`, or an
   *   `NSURL` absolute string on Apple platforms.
   */
  @Poko
  public class Uri(
    public val uri: String,
  ) : MediaSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSourceArm = MediaSourceArm.Uri(this)
  }

  /**
   * Bytes already in memory.
   *
   * On Android, Apple and ffmpeg the buffer is written to a file in a temporary directory, because that is what the
   * platform readers open. Every read of one buffer lands on the one file, so a buffer costs its size on disk as well
   * as in memory. The file stays until a later process first uses a buffer, so a process reading many distinct buffers
   * grows disk use with no bound. In a browser it stays in memory.
   *
   * Equality reads the whole of [bytes], so treat the array as owned by this source once you hand
   * it over. Writing into it afterwards is unsupported, because the hash is only computed once.
   *
   * @property bytes The encoded media, container and all.
   * @property hint What container [bytes] holds, or null to read it off the bytes themselves.
   */
  @Poko
  public class Bytes(
    @Poko.ReadArrayContent public val bytes: ByteArray,
    public val hint: FormatHint? = null,
  ) : MediaSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSourceArm = MediaSourceArm.Bytes(this)

    private var memoizedHash: Int = 0

    /**
     * The name [bytes] land on on disk, so reading one source again never hashes the whole array again.
     *
     * A race only costs a second digest of the same bytes.
     */
    internal var memoizedDigest: String? = null

    /**
     * Memoized, because a source is used as a map key on the probe path and [bytes] can be
     * hundreds of megabytes.
     */
    override fun hashCode(): Int {
      // A genuinely zero hash recomputes rather than reading the memo. Harmless, and it saves
      // carrying a second field to say whether the memo is populated.
      if (memoizedHash == 0) {
        memoizedHash = 31 * bytes.contentHashCode() + hint.hashCode()
      }
      return memoizedHash
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other == null || this::class != other::class) return false

      other as Bytes

      // hashCode() rather than the field, because the memo is empty until something asks for it
      // and two equal sources are rarely both populated.
      if (hashCode() != other.hashCode()) return false
      if (!bytes.contentEquals(other.bytes)) return false
      if (hint != other.hint) return false

      return true
    }
  }

  /**
   * A still image held on screen for a fixed length of time.
   *
   * A photo on a timeline, or a title card the host drew and handed over as bytes. Every frame it
   * contributes is the same pixels, so a trim over one keeps exactly the range it names.
   *
   * @property image Where to read the still from.
   * @property duration How long the still is held.
   */
  @Poko
  @ExperimentalFilmstripApi
  public class Image(
    public val image: ImageSource,
    public val duration: Duration,
  ) : MediaSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSourceArm = MediaSourceArm.Image(this)
  }

  /**
   * One colour held on screen for a fixed length of time, with silence under it.
   *
   * A gap of black, a slate or the ground of a title card. A solid has no size and no frame rate of its own. It is
   * stretched over the whole output frame whatever the clip's fit asks for, so a composition made only of solids needs
   * an [dev.jordond.filmstrip.edit.OutputFrame.Fixed] frame to say how big it is. A trim and a speed behave as they do
   * on an [Image].
   *
   * @property color The colour as packed ARGB, as [dev.jordond.filmstrip.geometry.Fill.Solid] takes it.
   * @property duration How long the colour is held. Longer than zero.
   * @throws IllegalArgumentException when [duration] is zero or less.
   */
  @Poko
  @ExperimentalFilmstripApi
  public class Solid(
    public val color: Int,
    public val duration: Duration,
  ) : MediaSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSourceArm = MediaSourceArm.Solid(this)

    init {
      require(duration > Duration.ZERO) { "A solid has to be held for longer than zero, got $duration." }
    }
  }

  public companion object {
    /**
     * A source reading from [path].
     */
    public fun of(path: String): MediaSource = Path(path)

    /**
     * A source reading from a platform URI or URL string.
     */
    public fun ofUri(uri: String): MediaSource = Uri(uri)

    /**
     * A source reading from [bytes], optionally with a container [hint].
     */
    public fun ofBytes(
      bytes: ByteArray,
      hint: FormatHint? = null,
    ): MediaSource = Bytes(bytes, hint)

    /**
     * A source holding [image] on screen for [duration].
     */
    @ExperimentalFilmstripApi
    public fun ofImage(
      image: ImageSource,
      duration: Duration,
    ): MediaSource = Image(image, duration)

    /**
     * A source holding the packed ARGB [color] on screen for [duration].
     */
    @ExperimentalFilmstripApi
    public fun ofSolid(
      color: Int,
      duration: Duration,
    ): MediaSource = Solid(color, duration)
  }
}

/**
 * The sealed view of [MediaSource] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [MediaSource] with the same name and is reached through [MediaSource.arm]. It shares
 * no supertype with [MediaSource], so a consumer's list of members still infers [MediaSource].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface MediaSourceArm {
  /**
   * The arm of [MediaSource.Path].
   */
  @InternalFilmstripApi
  public class Path(
    public val source: MediaSource.Path,
  ) : MediaSourceArm

  /**
   * The arm of [MediaSource.Uri].
   */
  @InternalFilmstripApi
  public class Uri(
    public val source: MediaSource.Uri,
  ) : MediaSourceArm

  /**
   * The arm of [MediaSource.Bytes].
   */
  @InternalFilmstripApi
  public class Bytes(
    public val source: MediaSource.Bytes,
  ) : MediaSourceArm

  /**
   * The arm of [MediaSource.Image].
   */
  @InternalFilmstripApi
  public class Image(
    public val source: MediaSource.Image,
  ) : MediaSourceArm

  /**
   * The arm of [MediaSource.Solid].
   */
  @InternalFilmstripApi
  public class Solid(
    public val source: MediaSource.Solid,
  ) : MediaSourceArm
}

/**
 * A hint about what a byte buffer contains, which names the file the buffer is written to.
 *
 * Covers the containers both platforms read.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface FormatHint {
  /**
   * Returns this member's arm of [FormatHintArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): FormatHintArm

  public data object Mp4 : FormatHint {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FormatHintArm = FormatHintArm.Mp4
  }

  public data object Mov : FormatHint {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FormatHintArm = FormatHintArm.Mov
  }

  public data object M4a : FormatHint {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FormatHintArm = FormatHintArm.M4a
  }

  public data object ThreeGp : FormatHint {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FormatHintArm = FormatHintArm.ThreeGp
  }

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<FormatHint> = listOf(Mp4, Mov, M4a, ThreeGp)
  }
}

/**
 * The sealed view of [FormatHint] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [FormatHint] with the same name and is reached through [FormatHint.arm]. It shares no
 * supertype with [FormatHint], so a consumer's list of members still infers [FormatHint].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface FormatHintArm {
  /**
   * The arm of [FormatHint.Mp4].
   */
  @InternalFilmstripApi
  public data object Mp4 : FormatHintArm

  /**
   * The arm of [FormatHint.Mov].
   */
  @InternalFilmstripApi
  public data object Mov : FormatHintArm

  /**
   * The arm of [FormatHint.M4a].
   */
  @InternalFilmstripApi
  public data object M4a : FormatHintArm

  /**
   * The arm of [FormatHint.ThreeGp].
   */
  @InternalFilmstripApi
  public data object ThreeGp : FormatHintArm
}

/**
 * Renders a source as a short string for an error message.
 */
@InternalFilmstripApi
public fun MediaSource.describe(): String =
  when (val arm = arm()) {
    is MediaSourceArm.Path -> arm.source.path
    is MediaSourceArm.Uri -> arm.source.uri
    is MediaSourceArm.Bytes -> "bytes[${arm.source.bytes.size}]"
    is MediaSourceArm.Image -> arm.source.image.describe()
    is MediaSourceArm.Solid -> "solid #${arm.source.color.toUInt().toString(
      HEX,
    ).padStart(ARGB_DIGITS, '0')} for ${arm.source.duration}"
  }

/**
 * How long this source holds one picture for, or null when it is media with a cadence of its own.
 *
 * An [MediaSource.Image] and a [MediaSource.Solid] contribute the same pixels for their whole span, so neither is
 * measured for a frame rate, slowed by a speed or copied.
 */
@InternalFilmstripApi
public val MediaSource.heldFor: Duration?
  get() =
    when (val arm = arm()) {
      is MediaSourceArm.Image -> arm.source.duration
      is MediaSourceArm.Solid -> arm.source.duration
      is MediaSourceArm.Path, is MediaSourceArm.Uri, is MediaSourceArm.Bytes -> null
    }

private const val HEX = 16
private const val ARGB_DIGITS = 8

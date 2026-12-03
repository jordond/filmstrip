package dev.jordond.filmstrip.media

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import kotlin.time.Duration

/**
 * Something to read media from.
 *
 * Construct one through the companion factories, which are also what a Swift caller uses.
 */
@Immutable
public sealed interface MediaSource {
  /**
   * A file on disk.
   *
   * @property path A filesystem path, readable by the calling process.
   */
  @Immutable
  @Poko
  public class Path(
    public val path: String,
  ) : MediaSource

  /**
   * A platform-native content reference.
   *
   * @property uri An `android.net.Uri` string on Android, such as `content://` or `file://`, or an
   *   `NSURL` absolute string on Apple platforms.
   */
  @Immutable
  @Poko
  public class Uri(
    public val uri: String,
  ) : MediaSource

  /**
   * Bytes already in memory.
   *
   * On Android, Apple and ffmpeg the buffer is written to a file in a temporary directory, because that is what the
   * platform readers open. Every read of one buffer lands on the one file, so a buffer costs its size on disk as well
   * as in memory. The file stays until a later process first uses a buffer, so a process reading many distinct buffers
   * grows disk use with no bound. In a browser it stays in memory.
   *
   * Built by [MediaSource.ofBytes], which copies the array in, so writing into the caller's array afterwards changes
   * nothing here. Until the caller drops theirs the buffer is held twice.
   *
   * @property hint What container the bytes hold, or null to read it off the bytes themselves.
   */
  @Immutable
  public class Bytes internal constructor(
    private val content: ByteArray,
    public val hint: FormatHint?,
  ) : MediaSource {
    private var memoizedHash: Int = 0

    internal var memoizedDigest: String? = null

    /**
     * How many bytes this source holds.
     */
    public val size: Int
      get() = content.size

    /**
     * A copy of the bytes this source holds.
     */
    public fun toByteArray(): ByteArray = content.copyOf()

    /**
     * The array this source holds, not a copy, for a backend that only reads it.
     */
    @InternalFilmstripApi
    public fun unsafeBytes(): ByteArray = content

    override fun hashCode(): Int {
      if (memoizedHash == 0) {
        memoizedHash = 31 * content.contentHashCode() + hint.hashCode()
      }
      return memoizedHash
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is Bytes) return false
      return hashCode() == other.hashCode() && hint == other.hint && content.contentEquals(other.content)
    }

    override fun toString(): String = "Bytes(size=$size, hint=$hint)"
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
  @Immutable
  @Poko
  @ExperimentalFilmstripApi
  public class Image(
    public val image: ImageSource,
    public val duration: Duration,
  ) : MediaSource

  /**
   * One colour held on screen for a fixed length of time, with silence under it.
   *
   * A gap of black, a slate or the ground of a title card. A solid has no size and no frame rate of its own. It is
   * stretched over the whole output frame whatever the clip's fit asks for, so a composition made only of solids needs
   * an [dev.jordond.filmstrip.edit.OutputFrame.Fixed] frame to say how big it is. A trim and a speed behave as they do
   * on an [Image].
   *
   * @property color The colour. Alpha is ignored, as [dev.jordond.filmstrip.geometry.Fill.Solid] ignores it.
   * @property duration How long the colour is held. Longer than zero.
   * @throws IllegalArgumentException when [duration] is zero or less.
   */
  @Immutable
  @Poko
  public class Solid(
    public val color: ArgbColor,
    public val duration: Duration,
  ) : MediaSource {
    init {
      require(duration > Duration.ZERO) { "A solid has to be held for longer than zero, got $duration." }
    }
  }

  public companion object {
    /**
     * A source reading from [path].
     */
    public fun ofPath(path: String): MediaSource = Path(path)

    /**
     * A source reading from a platform URI or URL string.
     */
    public fun ofUri(uri: String): MediaSource = Uri(uri)

    /**
     * A source reading a copy of [bytes], optionally with a container [hint].
     *
     * The array is copied, so it can be reused or written into once this returns.
     */
    public fun ofBytes(
      bytes: ByteArray,
      hint: FormatHint? = null,
    ): MediaSource = Bytes(bytes.copyOf(), hint)

    /**
     * A source holding [bytes] itself, for a caller that keeps no other reference to the array.
     */
    @InternalFilmstripApi
    public fun ofOwnedBytes(
      bytes: ByteArray,
      hint: FormatHint? = null,
    ): Bytes = Bytes(bytes, hint)

    /**
     * A source holding [image] on screen for [duration].
     */
    @ExperimentalFilmstripApi
    public fun ofImage(
      image: ImageSource,
      duration: Duration,
    ): MediaSource = Image(image, duration)

    /**
     * A source holding [color] on screen for [duration].
     */
    public fun ofSolid(
      color: ArgbColor,
      duration: Duration,
    ): MediaSource = Solid(color, duration)
  }
}

/**
 * A hint about what a byte buffer contains, which names the file the buffer is written to.
 *
 * Covers the containers both platforms read.
 */
public enum class FormatHint {
  Mp4,
  Mov,
  M4a,
  ThreeGp,
}

/**
 * Renders a source as a short string for an error message.
 */
@InternalFilmstripApi
public fun MediaSource.describe(): String =
  when (val arm = this) {
    is MediaSource.Path -> arm.path
    is MediaSource.Uri -> arm.uri
    is MediaSource.Bytes -> "bytes[${arm.size}]"
    is MediaSource.Image -> arm.image.describe()
    is MediaSource.Solid -> "solid ${arm.color} for ${arm.duration}"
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
    when (val arm = this) {
      is MediaSource.Image -> arm.duration
      is MediaSource.Solid -> arm.duration
      is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> null
    }

package dev.jordond.filmstrip

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.still.StillFormat
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContainDuplicates
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Pins the `code` of every error arm. The `when` over [FilmstripError] names every arm, so a new one does not compile
 * until its code is written here. [PlaybackError] codes are a table, and the reflection checks fail when a member is
 * left out of the lists or the table.
 */
class ErrorCodeTest {
  private val filmstripErrors: List<FilmstripError> =
    listOf(
      FilmstripError.NoEncoder(VideoCodec.H264, M),
      FilmstripError.UnsupportedResolution(Size(1, 1), Size(1, 1), M),
      FilmstripError.DecoderRejectedInput("h264", M),
      FilmstripError.SourceNotExportable(M),
      FilmstripError.InvalidComposition(CompositionProblem.NoTracks, M, null, null),
      FilmstripError.UnsupportedEffect(EffectId("a"), M),
      FilmstripError.UnpreviewableEffect(EffectId("a"), M),
      FilmstripError.PlatformEffectAsymmetry(EffectId("a"), M),
      FilmstripError.InterruptedByBackgrounding(M),
      FilmstripError.InsufficientStorage(null, M),
      FilmstripError.SourceUnreadable("a", M),
      FilmstripError.SinkUnwritable("a", M),
      FilmstripError.UnsupportedStillFormat(StillFormat.Webp, M),
      FilmstripError.UnsupportedContainer(Container.WebM, M),
      FilmstripError.BackendMissing("a", M),
      FilmstripError.VersionMismatch("a", "1", "2", M),
      FilmstripError.ToolchainMissing("ffmpeg", null, M),
      FilmstripError.TimedOut("probe", 1.seconds, M),
      FilmstripError.OverlayBakeFailed(FilmstripError.OverlayBakeFailed.Reason.NotDrawn, M),
      FilmstripError.ContextMissing(M),
      FilmstripError.Underlying(null, M),
    )

  private val playbackErrors: List<PlaybackError> =
    listOf(
      PlaybackError.SourceUnreadable(M),
      PlaybackError.UnsupportedFormat(M),
      PlaybackError.DecoderUnavailable(M),
      PlaybackError.SourceNotExportable(M),
      PlaybackError.BackendMissing("a", M),
      PlaybackError.VersionMismatch("a", "1", "2", M),
      PlaybackError.ToolchainMissing("ffmpeg", null, M),
      PlaybackError.ContextMissing(M),
      PlaybackError.Underlying(null, M),
    )

  @Test
  fun `every filmstrip error arm reports its pinned code`() {
    filmstripErrors.forEach { it.code shouldBe pinned(it) }
  }

  @Test
  fun `every playback error arm reports its pinned code`() {
    playbackErrors.forEach { it.code shouldBe pinned(it) }
  }

  @Test
  fun `the lists hold one of every arm`() {
    filmstripErrors.map { it::class.java } shouldContainExactlyInAnyOrder arms<FilmstripError>()
    playbackErrors.map { it::class.java } shouldContainExactlyInAnyOrder arms<PlaybackError>()
    playbackCodes.keys shouldContainExactlyInAnyOrder arms<PlaybackError>()
  }

  @Test
  fun `codes are unique within a hierarchy`() {
    filmstripErrors.map { it.code }.shouldNotContainDuplicates()
    playbackErrors.map { it.code }.shouldNotContainDuplicates()
  }

  @Test
  fun `an arm on both hierarchies has the same code on each`() {
    val shared = filmstripErrors.map { it.code }.toSet() intersect playbackErrors.map { it.code }.toSet()

    shared shouldBe
      setOf(
        "source_unreadable",
        "source_not_exportable",
        "backend_missing",
        "version_mismatch",
        "toolchain_missing",
        "context_missing",
        "underlying",
      )
  }

  private fun pinned(error: FilmstripError): String =
    when (error) {
      is FilmstripError.NoEncoder -> "no_encoder"
      is FilmstripError.UnsupportedResolution -> "unsupported_resolution"
      is FilmstripError.DecoderRejectedInput -> "decoder_rejected_input"
      is FilmstripError.SourceNotExportable -> "source_not_exportable"
      is FilmstripError.InvalidComposition -> "invalid_composition"
      is FilmstripError.UnsupportedEffect -> "unsupported_effect"
      is FilmstripError.UnpreviewableEffect -> "unpreviewable_effect"
      is FilmstripError.PlatformEffectAsymmetry -> "platform_effect_asymmetry"
      is FilmstripError.InterruptedByBackgrounding -> "interrupted_by_backgrounding"
      is FilmstripError.InsufficientStorage -> "insufficient_storage"
      is FilmstripError.SourceUnreadable -> "source_unreadable"
      is FilmstripError.SinkUnwritable -> "sink_unwritable"
      is FilmstripError.UnsupportedStillFormat -> "unsupported_still_format"
      is FilmstripError.UnsupportedContainer -> "unsupported_container"
      is FilmstripError.BackendMissing -> "backend_missing"
      is FilmstripError.VersionMismatch -> "version_mismatch"
      is FilmstripError.ToolchainMissing -> "toolchain_missing"
      is FilmstripError.TimedOut -> "timed_out"
      is FilmstripError.OverlayBakeFailed -> "overlay_bake_failed"
      is FilmstripError.ContextMissing -> "context_missing"
      is FilmstripError.Underlying -> "underlying"
    }

  private val playbackCodes: Map<Class<out PlaybackError>, String> =
    mapOf(
      PlaybackError.SourceUnreadable::class.java to "source_unreadable",
      PlaybackError.UnsupportedFormat::class.java to "unsupported_format",
      PlaybackError.DecoderUnavailable::class.java to "decoder_unavailable",
      PlaybackError.SourceNotExportable::class.java to "source_not_exportable",
      PlaybackError.BackendMissing::class.java to "backend_missing",
      PlaybackError.VersionMismatch::class.java to "version_mismatch",
      PlaybackError.ToolchainMissing::class.java to "toolchain_missing",
      PlaybackError.ContextMissing::class.java to "context_missing",
      PlaybackError.Underlying::class.java to "underlying",
    )

  private fun pinned(error: PlaybackError): String? = playbackCodes[error::class.java]

  private inline fun <reified T : Any> arms(): List<Class<*>> =
    T::class.java.declaredClasses.filter { T::class.java.isAssignableFrom(it) }

  private companion object {
    const val M = "m"
  }
}

package dev.jordond.filmstrip.export

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.time.Duration

/**
 * What an export is expected to cost.
 *
 * Only filmstrip builds one. A test makes its own with `testExportEstimate` from `filmstrip-testing`.
 *
 * @property outputSizeBytesMin The smallest the output is expected to be, or null when it cannot
 *   be estimated, as with a variable bitrate or an unmeasured source.
 * @property outputSizeBytesMax The largest the output is expected to be, or null when it cannot be
 *   estimated.
 * @property approximateDuration Roughly how long the export will take in wall-clock time, or null
 *   when it cannot be estimated.
 * @property isCopy True when nothing is re-encoded.
 */
@Immutable
@Poko
public class ExportEstimate
  @InternalFilmstripApi
  constructor(
    public val outputSizeBytesMin: Long?,
    public val outputSizeBytesMax: Long?,
    public val approximateDuration: Duration?,
    public val isCopy: Boolean,
  )

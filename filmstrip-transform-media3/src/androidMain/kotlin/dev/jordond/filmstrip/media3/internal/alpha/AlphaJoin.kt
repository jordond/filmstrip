package dev.jordond.filmstrip.media3.internal.alpha

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media3.internal.CompositionClock
import dev.jordond.filmstrip.media3.internal.toAndroidUri
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import kotlin.time.Duration

internal val ResolvedClip.joinsAlphaPlane: Boolean
  get() {
    val video = info.video ?: return false
    return video.hasAlpha && video.codec.kind in ALPHA_PLANE_CODECS
  }

@UnstableApi
internal fun ResolvedClip.alphaJoinHead(
  clock: CompositionClock,
  opens: Duration,
): AlphaJoinHead? {
  if (!joinsAlphaPlane) return null
  val uri = source.toAndroidUri()
  val codec = checkNotNull(info.video).codec.kind
  val description = source.describe()

  return AlphaJoinHead({ alphaSourceTimeUs(it, clock, opens) }) { context ->
    AlphaPlanes(DefaultDataSource.Factory(context), uri, alphaSamplesOf(codec), description)
  }
}

private val ALPHA_PLANE_CODECS = setOf(CodecKind.Vp8, CodecKind.Vp9, CodecKind.Hevc)

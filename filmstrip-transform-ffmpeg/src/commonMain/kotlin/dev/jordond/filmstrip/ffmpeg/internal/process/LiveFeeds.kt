package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.startTick
import kotlin.time.Duration

internal interface LiveFeeds {
  fun urlOf(input: InputSource.Live): String

  fun start()

  fun failure(): String?

  fun close()
}

internal class LiveFeedRequest(
  val source: InputSource.Live,
  val startTick: Int,
)

internal sealed interface LiveBinding {
  class Bound(
    val feeds: LiveFeeds,
  ) : LiveBinding

  class Refused(
    val reason: String,
  ) : LiveBinding
}

internal expect fun bindLiveFeeds(requests: List<LiveFeedRequest>): LiveBinding

internal class ChosenForm(
  val invocation: Invocation,
  val feeds: LiveFeeds?,
  val fallback: String?,
)

internal fun chooseForm(
  planned: Invocation,
  windowOpensAt: Duration,
  bind: (List<LiveFeedRequest>) -> LiveBinding,
): ChosenForm {
  val live = planned.liveForm ?: return ChosenForm(planned, null, planned.liveFallback)
  val requests =
    live.inputs
      .mapNotNull { it.source as? InputSource.Live }
      .map { LiveFeedRequest(it, it.startTick(windowOpensAt)) }
  return when (val binding = bind(requests)) {
    is LiveBinding.Bound -> ChosenForm(live, binding.feeds, null)
    is LiveBinding.Refused -> ChosenForm(planned, null, privateSocketRefused(binding.reason))
  }
}

private fun privateSocketRefused(reason: String): String =
  "A private socket was refused ($reason), so a look draws its map with its own graph."

internal const val LIVE_FEED_FAILED: Int = -2

internal fun liveFeedFailure(reason: String): String = "A live input failed while the graph was reading it: $reason"

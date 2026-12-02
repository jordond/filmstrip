package dev.jordond.filmstrip.sample.stories

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import dev.jordond.filmstrip.player.VideoPlayer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Stable
internal class StoryClock(
  playhead: State<Duration>,
  duration: State<Duration>,
  playing: State<Boolean>,
) {
  val playhead: Duration by playhead

  val duration: Duration by duration

  val playing: Boolean by playing

  companion object {
    val Stopped: StoryClock = still()

    fun still(duration: Duration = Duration.ZERO): StoryClock =
      StoryClock(mutableStateOf(Duration.ZERO), mutableStateOf(duration), mutableStateOf(false))
  }
}

@Composable
internal fun rememberStoryClock(player: VideoPlayer): StoryClock {
  val playhead = remember(player) { player.positionFlow(PLAYHEAD_TICK) }.collectAsState(Duration.ZERO)
  val state = player.state.collectAsState()
  return remember(player) {
    StoryClock(
      playhead = playhead,
      duration = derivedStateOf { state.value.duration ?: Duration.ZERO },
      playing = derivedStateOf { state.value.isPlaying },
    )
  }
}

private val PLAYHEAD_TICK = 33.milliseconds

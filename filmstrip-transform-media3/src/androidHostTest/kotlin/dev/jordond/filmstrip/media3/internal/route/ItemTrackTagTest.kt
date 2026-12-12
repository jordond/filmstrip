package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.chosenTracks
import dev.jordond.filmstrip.media3.internal.route.LanePlans.FIRST
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clip
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clips
import dev.jordond.filmstrip.media3.internal.route.LanePlans.layerTrack
import dev.jordond.filmstrip.media3.internal.route.LanePlans.planOf
import dev.jordond.filmstrip.media3.internal.toMedia3
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class ItemTrackTagTest {
  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @Test
  fun `the single input route tags every clip item with the track it was laid from`() {
    val composition =
      planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(1f))).toMedia3(
        UnwrappedEffects,
        Media3ClipReads.None,
        ownsAudioSpeed = true,
        exactLengths = true,
        route = Media3Route.Single,
      )

    composition.videoTracks() shouldBe listOf(setOf(0), setOf(1))
  }

  @Test
  fun `the frame processor route tags both lanes of the primary and a layer with their own tracks`() {
    val composition =
      planOf(clips(TransitionKind.Dissolve), layers = listOf(layerTrack(0.5f))).toMedia3(
        UnwrappedEffects,
        Media3ClipReads.None,
        ownsAudioSpeed = true,
        exactLengths = true,
        writesEverySlot = true,
        route = Media3Route.TwoInput,
        sdkInt = MEDIA3_TWO_LANE_MIN_SDK,
      )

    composition.videoTracks().flatten().toSet() shouldBe setOf(0, 1)
    composition.videoTracks().count { it == setOf(0) } shouldBe 2
  }

  private fun Composition.videoTracks(): List<Set<Int>> =
    sequences
      .filter { C.TRACK_TYPE_VIDEO in it.trackTypes }
      .map { sequence ->
        sequence.editedMediaItems.mapNotNull { it.mediaItem.chosenTracks?.track }.toSet()
      }
}

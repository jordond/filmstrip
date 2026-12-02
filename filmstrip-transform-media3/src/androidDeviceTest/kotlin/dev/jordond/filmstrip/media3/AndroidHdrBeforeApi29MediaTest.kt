package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.hdrDrawLimit
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import kotlin.test.Test

class AndroidHdrBeforeApi29MediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun anHdrClipThatMustBeDecodedIsRefusedAtThePlan() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("This test pins media3 below API 29", Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
      val composition = Composition(listOf(Track(listOf(Clip(probe.fixture(HDR_CLIP))))))

      listOf(HdrMode.ToneMapToSdr, HdrMode.Auto).forEach { mode ->
        val verdict = probe.filmstrip.plan(composition, ExportSpec(heightPx = HEIGHT, hdr = mode))

        verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.map { it.message } shouldContain
          hdrDrawLimit(Build.VERSION.SDK_INT)
      }
    }

  private companion object {
    const val HEIGHT = 360
  }
}

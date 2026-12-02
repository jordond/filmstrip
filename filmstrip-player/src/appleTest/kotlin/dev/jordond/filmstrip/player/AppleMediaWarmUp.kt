package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import kotlin.test.fail
import kotlin.time.Duration

internal suspend fun warmUpAppleMediaStack() {
  val resolved = appleExportLowering(appleFixtureComposition())
  val av = resolved.toAvComposition()
  val filter = av.videoComposition ?: fail("the export lowered the fixture without a video composition")
  val position = PROBE_POSITIONS.first()
  av.composition.readFrame(filter, resolved.duration, position)
  av.composition.generateFrame(filter, position, timeout = Duration.INFINITE)
}

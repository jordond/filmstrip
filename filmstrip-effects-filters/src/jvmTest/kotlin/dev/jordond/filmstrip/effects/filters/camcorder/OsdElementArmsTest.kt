package dev.jordond.filmstrip.effects.filters.camcorder

import dev.jordond.filmstrip.effects.filters.vhs.TapeSpeed
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Holds a builder for every camcorder display element. A new arm fails here until its element is built in the table,
 * and every builder must land on its own arm.
 */
class OsdElementArmsTest {
  private val builders: List<Pair<Class<out OsdElementArm>, () -> OsdElementArm>> =
    listOf(
      OsdElementArm.Rec::class.java to { OsdElement.Rec().arm() },
      OsdElementArm.Transport::class.java to { OsdElement.Transport(TransportMode.Play).arm() },
      OsdElementArm.Date::class.java to { OsdElement.Date().arm() },
      OsdElementArm.Clock::class.java to { OsdElement.Clock().arm() },
      OsdElementArm.Counter::class.java to { OsdElement.Counter().arm() },
      OsdElementArm.Battery::class.java to { OsdElement.Battery(1f).arm() },
      OsdElementArm.Tape::class.java to { OsdElement.Tape(TapeSpeed.SP).arm() },
      OsdElementArm.Label::class.java to { OsdElement.Label("A").arm() },
      OsdElementArm.Stamp::class.java to { OsdElement.Stamp().arm() },
    )

  @Test
  fun `every element arm has a builder`() {
    builders.map { it.first } shouldContainExactlyInAnyOrder
      OsdElementArm::class.java.declaredClasses.filter { OsdElementArm::class.java.isAssignableFrom(it) }
  }

  @Test
  fun `every builder lands on its own arm`() {
    builders.forEach { (arm, build) -> build()::class.java shouldBe arm }
  }
}

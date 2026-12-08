package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.media.DerivedLease
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class SourceLeasesAppleTest {
  private var closed = 0

  private fun lease(path: String) = DerivedLease(path) { closed++ }

  @Test
  fun `closing gives back every claim once`() {
    val leases = SourceLeases()
    leases.hold(lease("a"))
    leases.hold(lease("b"))

    closed shouldBe 0

    leases.close()
    leases.close()

    closed shouldBe 2
  }

  @Test
  fun `a claim added after closing is given back at once`() {
    val leases = SourceLeases()
    leases.close()

    leases.hold(lease("a"))

    closed shouldBe 1
  }

  @Test
  fun `a second claim on a file already held is given back at once`() {
    val leases = SourceLeases()
    leases.hold(lease("a"))
    leases.hold(lease("a"))

    closed shouldBe 1

    leases.close()

    closed shouldBe 2
  }

  @Test
  fun `a claim that fails to give itself back does not keep the others`() {
    val leases = SourceLeases()
    leases.hold(lease("a"))
    leases.hold(DerivedLease("b") { error("first") })
    leases.hold(lease("c"))
    leases.hold(DerivedLease("d") { error("second") })
    leases.hold(lease("e"))

    val failure = shouldThrow<IllegalStateException> { leases.close() }

    closed shouldBe 3
    failure.message shouldBe "first"
    failure.suppressedExceptions.map { it.message } shouldBe listOf("second")
  }
}

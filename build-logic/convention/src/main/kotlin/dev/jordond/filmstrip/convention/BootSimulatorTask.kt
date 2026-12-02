package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest
import java.io.ByteArrayOutputStream
import javax.inject.Inject

abstract class BootSimulatorTask : DefaultTask() {
  @get:Input
  abstract val device: Property<String>

  @get:Inject
  abstract val execOperations: ExecOperations

  @TaskAction
  fun boot() {
    var output = ""
    repeat(BOOT_ATTEMPTS) { attempt ->
      if (attempt > 0) Thread.sleep(RETRY_DELAY_MS)

      val buffer = ByteArrayOutputStream()
      val result =
        execOperations.exec {
          commandLine("xcrun", "simctl", "bootstatus", device.get(), "-b")
          standardOutput = buffer
          errorOutput = buffer
          isIgnoreExitValue = true
        }
      output = buffer.toString()
      logger.info(output)
      if (result.exitValue == 0) return
    }

    throw GradleException("could not boot ${device.get()} after $BOOT_ATTEMPTS attempts:\n$output")
  }

  private companion object {
    const val BOOT_ATTEMPTS = 3
    const val RETRY_DELAY_MS = 2_000L
  }
}

internal abstract class SimulatorLock : BuildService<BuildServiceParameters.None>

fun Project.bootIosSimulatorForTests() {
  val simulator =
    gradle.sharedServices.registerIfAbsent(
      "simulatorLock",
      SimulatorLock::class.java,
    ) { maxParallelUsages.set(1) }

  val bootIosSimulator =
    tasks.register<BootSimulatorTask>("bootIosSimulator") {
      description = "Boots the simulator the iOS test task spawns into."
      device.set(project.tasks.named<KotlinNativeSimulatorTest>(IOS_SIMULATOR_TEST).flatMap { it.device })
    }

  tasks.withType<KotlinNativeSimulatorTest>().configureEach {
    if (name != IOS_SIMULATOR_TEST) return@configureEach

    standalone.set(false)
    dependsOn(bootIosSimulator)
    usesService(simulator)
  }
}

private const val IOS_SIMULATOR_TEST = "iosSimulatorArm64Test"

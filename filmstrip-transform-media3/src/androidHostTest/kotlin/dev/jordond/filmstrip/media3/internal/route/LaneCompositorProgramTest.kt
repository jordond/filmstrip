package dev.jordond.filmstrip.media3.internal.route

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.test.Test

class LaneCompositorProgramTest {
  private val builder = media3Class("androidx.media3.effect.DefaultGlFrameProcessor\$Factory\$Builder")

  private val compositorFactory = media3Class("androidx.media3.effect.GlTextureFrameCompositor\$Factory")

  private val program = media3Class("androidx.media3.effect.GlTextureFrameCompositor\$CompositorGlProgram")

  private val programFactory =
    media3Class("androidx.media3.effect.GlTextureFrameCompositor\$CompositorGlProgram\$Factory")

  private val defaultFactory = media3Class("androidx.media3.effect.DefaultGlTextureFrameCompositor\$Factory")

  private fun setter(): Method = builder.getDeclaredMethod(SETTER, compositorFactory)

  @Test
  fun `media3 still declares the compositor setter on the frame processor builder`() {
    setter().returnType shouldBe builder
  }

  @Test
  fun `the compositor setter is still package private`() {
    setter().isPackagePrivate() shouldBe true
  }

  @Test
  fun `the stock compositor still takes a program factory`() {
    Modifier.isPublic(defaultFactory.getDeclaredConstructor(programFactory).modifiers) shouldBe true
  }

  @Test
  fun `a compositor program still draws a list of frames into a texture and releases`() {
    val draw = program.getDeclaredMethod(DRAW, List::class.java, media3Class("androidx.media3.common.GlTextureInfo"))

    draw.returnType shouldBe Void.TYPE
    program.getDeclaredMethod(RELEASE).returnType shouldBe Void.TYPE
    programFactory.getDeclaredMethod(CREATE).returnType shouldBe program
  }

  @Test
  fun `a gl program can still sample its lanes at nearest`() {
    val nearest = media3Class("androidx.media3.common.util.GlProgram").getDeclaredMethod(NEAREST, Boolean::class.java)

    Modifier.isPublic(nearest.modifiers) shouldBe true
  }

  @Test
  fun `the consumer keep rules name the setter and the constructor media3 declares`() {
    val rules = File(KEEP_RULES).readText()

    rules shouldContain "${builder.name} $SETTER(${compositorFactory.name});"
    rules shouldContain "public <init>(${programFactory.name});"
  }

  private fun Method.isPackagePrivate(): Boolean =
    !Modifier.isPublic(modifiers) && !Modifier.isProtected(modifiers) && !Modifier.isPrivate(modifiers)

  private fun media3Class(name: String): Class<*> = Class.forName(name, false, javaClass.classLoader)

  private companion object {
    const val SETTER = "setGlTextureFrameCompositorFactory"
    const val DRAW = "drawFrame"
    const val RELEASE = "release"
    const val CREATE = "create"
    const val NEAREST = "setInternalTexturesRequireNearestSampling"
    const val KEEP_RULES = "consumer-rules.pro"
  }
}

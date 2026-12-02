package dev.jordond.filmstrip

import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.OutputFrameArm
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.FillArm
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.ImageSourceArm
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSinkArm
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.MediaSourceArm
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Holds a builder for every member of each input set the backends lower. A new arm fails here until its member is
 * built in the table, and every builder must land on its own arm.
 */
class InputArmsTest {
  @Test
  fun `every media source arm has a builder`() {
    check<MediaSourceArm>(
      MediaSourceArm.Path::class.java to { MediaSource.of("a.mp4").arm() },
      MediaSourceArm.Uri::class.java to { MediaSource.ofUri("file:///a.mp4").arm() },
      MediaSourceArm.Bytes::class.java to { MediaSource.ofBytes(byteArrayOf(1)).arm() },
      MediaSourceArm.Image::class.java to { MediaSource.ofImage(ImageSource.of("a.png"), 1.seconds).arm() },
      MediaSourceArm.Solid::class.java to { MediaSource.ofSolid(0, 1.seconds).arm() },
    )
  }

  @Test
  fun `every image source arm has a builder`() {
    check<ImageSourceArm>(
      ImageSourceArm.Path::class.java to { ImageSource.of("a.png").arm() },
      ImageSourceArm.Uri::class.java to { ImageSource.ofUri("file:///a.png").arm() },
      ImageSourceArm.Bytes::class.java to { ImageSource.ofBytes(byteArrayOf(1)).arm() },
    )
  }

  @Test
  fun `every media sink arm has a builder`() {
    check<MediaSinkArm>(
      MediaSinkArm.Path::class.java to { MediaSink.of("a.mp4").arm() },
      MediaSinkArm.Uri::class.java to { MediaSink.ofUri("file:///a.mp4").arm() },
      MediaSinkArm.Temporary::class.java to { MediaSink.temporary().arm() },
    )
  }

  @Test
  fun `every fill arm has a builder`() {
    check<FillArm>(
      FillArm.Solid::class.java to { Fill.Black.arm() },
      FillArm.Blurred::class.java to { Fill.Blur.arm() },
    )
  }

  @Test
  fun `every output frame arm has a builder`() {
    check<OutputFrameArm>(
      OutputFrameArm.Auto::class.java to { OutputFrame.Auto.arm() },
      OutputFrameArm.Aspect::class.java to { OutputFrame.Aspect(AspectRatio(16, 9)).arm() },
      OutputFrameArm.Fixed::class.java to { OutputFrame.Fixed(Size(2, 2)).arm() },
    )
  }

  @Test
  fun `a class arm carries the member it came from`() {
    val source = MediaSource.of("a.mp4")

    (source.arm() as MediaSourceArm.Path).source shouldBe source
  }

  private inline fun <reified T : Any> check(vararg builders: Pair<Class<out T>, () -> T>) {
    builders.map { it.first } shouldContainExactlyInAnyOrder arms<T>()
    builders.forEach { (arm, build) -> build()::class.java shouldBe arm }
  }

  private inline fun <reified T : Any> arms(): List<Class<*>> =
    T::class.java.declaredClasses.filter { T::class.java.isAssignableFrom(it) }
}

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import kotlin.math.abs
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun applePhotoComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(MediaSource.ofPath(appleFixtureClip()), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(MediaSource.Image(ImageSource.ofPath(applePhotoFile()), PHOTO_LENGTH)),
          ),
        ),
      ),
  )

internal fun applePannedPhotoComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(MediaSource.ofPath(appleFixtureClip()), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            Clip(
              MediaSource.Image(ImageSource.ofPath(appleSplitPhotoFile()), PHOTO_LENGTH),
              effects = listOf(PHOTO_PAN),
            ),
          ),
        ),
      ),
  )

internal const val PHOTO_BOUNDARY: Float = 0.5f

internal val PHOTO_PAN: KenBurns =
  KenBurns(
    from = NormalizedRect(0f, 0f, 0.4f, 1f),
    to = NormalizedRect(0.6f, 0f, 1f, 1f),
    easing = Easing.Linear,
  )

internal val PAN_FRACTIONS: List<Double> = listOf(0.4, 0.6)

@OptIn(ExperimentalForeignApi::class)
internal fun appleSplitPhotoFile(): String =
  photoWritten("filmstrip-player-split-photo.png") { context ->
    CGContextSetRGBFillColor(c = context, red = 1.0, green = 0.0, blue = 0.0, alpha = 1.0)
    CGContextFillRect(
      context,
      CGRectMake(0.0, 0.0, FIXTURE_FRAME.width * PHOTO_BOUNDARY.toDouble(), FIXTURE_FRAME.height.toDouble()),
    )
    CGContextSetRGBFillColor(c = context, red = 0.0, green = 0.0, blue = 1.0, alpha = 1.0)
    CGContextFillRect(
      context,
      CGRectMake(
        FIXTURE_FRAME.width * PHOTO_BOUNDARY.toDouble(),
        0.0,
        FIXTURE_FRAME.width * (1.0 - PHOTO_BOUNDARY),
        FIXTURE_FRAME.height.toDouble(),
      ),
    )
  }

@OptIn(ExperimentalForeignApi::class)
internal fun applePhotoFile(): String =
  photoWritten("filmstrip-player-photo.png") { context ->
    CGContextSetRGBFillColor(
      c = context,
      red = PHOTO_COLOR.first / FULL,
      green = PHOTO_COLOR.second / FULL,
      blue = PHOTO_COLOR.third / FULL,
      alpha = 1.0,
    )
    CGContextFillRect(
      context,
      CGRectMake(0.0, 0.0, FIXTURE_FRAME.width.toDouble(), FIXTURE_FRAME.height.toDouble()),
    )
  }

@OptIn(ExperimentalForeignApi::class)
internal fun photoWritten(
  name: String,
  size: Size = FIXTURE_FRAME,
  paint: (CGContextRef) -> Unit,
): String {
  val path = TestScratch.directory + name
  if (NSFileManager.defaultManager.fileExistsAtPath(path)) return path

  val space = CGColorSpaceCreateDeviceRGB() ?: fail("Core Graphics refused a device RGB color space")
  val context =
    CGBitmapContextCreate(
      data = null,
      width = size.width.toULong(),
      height = size.height.toULong(),
      bitsPerComponent = BITS_PER_COMPONENT,
      bytesPerRow = 0uL,
      space = space,
      bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
    ) ?: fail("Core Graphics refused a bitmap context for the photo fixture")

  paint(context)

  val image = CGBitmapContextCreateImage(context)
  CGContextRelease(context)
  CGColorSpaceRelease(space)
  if (image == null) fail("Core Graphics drew no image for the photo fixture")

  val url: CFURLRef = CFBridgingRetain(NSURL.fileURLWithPath(path))?.reinterpret() ?: fail("no URL for $path")
  val uti: CFStringRef = CFBridgingRetain(PNG_UTI)?.reinterpret() ?: fail("no type identifier for $PNG_UTI")

  try {
    val destination =
      CGImageDestinationCreateWithURL(url, uti, 1u, null) ?: fail("ImageIO would not write a PNG to $path")
    try {
      CGImageDestinationAddImage(destination, image, null)
      if (!CGImageDestinationFinalize(destination)) fail("ImageIO would not finalize $path")
    } finally {
      CFRelease(destination)
    }
  } finally {
    CGImageRelease(image)
    CFRelease(uti)
    CFRelease(url)
  }

  return path
}

internal val PHOTO_LENGTH: Duration = 1000.milliseconds

internal const val PHOTO_FRACTION: Double = 0.4

internal val PHOTO_COLOR: Triple<Int, Int, Int> = Triple(0x11, 0xC2, 0xAA)

internal fun TestFrame.centre(): Triple<Int, Int, Int> {
  val offset = ((size.height / 2) * size.width + size.width / 2) * CHANNELS
  return Triple(
    pixels[offset].toInt() and BYTE_MASK,
    pixels[offset + 1].toInt() and BYTE_MASK,
    pixels[offset + 2].toInt() and BYTE_MASK,
  )
}

internal infix fun Triple<Int, Int, Int>.shouldBeCloseTo(expected: Triple<Int, Int, Int>) {
  val distance = abs(first - expected.first) + abs(second - expected.second) + abs(third - expected.third)
  withClue("expected a color near $expected, got $this") { (distance <= COLOR_TOLERANCE).shouldBeTrue() }
}

private const val CHANNELS = 4
private const val BYTE_MASK = 0xFF
private const val COLOR_TOLERANCE = 24

private const val PNG_UTI = "public.png"
private const val BITS_PER_COMPONENT = 8uL
private const val FULL = 255.0

package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectInset
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIImage
import platform.CoreImage.CIKernel
import platform.CoreImage.CIVector
import kotlin.math.roundToInt

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.motionSince(reference: CIImage): CIImage {
  val size = motionSizeOf(frameSize())
  val lumas =
    (1..MotionFigures.SEARCHES.maxOf { it.level }).runningFold(motionLumas(reference, size)) { luma, level ->
      shutterKernel(SHUTTER_HALVE).drawn(size.halved(level), listOf(luma))
    }
  val field =
    MotionFigures.SEARCHES.foldIndexed(null as CIImage?) { pass, field, search ->
      val grid = size.halved(search.level)
      shutterKernel(shutterSearch(pass)).drawn(grid, listOfNotNull(lumas[search.level], field, grid.vector()))
    } ?: error(NO_SEARCH)
  val errors = shutterKernel(SHUTTER_ERRORS).drawn(size, listOf(lumas[0], field, size.vector()))
  val kept = shutterKernel(SHUTTER_CUT).drawn(Size(1, 1), listOf(errors, size.vector()))
  return shutterKernel(SHUTTER_MOTION).drawn(size, listOf(field, errors, kept, size.vector()))
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.blurredAlong(
  motion: CIImage,
  scale: Double,
): CIImage {
  val frame = frameSize()
  val size = motionSizeOf(frame)
  val reach = MotionFigures.SEARCHES.sumOf { it.radius * it.step.toDouble() * (1 shl it.level) } * scale / 2
  val across = reach * frame.width / size.width + SAMPLE_MARGIN
  val down = reach * frame.height / size.height + SAMPLE_MARGIN
  val grid = size.rect()
  return shutterKernel(SHUTTER_BLUR).applyWithExtent(
    extent,
    roiCallback = { index, rect -> if (index == 0) CGRectInset(rect, -across, -down) else grid },
    arguments = listOf(this, motion, box(), size.vector(), scale),
  ) ?: error(SHUTTER_KERNEL_LIMIT)
}

internal fun shutterKernelLimit(
  kernelsExist: Boolean = metalKernelsExist(),
  compiles: () -> Boolean = { shutterMetal().keys == KERNELS.keys },
): String? = SHUTTER_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

internal const val SHUTTER_KERNEL_LIMIT: String = "Blurring a clip along its motion on Apple runs $METAL_KERNEL_NEED"

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.motionLumas(
  reference: CIImage,
  size: Size,
): CIImage {
  val frame = frameSize()
  val box = box()
  val (x, y, width, height) = extent.useContents { listOf(origin.x, origin.y, this.size.width, this.size.height) }
  val whole = CGRectMake(x, y, width, height)
  val across =
    shutterKernel(SHUTTER_LUMA_ACROSS).applyWithExtent(
      CGRectMake(0.0, 0.0, size.width.toDouble(), frame.height.toDouble()),
      roiCallback = { _, _ -> whole },
      arguments = listOf(this, reference, box, size.width.toDouble()),
    ) ?: error(SHUTTER_KERNEL_LIMIT)
  return shutterKernel(SHUTTER_LUMA_DOWN).drawn(size, listOf(across, frame.height.toDouble(), size.height.toDouble()))
}

@OptIn(ExperimentalForeignApi::class)
private fun CIKernel.drawn(
  size: Size,
  arguments: List<Any>,
): CIImage {
  val images = arguments.filterIsInstance<CIImage>().map { it.extent }
  return applyWithExtent(size.rect(), roiCallback = { index, _ -> images[index] }, arguments = arguments)
    ?.imageByInsertingIntermediate()
    ?: error(SHUTTER_KERNEL_LIMIT)
}

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.frameSize(): Size = extent.useContents { Size(size.width.roundToInt(), size.height.roundToInt()) }

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.box(): CIVector {
  val frame = frameSize()
  val (x, y) = extent.useContents { origin.x to origin.y }
  return CIVector.vectorWithX(x, Y = y, Z = frame.width.toDouble(), W = frame.height.toDouble())
}

private fun Size.halved(times: Int): Size = Size(width shr times, height shr times)

@OptIn(ExperimentalForeignApi::class)
private fun Size.rect(): CValue<CGRect> = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble())

private fun Size.vector(): CIVector = CIVector.vectorWithX(width.toDouble(), Y = height.toDouble())

@OptIn(ExperimentalForeignApi::class)
private val KERNELS: Map<String, CIKernel> by lazy {
  shutterMetal()
    .mapNotNull { (name, source) ->
      CIKernel
        .kernelsWithMetalString(source, error = null)
        ?.filterIsInstance<CIKernel>()
        ?.firstOrNull { it.name == name }
    }.associateBy { it.name }
}

private fun shutterKernel(name: String): CIKernel = KERNELS[name] ?: error(SHUTTER_KERNEL_LIMIT)

private const val NO_SEARCH = "The motion of a frame is found in no search at all."

private const val SAMPLE_MARGIN = 2.0

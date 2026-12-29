package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.avfoundation.internal.FrameCollector
import dev.jordond.filmstrip.avfoundation.internal.byteCount
import dev.jordond.filmstrip.avfoundation.internal.chain.BT709_CODE_SPACE
import dev.jordond.filmstrip.avfoundation.internal.chain.ChainSnapshot
import dev.jordond.filmstrip.avfoundation.internal.chain.ClipSpan
import dev.jordond.filmstrip.avfoundation.internal.chain.colorSpaceName
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFoundation.AVAsynchronousVideoCompositionRequest
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectContainsRect
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.CIRenderDestination
import platform.CoreImage.CIRenderTask
import platform.CoreImage.startTaskToRender
import platform.CoreVideo.CVBufferSetAttachment
import platform.CoreVideo.CVPixelBufferGetIOSurface
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.kCVAttachmentMode_ShouldPropagate
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_2020
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_2100_HLG
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_2020
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_709_2
import platform.Foundation.NSDictionary
import platform.Foundation.NSError
import platform.Foundation.NSLocalizedDescriptionKey
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.dictionaryWithObject
import platform.IOSurface.IOSurface
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import kotlin.time.Duration

internal class FramesInFlight {
  private val finishing = dispatch_queue_create(FINISHING_QUEUE, null)
  private val room = dispatch_semaphore_create(MOST_FRAMES_IN_FLIGHT)

  fun enter() {
    dispatch_semaphore_wait(room, DISPATCH_TIME_FOREVER)
  }

  fun leave() {
    dispatch_semaphore_signal(room)
  }

  @OptIn(BetaInteropApi::class)
  fun finish(step: () -> Unit) =
    dispatch_async(finishing) {
      autoreleasepool { step() }
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun AVAsynchronousVideoCompositionRequest.composed(
  picture: AVAsynchronousVideoCompositionRequest.(AvCompositorInstruction, ClipSpan, Duration) -> CIImage,
  start: CIContext.(CIImage, CVPixelBufferRef, ChainSnapshot) -> CIRenderTask,
  frames: FramesInFlight,
) {
  autoreleasepool {
    failingByName { render(picture, start, frames) }
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.failingByName(step: () -> Unit) {
  try {
    step()
  } catch (broken: Exception) {
    finishWithError(
      NSError.errorWithDomain(
        ERROR_DOMAIN,
        code = 0,
        userInfo = errorDetail(broken.failureDetail()),
      ),
    )
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.render(
  picture: AVAsynchronousVideoCompositionRequest.(AvCompositorInstruction, ClipSpan, Duration) -> CIImage,
  start: CIContext.(CIImage, CVPixelBufferRef, ChainSnapshot) -> CIRenderTask,
  frames: FramesInFlight,
) {
  val instruction = videoCompositionInstruction() as AvCompositorInstruction
  val chain = instruction.chain
  val state = chain.current
  val time = time()
  val pictures =
    (state.spansAt(time) + state.layersAt(time)).associateWith { span ->
      lazy {
        if (span.still != null) {
          state.blackFrame()
        } else {
          picture(instruction, span, time)
        }
      }
    }
  val image = chain.drawn(state, time) { span -> span?.let { pictures.getValue(it).value } ?: state.blackFrame() }

  frames.enter()
  var output: CVPixelBufferRef? = null
  try {
    val buffer = renderContext.newPixelBuffer() ?: error(NO_OUTPUT_BUFFER)
    output = buffer
    val context = chain.renderer ?: error(NO_RENDERER)
    val bytes = buffer.byteCount() + sourceByteCount()
    val task = context.start(image, buffer, state)
    frames.finish {
      try {
        failingByName {
          task.awaited()
          finishWithComposedVideoFrame(buffer)
        }
      } finally {
        CVPixelBufferRelease(buffer)
        frames.leave()
        FrameCollector.Shared.drew(bytes)
      }
    }
  } catch (broken: Exception) {
    output?.let { CVPixelBufferRelease(it) }
    frames.leave()
    throw broken
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.sourceByteCount(): Long =
  sourceTrackIDs.sumOf { id -> sourceFrameByTrackID((id as NSNumber).intValue)?.byteCount() ?: 0L }

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun CIRenderTask.awaited() =
  memScoped {
    val failure = alloc<ObjCObjectVar<NSError?>>()
    waitUntilCompletedAndReturnError(failure.ptr) ?: error(failure.value?.localizedDescription ?: NOT_DRAWN)
  }

@OptIn(BetaInteropApi::class)
private fun errorDetail(message: String): Map<Any?, *> =
  NSDictionary.dictionaryWithObject(
    NSString.create(string = message),
    forKey = NSString.create(string = NSLocalizedDescriptionKey.orEmpty()),
  )

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.time() = compositionTime.toDuration()

@OptIn(ExperimentalForeignApi::class)
private fun ChainSnapshot.blackFrame(): CIImage =
  CIImage
    .imageWithColor(CIColor.blackColor)
    .imageByCroppingToRect(CGRectMake(0.0, 0.0, output.size.width.toDouble(), output.size.height.toDouble()))

@OptIn(ExperimentalForeignApi::class)
internal fun CIContext.startCodes(
  image: CIImage,
  output: CVPixelBufferRef,
  state: ChainSnapshot,
): CIRenderTask = started(image, output, state.output.size, BT709_CODE_SPACE).also { output.tagBt709() }

@OptIn(ExperimentalForeignApi::class)
internal fun CIContext.startHdr(
  image: CIImage,
  output: CVPixelBufferRef,
  state: ChainSnapshot,
): CIRenderTask {
  val transfer = state.encodedTransfer ?: error(NO_HDR_GRADE)
  val space = CGColorSpaceCreateWithName(transfer.colorSpaceName()) ?: error(NO_HDR_SPACE)
  output.tagHdr(transfer)
  return try {
    started(image, output, state.output.size, space)
  } finally {
    CGColorSpaceRelease(space)
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun CIContext.started(
  image: CIImage,
  output: CVPixelBufferRef,
  size: Size,
  space: CGColorSpaceRef?,
): CIRenderTask {
  val frame = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
  val covering =
    if (CGRectContainsRect(image.extent, frame)) {
      image
    } else {
      image.imageByCompositingOverImage(CIImage.imageWithColor(CIColor.clearColor).imageByCroppingToRect(frame))
    }
  val surface = CVPixelBufferGetIOSurface(output) ?: error(NO_SURFACE)
  val destination = CIRenderDestination(iOSurface = interpretObjCPointer<IOSurface>(surface.rawValue))
  destination.colorSpace = space
  return memScoped {
    val failure = alloc<ObjCObjectVar<NSError?>>()
    startTaskToRender(
      covering,
      fromRect = frame,
      toDestination = destination,
      atPoint = CGPointMake(0.0, 0.0),
      error = failure.ptr,
    ) ?: error(failure.value?.localizedDescription ?: NOT_DRAWN)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.tagHdr(transfer: HdrTransfer) {
  val function =
    when (transfer) {
      HdrTransfer.Pq -> kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ
      HdrTransfer.Hlg -> kCVImageBufferTransferFunction_ITU_R_2100_HLG
    }
  tagged(kCVImageBufferColorPrimaries_ITU_R_2020, function, kCVImageBufferYCbCrMatrix_ITU_R_2020)
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.tagBt709() =
  tagged(
    kCVImageBufferColorPrimaries_ITU_R_709_2,
    kCVImageBufferTransferFunction_ITU_R_709_2,
    kCVImageBufferYCbCrMatrix_ITU_R_709_2,
  )

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.tagged(
  primaries: CFStringRef?,
  transfer: CFStringRef?,
  matrix: CFStringRef?,
) {
  CVBufferSetAttachment(this, kCVImageBufferColorPrimariesKey, primaries, kCVAttachmentMode_ShouldPropagate)
  CVBufferSetAttachment(this, kCVImageBufferTransferFunctionKey, transfer, kCVAttachmentMode_ShouldPropagate)
  CVBufferSetAttachment(this, kCVImageBufferYCbCrMatrixKey, matrix, kCVAttachmentMode_ShouldPropagate)
}

private const val MOST_FRAMES_IN_FLIGHT = 2L
private const val NO_SURFACE = "AVFoundation handed the compositor a buffer with no surface to render into."
private const val NOT_DRAWN = "Core Image did not draw the frame."
private const val FINISHING_QUEUE = "dev.jordond.filmstrip.compositor"
private const val ERROR_DOMAIN = "dev.jordond.filmstrip.avfoundation.compositor"
private const val NO_OUTPUT_BUFFER = "AVFoundation handed the compositor no buffer to render into."
private const val NO_RENDERER = "This process has no Core Image context to render a frame through."
private const val NO_HDR_GRADE = "The ten-bit compositor was handed a plan that keeps no HDR grade."
private const val NO_HDR_SPACE = "Core Image has no BT.2100 color space to write a kept HDR grade in."

package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.avfoundation.internal.chain.BT709_CODE_SPACE
import dev.jordond.filmstrip.avfoundation.internal.chain.ChainSnapshot
import dev.jordond.filmstrip.avfoundation.internal.chain.ClipSpan
import dev.jordond.filmstrip.avfoundation.internal.chain.CoreImageChain
import dev.jordond.filmstrip.avfoundation.internal.chain.SourceFrameMismatch
import dev.jordond.filmstrip.avfoundation.internal.chain.colorSpaceName
import dev.jordond.filmstrip.avfoundation.internal.chain.sdPrimariesMoved
import dev.jordond.filmstrip.avfoundation.internal.chain.toneMapped
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectBase.OverrideInit
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFoundation.AVAsynchronousVideoCompositionRequest
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoCompositingProtocol
import platform.AVFoundation.AVVideoCompositionInstructionProtocol
import platform.AVFoundation.AVVideoCompositionRenderContext
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_2100_HLG
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_709_2
import platform.AVFoundation.AVVideoTransferFunction_SMPTE_ST_2084_PQ
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIImageColorSpace
import platform.CoreMedia.CMTimeRange
import platform.CoreMedia.kCMPersistentTrackID_Invalid
import platform.CoreVideo.CVBufferCopyAttachment
import platform.CoreVideo.CVBufferSetAttachment
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetPixelFormatType
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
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
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
import platform.CoreVideo.kCVPixelFormatType_64RGBAHalf
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSArray
import platform.Foundation.NSDictionary
import platform.Foundation.NSError
import platform.Foundation.NSLocalizedDescriptionKey
import platform.Foundation.NSNull
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.arrayWithArray
import platform.Foundation.create
import platform.Foundation.dictionaryWithObject
import platform.Foundation.numberWithInt
import platform.Foundation.numberWithUnsignedInt
import platform.VideoToolbox.VTPixelTransferSessionCreate
import platform.VideoToolbox.VTPixelTransferSessionInvalidate
import platform.VideoToolbox.VTPixelTransferSessionRefVar
import platform.VideoToolbox.VTPixelTransferSessionTransferImage
import platform.VideoToolbox.VTSessionSetProperty
import platform.VideoToolbox.kVTPixelTransferPropertyKey_DestinationColorPrimaries
import platform.VideoToolbox.kVTPixelTransferPropertyKey_DestinationTransferFunction
import platform.VideoToolbox.kVTPixelTransferPropertyKey_DestinationYCbCrMatrix
import platform.darwin.NSObject
import platform.darwin.NSObjectMeta
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal class AvCompositorInstruction(
  private val range: CValue<CMTimeRange>,
  private val tracks: Map<Pair<Int, Int>, Int>,
  val chain: CoreImageChain,
) : NSObject(),
  AVVideoCompositionInstructionProtocol {
  override fun timeRange(): CValue<CMTimeRange> = range

  override fun enablePostProcessing(): Boolean = false

  override fun containsTweening(): Boolean = true

  override fun requiredSourceTrackIDs(): List<*> = tracks.values.distinct().map(NSNumber::numberWithInt)

  override fun passthroughTrackID(): Int = kCMPersistentTrackID_Invalid

  fun trackOf(span: ClipSpan): Int = tracks.getValue(span.track to span.lane)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvCompositor
  @OverrideInit
  constructor() :
  NSObject(),
    AVVideoCompositingProtocol {
    override fun sourcePixelBufferAttributes(): Map<Any?, *> = compositorSourceAttributes()

    override fun requiredPixelBufferAttributesForRenderContext(): Map<Any?, *> = compositorOutputAttributes()

    override fun supportsHDRSourceFrames(): Boolean = true

    override fun canConformColorOfSourceFrames(): Boolean = true

    override fun renderContextChanged(newRenderContext: AVVideoCompositionRenderContext) = Unit

    override fun startVideoCompositionRequest(asyncVideoCompositionRequest: AVAsynchronousVideoCompositionRequest) =
      asyncVideoCompositionRequest.composed(::head) { image, output, state ->
        renderCodes(image, output, state)
        output.tagBt709()
      }

    companion object : NSObjectMeta()
  }

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvHdrCompositor
  @OverrideInit
  constructor() :
  NSObject(),
    AVVideoCompositingProtocol {
    override fun sourcePixelBufferAttributes(): Map<Any?, *> = hdrCompositorSourceAttributes()

    override fun requiredPixelBufferAttributesForRenderContext(): Map<Any?, *> = hdrCompositorOutputAttributes()

    override fun supportsHDRSourceFrames(): Boolean = true

    override fun canConformColorOfSourceFrames(): Boolean = false

    override fun renderContextChanged(newRenderContext: AVVideoCompositionRenderContext) = Unit

    override fun startVideoCompositionRequest(asyncVideoCompositionRequest: AVAsynchronousVideoCompositionRequest) =
      asyncVideoCompositionRequest.composed(::hdrHead, CIContext::writeHdr)

    companion object : NSObjectMeta()
  }

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.composed(
  head: (ClipSpan, CVPixelBufferRef, Duration) -> CIImage,
  write: CIContext.(CIImage, CVPixelBufferRef, ChainSnapshot) -> Unit,
) {
  autoreleasepool {
    try {
      render(head, write)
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
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.render(
  head: (ClipSpan, CVPixelBufferRef, Duration) -> CIImage,
  write: CIContext.(CIImage, CVPixelBufferRef, ChainSnapshot) -> Unit,
) {
  val instruction = videoCompositionInstruction() as AvCompositorInstruction
  val chain = instruction.chain
  val state = chain.current
  val time = time()
  val heads =
    (state.spansAt(time) + state.layersAt(time)).associateWith { span ->
      lazy {
        if (span.still != null) {
          state.blackFrame()
        } else {
          val frame = checkNotNull(sourceFrameByTrackID(instruction.trackOf(span))) { noSourceFrame(time) }
          head(span, frame, time)
        }
      }
    }
  val image = chain.drawn(state, time) { span -> span?.let { heads.getValue(it).value } ?: state.blackFrame() }

  val output = renderContext.newPixelBuffer() ?: error(NO_OUTPUT_BUFFER)
  try {
    val context = chain.renderer ?: error(NO_RENDERER)
    context.write(image, output, state)
    finishWithComposedVideoFrame(output)
  } finally {
    CVPixelBufferRelease(output)
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun compositorClass(): AVVideoCompositingProtocol = interpretObjCPointer(AvCompositor.objcPtr())

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun hdrCompositorClass(): AVVideoCompositingProtocol = interpretObjCPointer(AvHdrCompositor.objcPtr())

internal fun compositorSourceAttributes(): Map<Any?, *> =
  pixelFormats(
    kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange,
    kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
    kCVPixelFormatType_32BGRA,
  )

internal fun compositorOutputAttributes(): Map<Any?, *> = pixelFormats(kCVPixelFormatType_32BGRA)

internal fun hdrCompositorSourceAttributes(): Map<Any?, *> =
  pixelFormats(kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange, kCVPixelFormatType_64RGBAHalf)

internal fun hdrCompositorOutputAttributes(): Map<Any?, *> =
  pixelFormats(kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange)

@OptIn(BetaInteropApi::class)
private fun pixelFormats(vararg formats: UInt): Map<Any?, *> =
  NSDictionary.dictionaryWithObject(
    NSArray.arrayWithArray(formats.map(NSNumber::numberWithUnsignedInt)),
    forKey = NSString.create(string = PIXEL_FORMAT_KEY),
  )

@OptIn(BetaInteropApi::class)
private fun errorDetail(message: String): Map<Any?, *> =
  NSDictionary.dictionaryWithObject(
    NSString.create(string = message),
    forKey = NSString.create(string = NSLocalizedDescriptionKey.orEmpty()),
  )

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.time() = compositionTime.toDuration()

@OptIn(ExperimentalForeignApi::class)
private fun head(
  span: ClipSpan,
  frame: CVPixelBufferRef,
  time: Duration,
): CIImage {
  val carried = frame.hdrTransfer()
  if (span.sourceTransfer != carried) throw SourceFrameMismatch(transferMismatch(time, span.sourceTransfer, carried))
  return when {
    carried != null -> frame.toneMappedHead(carried)
    else -> frame.sdrHead(span.sdColor)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.hdrTransfer(): HdrTransfer? =
  when (tag(kCVImageBufferTransferFunctionKey)) {
    AVVideoTransferFunction_SMPTE_ST_2084_PQ -> HdrTransfer.Pq
    AVVideoTransferFunction_ITU_R_2100_HLG -> HdrTransfer.Hlg
    else -> null
  }

private fun transferMismatch(
  time: Duration,
  planned: HdrTransfer?,
  carried: HdrTransfer?,
): String =
  "The plan puts a clip of ${planned.describe()} at $time, and AVFoundation delivered a frame of ${carried.describe()}."

private fun noSourceFrame(time: Duration): String =
  "AVFoundation handed the compositor no frame of a clip it draws at $time."

private fun HdrTransfer?.describe(): String = this?.name ?: "SDR"

@OptIn(ExperimentalForeignApi::class)
private fun ChainSnapshot.blackFrame(): CIImage =
  CIImage
    .imageWithColor(CIColor.blackColor)
    .imageByCroppingToRect(CGRectMake(0.0, 0.0, output.size.width.toDouble(), output.size.height.toDouble()))

@OptIn(ExperimentalForeignApi::class)
internal fun CVPixelBufferRef.sdrHead(color: SdSourceColor?): CIImage {
  if (color != null) return rawCodes().sdPrimariesMoved(color).asBt709Codes()
  if (carriesBt709() || CVPixelBufferGetPixelFormatType(this) == kCVPixelFormatType_32BGRA) {
    return rawCodes().asBt709Codes()
  }

  val converted = convertedToBt709()
  try {
    return converted.rawCodes().asBt709Codes()
  } finally {
    CVPixelBufferRelease(converted)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.toneMappedHead(transfer: HdrTransfer): CIImage =
  rawCodes().toneMapped(transfer).asBt709Codes()

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.asBt709Codes(): CIImage =
  imageByColorMatchingColorSpaceToWorkingSpace(BT709_CODE_SPACE) ?: error(NO_CODE_SPACE)

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.tag(key: CFStringRef?): Any? = CFBridgingRelease(CVBufferCopyAttachment(this, key, null))

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.carriesBt709(): Boolean =
  tag(kCVImageBufferColorPrimariesKey) == AVVideoColorPrimaries_ITU_R_709_2 &&
    tag(kCVImageBufferTransferFunctionKey) == AVVideoTransferFunction_ITU_R_709_2 &&
    tag(kCVImageBufferYCbCrMatrixKey) == AVVideoYCbCrMatrix_ITU_R_709_2

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.convertedToBt709(): CVPixelBufferRef =
  memScoped {
    val session = alloc<VTPixelTransferSessionRefVar>()
    check(VTPixelTransferSessionCreate(null, session.ptr) == 0) { NO_TRANSFER }
    val transfer = session.value ?: error(NO_TRANSFER)
    try {
      VTSessionSetProperty(
        transfer,
        kVTPixelTransferPropertyKey_DestinationColorPrimaries,
        kCVImageBufferColorPrimaries_ITU_R_709_2,
      )
      VTSessionSetProperty(
        transfer,
        kVTPixelTransferPropertyKey_DestinationTransferFunction,
        kCVImageBufferTransferFunction_ITU_R_709_2,
      )
      VTSessionSetProperty(
        transfer,
        kVTPixelTransferPropertyKey_DestinationYCbCrMatrix,
        kCVImageBufferYCbCrMatrix_ITU_R_709_2,
      )
      val out = alloc<CVPixelBufferRefVar>()
      val created =
        CVPixelBufferCreate(
          null,
          CVPixelBufferGetWidth(this@convertedToBt709),
          CVPixelBufferGetHeight(this@convertedToBt709),
          sdrTransferFormat,
          null,
          out.ptr,
        )
      check(created == 0) { NO_TRANSFER }
      val buffer = out.value ?: error(NO_TRANSFER)
      if (VTPixelTransferSessionTransferImage(transfer, this@convertedToBt709, buffer) != 0) {
        CVPixelBufferRelease(buffer)
        error(NO_TRANSFER)
      }
      buffer
    } finally {
      VTPixelTransferSessionInvalidate(transfer)
      CFRelease(transfer)
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.rawCodes(): CIImage =
  CIImage.imageWithCVPixelBuffer(this, options = mapOf(kCIImageColorSpace to NSNull()))

@OptIn(ExperimentalForeignApi::class)
private fun CIContext.renderCodes(
  image: CIImage,
  output: CVPixelBufferRef,
  state: ChainSnapshot,
) {
  val size = state.output.size
  render(
    image,
    toCVPixelBuffer = output,
    bounds = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
    colorSpace = BT709_CODE_SPACE,
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun hdrHead(
  span: ClipSpan,
  frame: CVPixelBufferRef,
  time: Duration,
): CIImage = CIImage.imageWithCVPixelBuffer(frame)

@OptIn(ExperimentalForeignApi::class)
private fun CIContext.writeHdr(
  image: CIImage,
  output: CVPixelBufferRef,
  state: ChainSnapshot,
) {
  val transfer = state.encodedTransfer ?: error(NO_HDR_GRADE)
  val size = state.output.size
  val space = CGColorSpaceCreateWithName(transfer.colorSpaceName()) ?: error(NO_HDR_SPACE)
  try {
    render(
      image,
      toCVPixelBuffer = output,
      bounds = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
      colorSpace = space,
    )
  } finally {
    CGColorSpaceRelease(space)
  }
  output.tagHdr(transfer)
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

private const val ERROR_DOMAIN = "dev.jordond.filmstrip.avfoundation.compositor"
private const val NO_OUTPUT_BUFFER = "AVFoundation handed the compositor no buffer to render into."
private const val NO_TRANSFER = "VideoToolbox would not convert an SDR frame to BT.709."
private const val NO_RENDERER = "This process has no Core Image context to render a frame through."
private const val NO_HDR_GRADE = "The ten-bit compositor was handed a plan that keeps no HDR grade."
private const val NO_HDR_SPACE = "Core Image has no BT.2100 color space to write a kept HDR grade in."
private const val NO_CODE_SPACE = "Core Image would not read a tone mapped frame as BT.709 codes."

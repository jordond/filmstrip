package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.avfoundation.internal.chain.BT709_CODE_SPACE
import dev.jordond.filmstrip.avfoundation.internal.chain.ClipSpan
import dev.jordond.filmstrip.avfoundation.internal.chain.CoreImageChain
import dev.jordond.filmstrip.avfoundation.internal.chain.SourceFrameMismatch
import dev.jordond.filmstrip.avfoundation.internal.chain.blurredAlong
import dev.jordond.filmstrip.avfoundation.internal.chain.motionSince
import dev.jordond.filmstrip.avfoundation.internal.chain.rotated
import dev.jordond.filmstrip.avfoundation.internal.chain.sdPrimariesMoved
import dev.jordond.filmstrip.avfoundation.internal.chain.toneMapped
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_BUFFER_SURFACE_KEY
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectBase.OverrideInit
import kotlinx.cinterop.alloc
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
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIImageColorSpace
import platform.CoreMedia.CMTimeRange
import platform.CoreMedia.kCMPersistentTrackID_Invalid
import platform.CoreVideo.CVBufferCopyAttachment
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetPixelFormatType
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_709_2
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
import platform.CoreVideo.kCVPixelFormatType_64RGBAHalf
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSArray
import platform.Foundation.NSDictionary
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
  private val references: Map<Pair<Int, Int>, Int> = emptyMap(),
) : NSObject(),
  AVVideoCompositionInstructionProtocol {
  override fun timeRange(): CValue<CMTimeRange> = range

  override fun enablePostProcessing(): Boolean = false

  override fun containsTweening(): Boolean = true

  override fun requiredSourceTrackIDs(): List<*> =
    (tracks.values + references.values).distinct().map(NSNumber::numberWithInt)

  override fun passthroughTrackID(): Int = kCMPersistentTrackID_Invalid

  fun trackOf(span: ClipSpan): Int = tracks.getValue(span.track to span.lane)

  fun referenceTrackOf(span: ClipSpan): Int = references.getValue(span.track to span.lane)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvCompositor
  @OverrideInit
  constructor() :
  NSObject(),
    AVVideoCompositingProtocol {
    private val frames = FramesInFlight()

    override fun sourcePixelBufferAttributes(): Map<Any?, *> = compositorSourceAttributes()

    override fun requiredPixelBufferAttributesForRenderContext(): Map<Any?, *> = compositorOutputAttributes()

    override fun supportsHDRSourceFrames(): Boolean = true

    override fun canConformColorOfSourceFrames(): Boolean = true

    override fun renderContextChanged(newRenderContext: AVVideoCompositionRenderContext) = Unit

    override fun startVideoCompositionRequest(asyncVideoCompositionRequest: AVAsynchronousVideoCompositionRequest) =
      asyncVideoCompositionRequest.composed(
        AVAsynchronousVideoCompositionRequest::sdrPicture,
        CIContext::startCodes,
        frames,
      )

    companion object : NSObjectMeta()
  }

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvHdrCompositor
  @OverrideInit
  constructor() :
  NSObject(),
    AVVideoCompositingProtocol {
    private val frames = FramesInFlight()

    override fun sourcePixelBufferAttributes(): Map<Any?, *> = hdrCompositorSourceAttributes()

    override fun requiredPixelBufferAttributesForRenderContext(): Map<Any?, *> = hdrCompositorOutputAttributes()

    override fun supportsHDRSourceFrames(): Boolean = true

    override fun canConformColorOfSourceFrames(): Boolean = false

    override fun renderContextChanged(newRenderContext: AVVideoCompositionRenderContext) = Unit

    override fun startVideoCompositionRequest(asyncVideoCompositionRequest: AVAsynchronousVideoCompositionRequest) =
      asyncVideoCompositionRequest.composed(
        AVAsynchronousVideoCompositionRequest::hdrPicture,
        CIContext::startHdr,
        frames,
      )

    companion object : NSObjectMeta()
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

internal fun compositorOutputAttributes(): Map<Any?, *> = onSurface(pixelFormats(kCVPixelFormatType_32BGRA))

internal fun hdrCompositorSourceAttributes(): Map<Any?, *> =
  pixelFormats(kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange, kCVPixelFormatType_64RGBAHalf)

internal fun hdrCompositorOutputAttributes(): Map<Any?, *> =
  onSurface(pixelFormats(kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange))

@OptIn(BetaInteropApi::class)
private fun onSurface(attributes: Map<Any?, *>): Map<Any?, *> =
  attributes + (NSString.create(string = PIXEL_BUFFER_SURFACE_KEY) to emptyMap<Any?, Any?>())

@OptIn(BetaInteropApi::class)
private fun pixelFormats(vararg formats: UInt): Map<Any?, *> =
  NSDictionary.dictionaryWithObject(
    NSArray.arrayWithArray(formats.map(NSNumber::numberWithUnsignedInt)),
    forKey = NSString.create(string = PIXEL_FORMAT_KEY),
  )

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.sdrPicture(
  instruction: AvCompositorInstruction,
  span: ClipSpan,
  time: Duration,
): CIImage {
  val shown = frameOf(instruction.trackOf(span), time).codesOf(span, time)
  val scale = span.shutterScaleAt(time) ?: return shown.asBt709Codes()
  val reference = frameOf(instruction.referenceTrackOf(span), time).codesOf(span, time)
  return shown.blurredAlong(shown.motionSince(reference), scale).asBt709Codes()
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.hdrPicture(
  instruction: AvCompositorInstruction,
  span: ClipSpan,
  time: Duration,
): CIImage = CIImage.imageWithCVPixelBuffer(frameOf(instruction.trackOf(span), time)).rotated(span.rotationDegrees)

@OptIn(ExperimentalForeignApi::class)
private fun AVAsynchronousVideoCompositionRequest.frameOf(
  track: Int,
  time: Duration,
): CVPixelBufferRef = checkNotNull(sourceFrameByTrackID(track)) { noSourceFrame(time) }

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.codesOf(
  span: ClipSpan,
  time: Duration,
): CIImage {
  val carried = hdrTransfer()
  if (span.sourceTransfer != carried) throw SourceFrameMismatch(transferMismatch(time, span.sourceTransfer, carried))
  val codes = if (carried != null) rawCodes().toneMapped(carried) else sdrCodes(span.sdColor)
  return codes.rotated(span.rotationDegrees)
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
internal fun CVPixelBufferRef.sdrCodes(color: SdSourceColor?): CIImage {
  if (color != null) return rawCodes().sdPrimariesMoved(color)
  if (carriesBt709() || CVPixelBufferGetPixelFormatType(this) == kCVPixelFormatType_32BGRA) {
    return rawCodes()
  }

  val converted = convertedToBt709()
  try {
    return converted.rawCodes()
  } finally {
    CVPixelBufferRelease(converted)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.asBt709Codes(): CIImage =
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

private const val NO_TRANSFER = "VideoToolbox would not convert an SDR frame to BT.709."
private const val NO_CODE_SPACE = "Core Image would not read a tone mapped frame as BT.709 codes."

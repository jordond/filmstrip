package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.DEFAULT_HDR_LADDER
import dev.jordond.filmstrip.transform.internal.HDR_PROBE_SIZE
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import dev.jordond.filmstrip.transform.internal.smallestAccepted
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRefVar
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFBooleanRef
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreMedia.kCMVideoCodecType_H264
import platform.CoreMedia.kCMVideoCodecType_HEVC
import platform.CoreVideo.kCVPixelBufferPixelFormatTypeKey
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
import platform.VideoToolbox.VTCompressionSessionCreate
import platform.VideoToolbox.VTCompressionSessionInvalidate
import platform.VideoToolbox.VTCompressionSessionRef
import platform.VideoToolbox.VTCompressionSessionRefVar
import platform.VideoToolbox.VTCopyVideoEncoderList
import platform.VideoToolbox.VTSessionCopyProperty
import platform.VideoToolbox.VTSessionSetProperty
import platform.VideoToolbox.kVTCompressionPropertyKey_ProfileLevel
import platform.VideoToolbox.kVTCompressionPropertyKey_UsingHardwareAcceleratedVideoEncoder
import platform.VideoToolbox.kVTProfileLevel_HEVC_Main10_AutoLevel
import platform.VideoToolbox.kVTVideoEncoderList_CodecType
import platform.VideoToolbox.kVTVideoEncoderList_IsHardwareAccelerated
import platform.darwin.noErr

@OptIn(ExperimentalForeignApi::class)
internal fun avEncoderCapabilities(): DeviceCapabilities {
  val hardwareCodecs = hardwareAcceleratedCodecTypes()
  val video = VIDEO_CODEC_TYPES.mapNotNull { (codec, type) -> probeVideo(codec, type, type in hardwareCodecs) }

  return DeviceCapabilities(
    video = video,
    audio =
      listOf(
        AudioEncoderCapability(
          codec = AudioCodec.Aac,
          sampleRates = SUPPORTED_SAMPLE_RATES,
          maxChannelCount = MAX_CHANNELS,
        ),
      ) + probedAudioEncoders(),
    supportsHdrEncoding = hdrProbeCodecType(video)?.let(::opensMain10Session) ?: false,
    concurrentSessionBudget = null,
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun probeVideo(
  codec: VideoCodec,
  codecType: UInt,
  hardwareFromList: Boolean,
): VideoEncoderCapability? {
  val (largest, probe) =
    RESOLUTION_LADDER.firstNotNullOfOrNull { size -> canEncode(codecType, size)?.let { size to it } }
      ?: return null
  val smallest = smallestAccepted { size -> canEncode(codecType, size) != null } ?: return null

  return VideoEncoderCapability(
    codec = codec,
    encoderName = null,
    maxSize = largest,
    minSize = smallest,
    maxFrameRate = null,
    maxBitrate = null,
    isHardwareAccelerated = hardwareFlag(session = probe.hardwareAccelerated, listed = hardwareFromList),
    sizeAlignment = SIZE_ALIGNMENT,
  )
}

internal fun hardwareFlag(
  session: Boolean?,
  listed: Boolean,
): Boolean? = session ?: true.takeIf { listed }

@OptIn(ExperimentalForeignApi::class)
private fun hardwareAcceleratedCodecTypes(): Set<UInt> =
  memScoped {
    val listOut = alloc<CFArrayRefVar>()
    val status = VTCopyVideoEncoderList(null, listOut.ptr)
    val encoders = listOut.value ?: return emptySet()

    try {
      if (status != noErr.toInt()) return emptySet()

      val count = CFArrayGetCount(encoders).toInt()
      (0 until count)
        .mapNotNull { index -> CFArrayGetValueAtIndex(encoders, index.toLong())?.asDictionary() }
        .filter { it.isHardwareAccelerated() }
        .mapNotNullTo(mutableSetOf()) { it.codecType() }
    } finally {
      CFRelease(encoders)
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun COpaquePointer.asDictionary(): CFDictionaryRef = reinterpret()

@OptIn(ExperimentalForeignApi::class)
private fun CFDictionaryRef.isHardwareAccelerated(): Boolean {
  val value = CFDictionaryGetValue(this, kVTVideoEncoderList_IsHardwareAccelerated) ?: return false
  val flag: CFBooleanRef = value.reinterpret()
  return CFBooleanGetValue(flag)
}

@OptIn(ExperimentalForeignApi::class)
private fun CFDictionaryRef.codecType(): UInt? {
  val value = CFDictionaryGetValue(this, kVTVideoEncoderList_CodecType) ?: return null
  return memScoped {
    val code = alloc<IntVar>()
    if (CFNumberGetValue(value.reinterpret(), kCFNumberSInt32Type, code.ptr)) code.value.toUInt() else null
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun canEncode(
  codecType: UInt,
  size: Size,
): SessionProbe? =
  memScoped {
    val session = alloc<VTCompressionSessionRefVar>()
    val status =
      VTCompressionSessionCreate(
        allocator = null,
        width = size.width,
        height = size.height,
        codecType = codecType,
        encoderSpecification = null,
        sourceImageBufferAttributes = null,
        compressedDataAllocator = null,
        outputCallback = null,
        outputCallbackRefCon = null,
        compressionSessionOut = session.ptr as CValuesRef<VTCompressionSessionRefVar>,
      )

    val opened = session.value
    if (status != noErr.toInt() || opened == null) return@memScoped null

    val hardware = opened.usesHardwareAcceleration()
    VTCompressionSessionInvalidate(opened)
    CFRelease(opened)
    SessionProbe(hardware)
  }

@OptIn(ExperimentalForeignApi::class)
private fun VTCompressionSessionRef.usesHardwareAcceleration(): Boolean? =
  memScoped {
    val propertyValueOut = alloc<COpaquePointerVar>()
    val status =
      VTSessionCopyProperty(
        this@usesHardwareAcceleration,
        kVTCompressionPropertyKey_UsingHardwareAcceleratedVideoEncoder,
        null,
        propertyValueOut.ptr,
      )
    val flag = propertyValueOut.value
    if (status != noErr.toInt() || flag == null) return@memScoped null

    val hardware = CFBooleanGetValue(flag.reinterpret())
    CFRelease(flag)
    hardware
  }

private class SessionProbe(
  val hardwareAccelerated: Boolean?,
)

internal fun hdrProbeCodecType(video: List<VideoEncoderCapability>): UInt? {
  val codec = DEFAULT_HDR_LADDER.firstOrNull { ladder -> video.any { it.codec == ladder } } ?: return null
  return VIDEO_CODEC_TYPES[codec]
}

@OptIn(ExperimentalForeignApi::class)
private fun opensMain10Session(codecType: UInt): Boolean {
  val sourceAttributes = tenBitSourceAttributes() ?: return false

  return try {
    memScoped {
      val session = alloc<VTCompressionSessionRefVar>()
      val size = HDR_PROBE_SIZE
      val status =
        VTCompressionSessionCreate(
          allocator = null,
          width = size.width,
          height = size.height,
          codecType = codecType,
          encoderSpecification = null,
          sourceImageBufferAttributes = sourceAttributes,
          compressedDataAllocator = null,
          outputCallback = null,
          outputCallbackRefCon = null,
          compressionSessionOut = session.ptr as CValuesRef<VTCompressionSessionRefVar>,
        )

      val opened = session.value
      if (status != noErr.toInt() || opened == null) return@memScoped false

      val profileStatus =
        VTSessionSetProperty(opened, kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_HEVC_Main10_AutoLevel)
      VTCompressionSessionInvalidate(opened)
      CFRelease(opened)
      profileStatus == noErr.toInt()
    }
  } finally {
    CFRelease(sourceAttributes)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun tenBitSourceAttributes(): CFDictionaryRef? =
  memScoped {
    val format = alloc<UIntVar>()
    format.value = kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
    val value = CFNumberCreate(null, kCFNumberSInt32Type, format.ptr) ?: return@memScoped null

    val keys = allocArrayOf(kCVPixelBufferPixelFormatTypeKey)
    val values = allocArrayOf(value.reinterpret<CPointed>())
    val dictionary =
      CFDictionaryCreate(
        allocator = null,
        keys = keys.reinterpret(),
        values = values.reinterpret(),
        numValues = 1,
        keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
        valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
      )
    CFRelease(value)
    dictionary
  }

private val VIDEO_CODEC_TYPES: Map<VideoCodec, UInt> =
  mapOf(
    VideoCodec.H264 to kCMVideoCodecType_H264,
    VideoCodec.Hevc to kCMVideoCodecType_HEVC,
  )

private const val SIZE_ALIGNMENT = 2

internal const val MAX_CHANNELS = 2

private val SUPPORTED_SAMPLE_RATES = listOf(44_100, 48_000)

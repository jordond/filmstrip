import Foundation
import CoreImage
import CoreGraphics
import IosHarness

func candidateA(_ image: HandoffImage) -> CGImage? {
    guard let raw = image.cgImage() else { return nil }
    return Unmanaged<CGImage>.fromOpaque(raw).takeUnretainedValue()
}

func candidateB(_ image: HandoffImage) -> CIImage? {
    return image.ciImage()
}

func candidateC(_ image: HandoffImage) -> Int {
    let bytes = image.toRgba8888()
    return Int(bytes.size)
}

func candidateCBulk(_ image: HandoffImage) -> Data {
    let bytes = image.toRgba8888()
    var out = Data(capacity: Int(bytes.size))
    for i in 0..<bytes.size {
        out.append(UInt8(bitPattern: bytes.get(index: i)))
    }
    return out
}

func matchResult(_ result: HandoffResult) -> String {
    if let success = result as? HandoffResultSuccess {
        return "ok \(success.image.widthPx)x\(success.image.heightPx) @ \(success.presentationTimeMillis)"
    } else if let failure = result as? HandoffResultFailure {
        return "fail \(failure.message)"
    }
    return "unreachable"
}

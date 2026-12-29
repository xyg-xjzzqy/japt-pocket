import Foundation
import UIKit
import ImageIO

/// 聊天图片与动图处理：
/// - GIF 动图 <= 1.5MB 原样保留，确保动效完整；
/// - 静态图按目标长边（图片 1280px / 表情包 512px）缩放压至 <= 512KB；
/// - 头像压至 data URL 原始字节 <= 32KB；
/// - 支持 ImageIO 逐帧解码 GIF 动图为 UIImage.animatedImage。
enum ChatImageCodec {

    static let maxStaticBytes = 512 * 1024
    static let maxGifBytes = 1_572_864

    struct PreparedMedia {
        let data: Data
        let mime: String
        let width: Int
        let height: Int
    }

    static func isGif(_ data: Data) -> Bool {
        guard data.count >= 6 else { return false }
        let head = [UInt8](data.prefix(6))
        return head[0] == 0x47 && head[1] == 0x49 && head[2] == 0x46 && head[3] == 0x38
            && (head[4] == 0x37 || head[4] == 0x39) && head[5] == 0x61
    }

    static func detectMime(_ data: Data) -> String {
        if isGif(data) { return "image/gif" }
        if data.count >= 8 {
            let b = [UInt8](data.prefix(8))
            if b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47 { return "image/png" }
            if b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46 && data.count >= 12 {
                let b2 = [UInt8](data[8..<12])
                if b2 == [0x57, 0x45, 0x42, 0x50] { return "image/webp" }
            }
        }
        return "image/jpeg"
    }

    static func imagePixelSize(_ data: Data) -> (Int, Int) {
        if let src = CGImageSourceCreateWithData(data as CFData, nil),
           let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any],
           let w = props[kCGImagePropertyPixelWidth] as? Int,
           let h = props[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0 {
            return (w, h)
        }
        if let img = UIImage(data: data) {
            return (max(1, Int(img.size.width * img.scale)), max(1, Int(img.size.height * img.scale)))
        }
        return (1, 1)
    }

    /// 上传到聊天室的图片 / 表情包：GIF <= 1.5MB 原样保留；静态图缩放压缩至 <= 512KB。
    static func prepareMedia(_ raw: Data, forSticker: Bool = false) -> PreparedMedia? {
        if isGif(raw) {
            guard raw.count <= maxGifBytes else { return nil }
            let (w, h) = imagePixelSize(raw)
            return PreparedMedia(data: raw, mime: "image/gif", width: w, height: h)
        }
        guard let image = UIImage(data: raw) else { return nil }
        let normalized = normalizeOrientation(image, opaque: !forSticker)
        let maxSide: Double = forSticker ? 512 : 1280
        let resized = resize(normalized, maxDimension: maxSide, opaque: !forSticker)
        let w = max(1, Int(resized.size.width))
        let h = max(1, Int(resized.size.height))
        if forSticker, let png = resized.pngData(), png.count <= maxStaticBytes {
            return PreparedMedia(data: png, mime: "image/png", width: w, height: h)
        }
        for quality in [0.84, 0.74, 0.64, 0.54, 0.44, 0.36, 0.28] {
            if let data = resized.jpegData(compressionQuality: CGFloat(quality)), data.count <= maxStaticBytes {
                return PreparedMedia(data: data, mime: "image/jpeg", width: w, height: h)
            }
        }
        let smaller = resize(resized, maxDimension: forSticker ? 360 : 900, opaque: true)
        if let data = smaller.jpegData(compressionQuality: 0.52), data.count <= maxStaticBytes {
            return PreparedMedia(data: data, mime: "image/jpeg", width: max(1, Int(smaller.size.width)), height: max(1, Int(smaller.size.height)))
        }
        return nil
    }

    /// 头像：缩到 256 以内，JPEG 质量自适应，编码后 base64 data URL 的原始字节 <= 32KB。
    static func prepareAvatarDataURL(_ raw: Data) -> String? {
        guard let image = UIImage(data: raw) else { return nil }
        let normalized = normalizeOrientation(image, opaque: true)
        for dimension in [256.0, 192.0, 144.0, 112.0, 96.0, 72.0] {
            let resized = resize(normalized, maxDimension: dimension, opaque: true)
            for quality in [0.82, 0.72, 0.62, 0.52, 0.42, 0.32] {
                guard let data = resized.jpegData(compressionQuality: CGFloat(quality)), !data.isEmpty, data.count <= 32_768 else { continue }
                let dataURL = "data:image/jpeg;base64," + data.base64EncodedString()
                if dataURL.count <= 44_000 { return dataURL }
            }
        }
        return nil
    }

    /// 解码头像 data URL（data:image/...;base64,...）为 UIImage。
    static func decodeDataURL(_ value: String) -> UIImage? {
        guard let range = value.range(of: "base64,") else { return nil }
        let raw = String(value[range.upperBound...])
        guard let data = Data(base64Encoded: raw, options: [.ignoreUnknownCharacters]) else { return nil }
        return UIImage(data: data)
    }

    /// 解码静态图或 GIF 动图（利用系统 ImageIO，零第三方依赖）。
    static func decodeDisplayImage(_ data: Data) -> UIImage? {
        guard isGif(data), let source = CGImageSourceCreateWithData(data as CFData, nil) else {
            return UIImage(data: data)
        }
        let count = CGImageSourceGetCount(source)
        guard count > 1 else { return UIImage(data: data) }
        let maxFrames = min(count, 90)
        var frames: [UIImage] = []
        var totalDuration: Double = 0
        for i in 0..<maxFrames {
            guard let cg = CGImageSourceCreateImageAtIndex(source, i, nil) else { continue }
            frames.append(UIImage(cgImage: cg))
            totalDuration += gifFrameDuration(source: source, index: i)
        }
        guard !frames.isEmpty else { return UIImage(data: data) }
        return UIImage.animatedImage(with: frames, duration: max(totalDuration, 0.1)) ?? frames.first
    }

    private static func gifFrameDuration(source: CGImageSource, index: Int) -> Double {
        guard let props = CGImageSourceCopyPropertiesAtIndex(source, index, nil) as? [CFString: Any],
              let gif = props[kCGImagePropertyGIFDictionary] as? [CFString: Any] else { return 0.1 }
        let unclamped = gif[kCGImagePropertyGIFUnclampedDelayTime] as? Double
        let clamped = gif[kCGImagePropertyGIFDelayTime] as? Double
        let d = unclamped ?? clamped ?? 0.1
        return d < 0.02 ? 0.1 : d
    }

    private static func normalizeOrientation(_ image: UIImage, opaque: Bool) -> UIImage {
        if image.imageOrientation == .up { return image }
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        format.opaque = opaque
        let renderer = UIGraphicsImageRenderer(size: image.size, format: format)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: image.size))
        }
    }

    private static func resize(_ image: UIImage, maxDimension: Double, opaque: Bool) -> UIImage {
        let w = Double(image.size.width)
        let h = Double(image.size.height)
        guard w > 0, h > 0 else { return image }
        let scale = min(1.0, maxDimension / max(w, h))
        if scale >= 1.0 { return image }
        let target = CGSize(width: max(1, (w * scale).rounded()), height: max(1, (h * scale).rounded()))
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        format.opaque = opaque
        let renderer = UIGraphicsImageRenderer(size: target, format: format)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
    }
}

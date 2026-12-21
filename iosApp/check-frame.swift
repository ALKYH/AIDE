// CI-only. Reject the launch screen, black frames and the status bar alone.
// Sample the AIDE wordmark, syntax-highlighted example and bottom toolbar.
import Foundation
import CoreGraphics
import ImageIO

let url = URL(fileURLWithPath: CommandLine.arguments[1])
guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
      let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
    exit(2)
}

let w = image.width, h = image.height
let flags = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
guard let context = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8,
                              bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                              bitmapInfo: flags),
      let data = context.data else { exit(2) }
context.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
let pixels = data.assumingMemoryBound(to: UInt8.self)
var logo = 0, code = 0, controls = 0, upper = 0, middle = 0
for y in stride(from: h / 16, to: h * 96 / 100, by: 2) {
    for x in stride(from: 0, to: w, by: 2) {
        let i = (y * w + x) * 4
        let r = Int(pixels[i]), g = Int(pixels[i + 1]), b = Int(pixels[i + 2])
        if max(r, g, b) < 150 {
            if y >= h * 16 / 100 && y < h * 33 / 100 { upper += 1 }
            if y >= h * 35 / 100 && y < h * 65 / 100 { middle += 1 }
        }
        if y < h * 15 / 100 && x < w / 4 && g > r + 30 && g > b + 5 { logo += 1 }
        if y >= h * 15 / 100 && y < h / 2 && max(r, g, b) - min(r, g, b) > 35 { code += 1 }
        if y > h * 83 / 100 && max(r, g, b) < 150 { controls += 1 }
    }
}
print("Rendered pixels — logo \(logo), syntax \(code), controls \(controls)")
print("Body text — upper \(upper), middle \(middle)")
switch CommandLine.arguments.last ?? "Editor" {
case "Git": exit(logo > 15 && upper > 160 && controls > 80 ? 0 : 1)
case "Chat": exit(middle > 150 && controls > 80 ? 0 : 1)
default: exit(logo > 15 && code > 30 && controls > 80 ? 0 : 1)
}

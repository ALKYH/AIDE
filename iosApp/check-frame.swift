// CI-only. Reject the launch screen, black frames and the status bar alone.
// Verify the centered project, page content and four independent dock cells.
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
var dock = [0, 0, 0, 0]
var project = 0, logo = 0, code = 0, controls = 0, upper = 0, middle = 0
for y in stride(from: h / 16, to: h * 96 / 100, by: 2) {
    for x in stride(from: 0, to: w, by: 2) {
        let i = (y * w + x) * 4
        let r = Int(pixels[i]), g = Int(pixels[i + 1]), b = Int(pixels[i + 2])
        if max(r, g, b) < 150 {
            if y > h * 89 / 100 { dock[min(3, x * 4 / w)] += 1 }
            if y >= h * 14 / 100 && y < h * 33 / 100 { upper += 1 }
            if y >= h * 35 / 100 && y < h * 65 / 100 { middle += 1 }
        }
        if y < h * 14 / 100 && x > w / 3 && x < 2 * w / 3 && g > r + 25 && g > b + 5 { project += 1 }
        if y < h * 15 / 100 && x < w / 4 && g > r + 30 && g > b + 5 { logo += 1 }
        if y >= h * 12 / 100 && y < h / 2 && max(r, g, b) - min(r, g, b) > 35 { code += 1 }
        if y > h * 83 / 100 && max(r, g, b) < 150 { controls += 1 }
    }
}
print("Rendered pixels — logo \(logo), syntax \(code), controls \(controls)")
print("Body text — upper \(upper), middle \(middle)")
print("Project \(project), dock \(dock)")
guard project > 15 && dock.allSatisfy({ $0 > 25 }) && controls > 100 else { exit(1) }
switch CommandLine.arguments.last ?? "Editor" {
case "Chat": exit(logo > 15 && middle > 150 ? 0 : 1)
case "Editor": exit(code > 30 && upper > 40 ? 0 : 1)
case "Files": exit(upper > 70 ? 0 : 1)
case "Git":
    // Two separated, full-width Miuix input surfaces with visible label text.
    var fields = 0, rows = 0, labelInk = 0
    for y in h / 5 ... h * 2 / 3 {
        let i = (y * w + w * 3 / 4) * 4
        let gray = Int(pixels[i])
        if (230...245).contains(gray) && abs(gray - Int(pixels[i + 2])) < 4 {
            rows += 1
            for x in stride(from: w / 10, to: w / 2, by: 3) {
                if pixels[(y * w + x) * 4] < 150 { labelInk += 1 }
            }
        } else {
            if rows > h / 32 && labelInk > 40 { fields += 1 }
            rows = 0
            labelInk = 0
        }
    }
    print("Visible connection fields \(fields)")
    exit(upper > 100 && fields == 2 ? 0 : 1)
case "Output", "Settings": exit(upper > 100 && middle > 90 ? 0 : 1)
default: exit(1)
}

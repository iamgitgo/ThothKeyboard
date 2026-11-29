// Thoth Keyboard: photo/screenshot to text on the Mac with Apple Vision.
// Reads ONE image (JPEG/PNG) from stdin, prints the recognised lines to stdout. Nothing is written to disk, nothing is logged.
// Build (done automatically by obsidian_routes.py on first use): swiftc -O ocr_vision.swift -o ocr_vision
import Foundation
import Vision
import ImageIO

let data = FileHandle.standardInput.readDataToEndOfFile()
guard !data.isEmpty,
      let src = CGImageSourceCreateWithData(data as CFData, nil),
      let img = CGImageSourceCreateImageAtIndex(src, 0, nil) else {
    FileHandle.standardError.write("bad image\n".data(using: .utf8)!)
    exit(2)
}
let req = VNRecognizeTextRequest()
req.recognitionLevel = .accurate
req.usesLanguageCorrection = true
req.automaticallyDetectsLanguage = true
let handler = VNImageRequestHandler(cgImage: img, options: [:])
do { try handler.perform([req]) } catch {
    FileHandle.standardError.write("ocr failed\n".data(using: .utf8)!)
    exit(3)
}
let obs = (req.results ?? []).sorted {
    // top to bottom, then left to right (Vision's origin is bottom-left)
    if abs($0.boundingBox.midY - $1.boundingBox.midY) > 0.012 { return $0.boundingBox.midY > $1.boundingBox.midY }
    return $0.boundingBox.minX < $1.boundingBox.minX
}
let lines = obs.compactMap { $0.topCandidates(1).first?.string }
print(lines.joined(separator: "\n"))

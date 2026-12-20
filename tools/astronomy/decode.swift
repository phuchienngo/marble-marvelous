// Decode the base level of the tiled ASTC textures with Metal on Apple Silicon.
import Foundation
import Metal

guard CommandLine.arguments.count == 3, let device = MTLCreateSystemDefaultDevice(),
      let queue = device.makeCommandQueue() else {
    fatalError("Expected a NanoUniverse.framework directory, output directory and a Metal device")
}
let library = try device.makeLibrary(source: """
#include <metal_stdlib>
using namespace metal;
kernel void unpack(texture2d<float, access::read> src [[texture(0)]],
                   texture2d<float, access::write> dst [[texture(1)]],
                   uint2 p [[thread_position_in_grid]]) {
    dst.write(src.read(p), p);
}
""", options: nil)
let pipeline = try device.makeComputePipelineState(function: library.makeFunction(name: "unpack")!)
let input = URL(fileURLWithPath: CommandLine.arguments[1])
let output = URL(fileURLWithPath: CommandLine.arguments[2])

// Use 2048px day faces and the highest available light and cloud resolutions.
for (layer, deviceClass, width, block) in [
    ("a", "iphone", 1024, 6), ("e", "ipad", 992, 4), ("c", "ipad", 512, 4)
] {
    for tile in 0..<24 {
        try autoreleasepool {
            let name = String(format: "p03-i%02d-", tile) + layer
            let url = input.appendingPathComponent("\(name)-calliope~\(deviceClass).art")
            let bytes = try Data(contentsOf: url)
            let blocks = (width + block - 1) / block
            guard bytes.count >= 8 + blocks * blocks * 16,
                  bytes[0] == (block == 6 ? 15 : 53), bytes[2] == 9,
                  Int(bytes[4]) + Int(bytes[5]) * 256 == width,
                  Int(bytes[6]) + Int(bytes[7]) * 256 == width else {
                fatalError("Unsupported texture layout in \(url)")
            }
            let format: MTLPixelFormat = block == 4 ? .astc_4x4_ldr : .astc_6x6_ldr
            let source = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: format, width: width, height: width, mipmapped: false)
            let target = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .rgba8Unorm, width: width, height: width, mipmapped: false)
            target.usage = [.shaderWrite, .shaderRead]
            let src = device.makeTexture(descriptor: source)!
            let dst = device.makeTexture(descriptor: target)!
            let region = MTLRegionMake2D(0, 0, width, width)
            bytes.withUnsafeBytes { buffer in
                src.replace(region: region, mipmapLevel: 0, withBytes: buffer.baseAddress! + 8,
                            bytesPerRow: blocks * 16)
            }
            let command = queue.makeCommandBuffer()!
            let encoder = command.makeComputeCommandEncoder()!
            encoder.setComputePipelineState(pipeline)
            encoder.setTexture(src, index: 0)
            encoder.setTexture(dst, index: 1)
            encoder.dispatchThreads(MTLSize(width: width, height: width, depth: 1),
                                    threadsPerThreadgroup: MTLSize(width: 8, height: 8, depth: 1))
            encoder.endEncoding()
            command.commit()
            command.waitUntilCompleted()
            if let error = command.error { throw error }
            var pixels = Data(count: width * width * 4)
            pixels.withUnsafeMutableBytes { buffer in
                dst.getBytes(buffer.baseAddress!, bytesPerRow: width * 4, from: region, mipmapLevel: 0)
            }
            try pixels.write(to: output.appendingPathComponent(name + ".rgba"))
        }
    }
}

package com.phuchienngo.marblemarvelous.filament

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel

internal class FilamentEarthMesh private constructor(
  val vertices: ByteBuffer,
  val indices: ByteBuffer,
  val vertexCount: Int,
  val indexCount: Int,
  val radius: Float
) {
  companion object {
    const val NORMAL_OFFSET_BYTES: Int = 3 * Float.SIZE_BYTES
    const val VERTEX_STRIDE_BYTES: Int = (3 + 4) * Float.SIZE_BYTES

    fun read(input: InputStream): FilamentEarthMesh {
      val stream: DataInputStream = DataInputStream(input)
      require(stream.readInt() == HEADER_MAGIC)
      val vertexCount: Int = Integer.reverseBytes(stream.readInt())
      val indexCount: Int = Integer.reverseBytes(stream.readInt())
      val radius: Float = Float.fromBits(Integer.reverseBytes(stream.readInt()))
      require(vertexCount in 1..(1 shl Short.SIZE_BITS))
      require(indexCount > 0 && indexCount % 3 == 0)
      require(radius > 0.0f && radius.isFinite())

      val channel: ReadableByteChannel = input as? ReadableByteChannel ?: Channels.newChannel(input)
      val vertices: ByteBuffer = FilamentDirectBuffers.readDirect(channel, vertexCount * VERTEX_STRIDE_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN)
      val indices: ByteBuffer = FilamentDirectBuffers.readDirect(channel, Math.multiplyExact(indexCount, Short.SIZE_BYTES))
        .order(ByteOrder.LITTLE_ENDIAN)
      require(stream.read() == -1)
      return FilamentEarthMesh(vertices, indices, vertexCount, indexCount, radius)
    }

    private const val HEADER_MAGIC: Int = 0x454D3031 // EM01
  }
}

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
    const val VERTEX_STRIDE_BYTES: Int = NORMAL_OFFSET_BYTES * 2

    fun read(input: InputStream): FilamentEarthMesh {
      val stream: DataInputStream = DataInputStream(input)
      val format: Int = stream.readInt()
      require(format == LEGACY_FORMAT || format == PACKED_FORMAT)
      val vertexCount: Int = Integer.reverseBytes(stream.readInt())
      val indexCount: Int = Integer.reverseBytes(stream.readInt())
      val radius: Float = Float.fromBits(Integer.reverseBytes(stream.readInt()))
      require(vertexCount in 1..(1 shl Short.SIZE_BITS))
      require(indexCount > 0 && indexCount % 3 == 0)
      require(radius > 0.0f && radius.isFinite())

      val vertices: ByteBuffer = ByteBuffer
        .allocateDirect(vertexCount * VERTEX_STRIDE_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN)
      if (format == PACKED_FORMAT) {
        readPackedVertices(stream, vertices, vertexCount)
      } else {
        readLegacyVertices(stream, vertices, vertexCount)
      }

      val channel: ReadableByteChannel = input as? ReadableByteChannel ?: Channels.newChannel(input)
      val indices: ByteBuffer = FilamentDirectBuffers.readDirect(channel, Math.multiplyExact(indexCount, Short.SIZE_BYTES))
        .order(ByteOrder.LITTLE_ENDIAN)
      if (format == PACKED_FORMAT) {
        restoreIndexDeltas(indices)
      }
      require(stream.read() == -1)
      return FilamentEarthMesh(vertices, indices, vertexCount, indexCount, radius)
    }

    private fun readLegacyVertices(input: DataInputStream, vertices: ByteBuffer, vertexCount: Int) {
      for (vertex in 0 until vertexCount) {
        for (component in 0 until VERTEX_STRIDE_BYTES / Float.SIZE_BYTES) {
          vertices.putInt(Integer.reverseBytes(input.readInt()))
        }
        input.readInt() // The source mesh supplies a fourth normal component.
      }
      vertices.flip()
    }

    private fun readPackedVertices(input: DataInputStream, vertices: ByteBuffer, vertexCount: Int) {
      val planes: ByteArray = ByteArray(vertexCount * POSITION_BYTE_COUNT)
      // EM02 groups the bytes of each position axis and normal residual into planes.
      for (axis in 0 until AXIS_COUNT) {
        input.readFully(planes)
        for (vertex in 0 until vertexCount) {
          val low: Int = planes[vertex].toInt() and BYTE_MASK
          val middle: Int = planes[vertexCount + vertex].toInt() and BYTE_MASK
          val high: Int = planes[2 * vertexCount + vertex].toInt()
          vertices.putInt(vertex * VERTEX_STRIDE_BYTES + axis * Float.SIZE_BYTES, low or (middle shl 8) or (high shl 16))
        }
      }

      for (axis in 0 until AXIS_COUNT) {
        input.readFully(planes, 0, vertexCount * Short.SIZE_BYTES)
        for (vertex in 0 until vertexCount) {
          val offset: Int = vertex * VERTEX_STRIDE_BYTES + axis * Float.SIZE_BYTES
          val position: Int = vertices.getInt(offset)
          val residual: Int = (planes[vertex].toInt() and BYTE_MASK) or (planes[vertexCount + vertex].toInt() shl 8)
          // Each residual corrects an integer approximation of the unit normal.
          val predictedNormal: Int = Math.floorDiv(position * NORMAL_SCALE_NUMERATOR + NORMAL_SCALE_DENOMINATOR / 2, NORMAL_SCALE_DENOMINATOR)
          vertices.putFloat(offset, (position / MICRO_UNITS).toFloat())
          vertices.putFloat(offset + NORMAL_OFFSET_BYTES, ((predictedNormal + residual) / MICRO_UNITS).toFloat())
        }
      }
    }

    private fun restoreIndexDeltas(indices: ByteBuffer) {
      var previous: Int = 0
      for (offset in 0 until indices.limit() step Short.SIZE_BYTES) {
        previous = (previous + indices.getShort(offset)) and INDEX_MASK
        indices.putShort(offset, previous.toShort())
      }
    }

    private const val AXIS_COUNT: Int = 3
    private const val BYTE_MASK: Int = 0xFF
    private const val INDEX_MASK: Int = 0xFFFF
    private const val LEGACY_FORMAT: Int = 0x454D3031 // EM01
    private const val MICRO_UNITS: Double = 1_000_000.0
    private const val NORMAL_SCALE_DENOMINATOR: Int = 96
    private const val NORMAL_SCALE_NUMERATOR: Int = 73
    private const val PACKED_FORMAT: Int = 0x454D3032 // EM02
    private const val POSITION_BYTE_COUNT: Int = 3
  }
}

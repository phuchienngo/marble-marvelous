package com.phuchienngo.marblemarvelous.filament

import java.io.DataInputStream
import java.nio.ByteBuffer

internal object FilamentKtxTiles {
  const val TILE_BLOCKS: Int = 32

  fun readMetadata(input: DataInputStream, byteCount: Int): Boolean {
    var remaining: Int = byteCount
    var tiled = false
    while (remaining > 0) {
      val size: Int = Integer.reverseBytes(input.readInt())
      val padded: Long = (size.toLong() + 3L) and -4L
      require(size > 0 && padded <= remaining - Int.SIZE_BYTES) validMetadata@{
        return@validMetadata "Invalid KTX1 key/value entry size"
      }
      if (size == TILE_LAYOUT.size) {
        val entry: ByteArray = ByteArray(size)
        input.readFully(entry)
        tiled = tiled || entry.contentEquals(TILE_LAYOUT)
        input.skipNBytes(padded - size)
      } else {
        input.skipNBytes(padded)
      }
      remaining -= Int.SIZE_BYTES + padded.toInt()
    }
    return tiled
  }

  // Reorder ETC2 blocks directly into the GPU upload buffer. The temporary
  // buffer contains one tile even when the cubemap faces span several MiB.
  fun readLevel(input: DataInputStream, target: ByteBuffer, faceBlocks: Int) {
    val faceBytes: Int = faceBlocks * faceBlocks * ETC_BLOCK_BYTES
    val scratch: ByteArray = ByteArray(TILE_BLOCKS * TILE_BLOCKS * ETC_BLOCK_BYTES)
    for (face: Int in 0 until CUBEMAP_FACES) {
      readFace(input, target, face * faceBytes, faceBlocks, scratch)
    }
  }

  private fun readFace(
    input: DataInputStream,
    target: ByteBuffer,
    faceOffset: Int,
    faceBlocks: Int,
    scratch: ByteArray
  ) {
    val rowBytes: Int = faceBlocks * ETC_BLOCK_BYTES
    for (tileY: Int in 0 until faceBlocks step TILE_BLOCKS) {
      val height: Int = minOf(TILE_BLOCKS, faceBlocks - tileY)
      for (tileX: Int in 0 until faceBlocks step TILE_BLOCKS) {
        val tileRowBytes: Int = minOf(TILE_BLOCKS, faceBlocks - tileX) * ETC_BLOCK_BYTES
        input.readFully(scratch, 0, height * tileRowBytes)
        val tileOffset: Int = faceOffset + tileY * rowBytes + tileX * ETC_BLOCK_BYTES
        for (row: Int in 0 until height) {
          target.put(tileOffset + row * rowBytes, scratch, row * tileRowBytes, tileRowBytes)
        }
      }
    }
  }

  private val TILE_LAYOUT: ByteArray = "MarbleCubemapLayout\u0000tiles32\u0000".encodeToByteArray()
  private const val CUBEMAP_FACES: Int = 6
  private const val ETC_BLOCK_BYTES: Int = 8
}

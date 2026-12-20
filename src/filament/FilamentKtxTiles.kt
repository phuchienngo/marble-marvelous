package com.phuchienngo.marblemarvelous.filament

import java.io.DataInputStream
import java.nio.ByteBuffer

internal object FilamentKtxTiles {
  const val TILE_BLOCKS: Int = 32

  fun readMetadata(input: DataInputStream, byteCount: Int): Layout {
    var remaining: Int = byteCount
    var layout: Layout = Layout.LINEAR
    while (remaining > 0) {
      val size: Int = Integer.reverseBytes(input.readInt())
      val padded: Long = (size.toLong() + 3L) and -4L
      require(size > 0 && padded <= remaining - Int.SIZE_BYTES) validMetadata@{
        return@validMetadata "Invalid KTX1 key/value entry size"
      }
      if (size == ROW_TILES.size || size == COLUMN_TILES.size) {
        val entry: ByteArray = ByteArray(size)
        input.readFully(entry)
        layout = when {
          entry.contentEquals(ROW_TILES) -> Layout.ROWS
          entry.contentEquals(COLUMN_TILES) -> Layout.COLUMNS
          else -> layout
        }
        input.skipNBytes(padded - size)
      } else {
        input.skipNBytes(padded)
      }
      remaining -= Int.SIZE_BYTES + padded.toInt()
    }
    return layout
  }

  // Reorder ETC2 blocks directly into the GPU upload buffer. The temporary
  // buffer contains one tile even when the cubemap faces span several MiB.
  fun readLevel(input: DataInputStream, target: ByteBuffer, faceBlocks: Int, layout: Layout) {
    val faceBytes: Int = faceBlocks * faceBlocks * ETC_BLOCK_BYTES
    val scratch: ByteBuffer = ByteBuffer.allocate(TILE_BLOCKS * TILE_BLOCKS * ETC_BLOCK_BYTES).order(target.order())
    for (face: Int in 0 until CUBEMAP_FACES) {
      readFace(input, target, face * faceBytes, faceBlocks, layout, scratch)
    }
  }

  private fun readFace(
    input: DataInputStream,
    target: ByteBuffer,
    faceOffset: Int,
    faceBlocks: Int,
    layout: Layout,
    scratch: ByteBuffer
  ) {
    val rowBytes: Int = faceBlocks * ETC_BLOCK_BYTES
    for (tileY: Int in 0 until faceBlocks step TILE_BLOCKS) {
      val height: Int = minOf(TILE_BLOCKS, faceBlocks - tileY)
      for (tileX: Int in 0 until faceBlocks step TILE_BLOCKS) {
        val width: Int = minOf(TILE_BLOCKS, faceBlocks - tileX)
        val tileRowBytes: Int = width * ETC_BLOCK_BYTES
        input.readFully(scratch.array(), 0, height * tileRowBytes)
        val tileOffset: Int = faceOffset + tileY * rowBytes + tileX * ETC_BLOCK_BYTES
        if (layout == Layout.COLUMNS) {
          copyColumns(scratch, target, tileOffset, rowBytes, width, height)
        } else {
          copyRows(scratch.array(), target, tileOffset, rowBytes, tileRowBytes, height)
        }
      }
    }
  }

  private fun copyColumns(
    source: ByteBuffer,
    target: ByteBuffer,
    tileOffset: Int,
    rowBytes: Int,
    width: Int,
    height: Int
  ) {
    var sourceOffset = 0
    for (column: Int in 0 until width) {
      var targetOffset: Int = tileOffset + column * ETC_BLOCK_BYTES
      for (row: Int in 0 until height) {
        target.putLong(targetOffset, source.getLong(sourceOffset))
        targetOffset += rowBytes
        sourceOffset += ETC_BLOCK_BYTES
      }
    }
  }

  private fun copyRows(
    source: ByteArray,
    target: ByteBuffer,
    tileOffset: Int,
    rowBytes: Int,
    tileRowBytes: Int,
    height: Int
  ) {
    for (row: Int in 0 until height) {
      target.put(tileOffset + row * rowBytes, source, row * tileRowBytes, tileRowBytes)
    }
  }

  enum class Layout { LINEAR, ROWS, COLUMNS }

  private val ROW_TILES: ByteArray = "MarbleCubemapLayout\u0000tiles32\u0000".encodeToByteArray()
  private val COLUMN_TILES: ByteArray = "MarbleCubemapLayout\u0000tileColumns32\u0000".encodeToByteArray()
  private const val CUBEMAP_FACES: Int = 6
  private const val ETC_BLOCK_BYTES: Int = 8
}

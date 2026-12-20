package com.phuchienngo.marblemarvelous.filament

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel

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

  fun allocateTile(): ByteBuffer = ByteBuffer.allocateDirect(TILE_BLOCKS * TILE_BLOCKS * ETC_BLOCK_BYTES)

  // Reorder ETC2 blocks directly into the GPU upload buffer with one temporary tile.
  fun readFace(
    channel: ReadableByteChannel,
    target: ByteBuffer,
    faceBlocks: Int,
    layout: Layout,
    scratch: ByteBuffer
  ) {
    scratch.order(target.order())
    val rowBytes: Int = faceBlocks * ETC_BLOCK_BYTES
    for (tileY: Int in 0 until faceBlocks step TILE_BLOCKS) {
      val height: Int = minOf(TILE_BLOCKS, faceBlocks - tileY)
      for (tileX: Int in 0 until faceBlocks step TILE_BLOCKS) {
        val width: Int = minOf(TILE_BLOCKS, faceBlocks - tileX)
        val tileRowBytes: Int = width * ETC_BLOCK_BYTES
        scratch.clear().limit(height * tileRowBytes)
        FilamentDirectBuffers.readFully(channel, scratch)
        val tileOffset: Int = tileY * rowBytes + tileX * ETC_BLOCK_BYTES
        if (layout == Layout.COLUMNS) {
          copyColumns(scratch, target, tileOffset, rowBytes, width, height)
        } else {
          copyRows(scratch, target, tileOffset, rowBytes, tileRowBytes, height)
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
    source: ByteBuffer,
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
  private const val ETC_BLOCK_BYTES: Int = 8
}

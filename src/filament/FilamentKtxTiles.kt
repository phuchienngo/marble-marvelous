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
      if (size == ROW_TILES.size || size == COLUMN_TILES.size || size == ROWS_31_TILES.size) {
        val entry: ByteArray = ByteArray(size)
        input.readFully(entry)
        layout = when {
          entry.contentEquals(ROW_TILES) -> Layout.ROWS
          entry.contentEquals(COLUMN_TILES) -> Layout.COLUMNS
          entry.contentEquals(ROWS_31_TILES) -> Layout.ROWS_31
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

  fun rowBytes(faceBlocks: Int): Int = faceBlocks * ETC_BLOCK_BYTES

  fun rowsPerUpload(faceBlocks: Int, layout: Layout): Int =
    maxOf(1, UPLOAD_BYTES / (rowBytes(faceBlocks) * layout.tileBlocks)) * layout.tileBlocks

  fun squareRegionBlocks(faceBlocks: Int, layout: Layout): Int {
    val regionBlocks: Int = 4 * layout.tileBlocks
    return if (layout != Layout.LINEAR && faceBlocks % regionBlocks == 0) {
      regionBlocks
    } else {
      faceBlocks
    }
  }

  // The source visits tiles left to right, even when their destinations are separate upload regions.
  fun readRegionRow(
    channel: ReadableByteChannel,
    faceBlocks: Int,
    regionBlocks: Int,
    rows: Int,
    layout: Layout,
    scratch: ByteBuffer,
    targetAt: (Int) -> ByteBuffer
  ) {
    val tileBlocks: Int = layout.tileBlocks
    if (layout == Layout.LINEAR || faceBlocks <= tileBlocks) {
      FilamentDirectBuffers.readFully(channel, targetAt(0))
      return
    }
    val regionRowBytes: Int = rowBytes(regionBlocks)
    for (tileY: Int in 0 until rows step tileBlocks) {
      val height: Int = minOf(tileBlocks, rows - tileY)
      for (tileX: Int in 0 until faceBlocks step tileBlocks) {
        val width: Int = minOf(tileBlocks, faceBlocks - tileX)
        val tileRowBytes: Int = width * ETC_BLOCK_BYTES
        val target: ByteBuffer = targetAt(tileX / regionBlocks)
        scratch.clear().limit(height * tileRowBytes)
        scratch.order(target.order())
        FilamentDirectBuffers.readFully(channel, scratch)
        val tileOffset: Int = tileY * regionRowBytes + rowBytes(tileX % regionBlocks)
        if (layout == Layout.COLUMNS) {
          copyColumns(scratch, target, tileOffset, regionRowBytes, width, height)
        } else {
          copyRows(scratch, target, tileOffset, regionRowBytes, tileRowBytes, height)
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

  enum class Layout(val tileBlocks: Int) {
    LINEAR(TILE_BLOCKS),
    ROWS(TILE_BLOCKS),
    COLUMNS(TILE_BLOCKS),
    ROWS_31(31)
  }

  private val ROW_TILES: ByteArray = "MarbleCubemapLayout\u0000tiles32\u0000".encodeToByteArray()
  private val COLUMN_TILES: ByteArray = "MarbleCubemapLayout\u0000tileColumns32\u0000".encodeToByteArray()
  private val ROWS_31_TILES: ByteArray = "MarbleCubemapLayout\u0000squareRows31\u0000".encodeToByteArray()
  private const val ETC_BLOCK_BYTES: Int = 8
  private const val UPLOAD_BYTES: Int = 256 * 1024
}

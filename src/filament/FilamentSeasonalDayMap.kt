package com.phuchienngo.marblemarvelous.filament

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Objects

/** Reassembles one seasonal KTX stream from blocks shared by the three day maps. */
internal class FilamentSeasonalDayMap private constructor(
  private val plan: DataInputStream,
  private val openAsset: (String) -> InputStream,
  private val seasonMask: Int,
  private val blockBytes: Int,
  private var remaining: Int
) : InputStream() {
  private val sources: Array<DataInputStream?> = arrayOfNulls(8)
  private val singleByte: ByteArray = ByteArray(1)
  private var active: DataInputStream? = null
  private var runBytes: Int = 0
  private var closed: Boolean = false
  private var endVerified: Boolean = false

  override fun read(): Int {
    if (read(singleByte, 0, 1) < 0) {
      return -1
    }
    return singleByte[0].toInt() and 0xFF
  }

  override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
    Objects.checkFromIndexSize(offset, count, bytes.size)
    if (closed) {
      throw IOException("Seasonal texture stream is closed")
    }
    if (count == 0) {
      return 0
    }
    if (remaining == 0) {
      verifyEnd()
      return -1
    }
    val length: Int = minOf(count, remaining)
    var copied = 0
    while (copied < length) {
      if (runBytes == 0) {
        nextRun()
      }
      val amount: Int = minOf(length - copied, runBytes)
      requireNotNull(active).readFully(bytes, offset + copied, amount)
      copied += amount
      runBytes -= amount
      remaining -= amount
    }
    return length
  }

  private fun nextRun() {
    // Three high bits name the seasons sharing this run. Five low bits encode its block count minus one.
    val token: Int = plan.readUnsignedByte()
    val sharedMask: Int = token ushr RUN_LENGTH_BITS
    val blocks: Int = (token and RUN_LENGTH_MASK) + 1
    val remainingBlocks: Int = (remaining - 1) / blockBytes + 1
    if (Integer.bitCount(sharedMask) == 1 || blocks > remainingBlocks) {
      throw IOException("Invalid seasonal texture block run")
    }
    val sourceMask: Int = if (sharedMask and seasonMask == 0) {
      seasonMask
    } else {
      sharedMask
    }
    val source: DataInputStream = sources[sourceMask] ?: DataInputStream(openAsset(textureAsset(sourceMask)).buffered())
    sources[sourceMask] = source
    active = source
    runBytes = minOf(remaining, blocks * blockBytes)
  }

  private fun verifyEnd() {
    if (endVerified) {
      return
    }
    for (stream: DataInputStream in sources.filterNotNull() + plan) {
      if (stream.read() != -1) {
        throw IOException("Unexpected data after the seasonal texture")
      }
    }
    endVerified = true
  }

  override fun close() {
    if (closed) {
      return
    }
    closed = true
    var failure: IOException? = null
    for (stream: DataInputStream in sources.filterNotNull() + plan) {
      try {
        stream.close()
      } catch (error: IOException) {
        val previous: IOException? = failure
        if (previous == null) {
          failure = error
        } else {
          previous.addSuppressed(error)
        }
      }
    }
    if (failure != null) {
      throw failure
    }
  }

  companion object {
    const val DIRECTORY: String = "earth/day-map-pack"
    private const val PACK_MAGIC: Int = 0x53444D31 // SDM1
    private const val PLAN_FILE: String = "plan.xz"
    private const val RUN_LENGTH_BITS: Int = 5
    private const val RUN_LENGTH_MASK: Int = (1 shl RUN_LENGTH_BITS) - 1
    private const val MAX_BLOCK_BYTES: Int = 1024
    private const val ETC2_BLOCK_BYTES: Int = 8

    fun isAvailable(files: Array<out String>): Boolean {
      if (PLAN_FILE !in files) {
        return false
      }
      for (mask in 1..7) {
        if ("texture-$mask.xz" !in files) {
          return false
        }
      }
      return true
    }

    fun open(seasonMask: Int, openAsset: (String) -> InputStream): FilamentSeasonalDayMap {
      require(seasonMask in 1..4 && Integer.bitCount(seasonMask) == 1)
      val cleanup: FailureCleanupStack = FailureCleanupStack()
      val plan: DataInputStream = DataInputStream(openAsset("$DIRECTORY/$PLAN_FILE").buffered())
      cleanup.own(plan, DataInputStream::close)
      try {
        val magic: Int = plan.readInt()
        val bytes: Int = plan.readInt()
        val blockBytes: Int = plan.readInt()
        if (magic != PACK_MAGIC || bytes <= 0 || blockBytes !in ETC2_BLOCK_BYTES..MAX_BLOCK_BYTES ||
          blockBytes % ETC2_BLOCK_BYTES != 0
        ) {
          throw IOException("Invalid seasonal texture pack header")
        }
        val stream: FilamentSeasonalDayMap = FilamentSeasonalDayMap(plan, openAsset, seasonMask, blockBytes, bytes)
        cleanup.dismiss()
        return stream
      } catch (failure: Throwable) {
        cleanup.cleanUpFailure(failure)
        throw failure
      }
    }

    private fun textureAsset(mask: Int): String = "$DIRECTORY/texture-$mask.xz"
  }
}

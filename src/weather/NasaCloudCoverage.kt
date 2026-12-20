package com.phuchienngo.marblemarvelous.weather

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Stores seven bits per observation. Zero denotes a missing observation. */
internal class NasaCloudCoverage(val size: Int, private val storage: ByteBuffer) {
  private val lastWindow: Int = storage.limit() - Short.SIZE_BYTES

  init {
    require(storage.remaining() == storageBytes(size))
    storage.order(ByteOrder.LITTLE_ENDIAN)
  }

  operator fun get(index: Int): Byte {
    val bit: Int = index * SAMPLE_BITS
    val offset: Int = minOf(bit / Byte.SIZE_BITS, lastWindow)
    val shift: Int = bit - offset * Byte.SIZE_BITS
    return ((storage.getShort(offset).toInt() ushr shift) and SAMPLE_MASK).toByte()
  }

  operator fun set(index: Int, value: Byte) {
    val bit: Int = index * SAMPLE_BITS
    val offset: Int = minOf(bit / Byte.SIZE_BITS, lastWindow)
    val shift: Int = bit - offset * Byte.SIZE_BITS
    val mask: Int = SAMPLE_MASK shl shift
    val window: Int = (storage.getShort(offset).toInt() and mask.inv()) or (value.toInt() shl shift)
    storage.putShort(offset, window.toShort())
  }

  fun clear() {
    val lastWord: Int = storage.limit() - Long.SIZE_BYTES
    for (offset: Int in 0 until lastWord step Long.SIZE_BYTES) {
      storage.putLong(offset, 0L)
    }
    storage.putLong(lastWord, 0L)
  }

  companion object {
    private const val SAMPLE_BITS: Int = 7
    private const val SAMPLE_MASK: Int = (1 shl SAMPLE_BITS) - 1

    fun storageBytes(size: Int): Int = maxOf(Long.SIZE_BYTES, (size * SAMPLE_BITS + Byte.SIZE_BITS - 1) / Byte.SIZE_BITS)
  }
}

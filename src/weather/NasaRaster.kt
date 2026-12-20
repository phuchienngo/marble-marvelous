package com.phuchienngo.marblemarvelous.weather

import android.os.SharedMemory
import com.phuchienngo.marblemarvelous.utils.SharedBuffers
import java.nio.ByteBuffer

/** Releases the observation grid once the weather cache has been written. */
internal class NasaRaster(length: Int) : AutoCloseable {
  private var mapping: ByteBuffer? = SharedBuffers.map("Marble NASA observations", length)
  val bytes: ByteBuffer = mapping ?: ByteBuffer.allocate(length)

  override fun close() {
    val mapped: ByteBuffer = mapping ?: return
    mapping = null
    SharedMemory.unmap(mapped)
  }
}

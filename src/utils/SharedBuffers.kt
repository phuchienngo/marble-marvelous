package com.phuchienngo.marblemarvelous.utils

import android.os.SharedMemory
import android.system.ErrnoException
import java.nio.ByteBuffer

internal object SharedBuffers {
  fun map(name: String, length: Int): ByteBuffer? {
    return try {
      SharedMemory.create(name, length).use memory@{ memory: SharedMemory ->
        return@memory memory.mapReadWrite()
      }
    } catch (_: ErrnoException) {
      null
    }
  }
}

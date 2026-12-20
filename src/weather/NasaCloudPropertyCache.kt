package com.phuchienngo.marblemarvelous.weather

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.time.LocalDate
import java.util.Arrays
import java.util.Objects
import java.util.zip.GZIPInputStream

/** Stores projected height and optical thickness as independently compressed planes. */
internal object NasaCloudPropertyCache {
  private class Header(val date: ByteArray, val heightBytes: Int, val thicknessBytes: Int) {
    val singleProduct: NasaCloudProperties.Product?
      get() = when {
        heightBytes == 0 -> NasaCloudProperties.Product.OPTICAL_THICKNESS
        thicknessBytes == 0 -> NasaCloudProperties.Product.HEIGHT
        else -> null
      }
  }

  private const val DATE_BYTES: Int = 10
  private const val MAGIC_BYTES: Int = 4
  private const val HEADER_BYTES: Int = MAGIC_BYTES + DATE_BYTES + 2 * Int.SIZE_BYTES
  private const val GZIP_BUFFER_BYTES: Int = 8192
  val MAGIC: ByteArray = byteArrayOf('N'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 3)

  fun start(temporary: File, date: LocalDate) {
    DataOutputStream(FileOutputStream(temporary)).use header@{ output: DataOutputStream ->
      output.write(MAGIC)
      output.write(date.toString().toByteArray(Charsets.US_ASCII))
      output.writeInt(0)
      output.writeInt(0)
      return@header
    }
  }

  fun finish(temporary: File, heightBytes: Int, thicknessBytes: Int) {
    RandomAccessFile(temporary, "rw").use header@{ output: RandomAccessFile ->
      output.seek((MAGIC_BYTES + DATE_BYTES).toLong())
      output.writeInt(heightBytes)
      output.writeInt(thicknessBytes)
      output.fd.sync()
      return@header
    }
  }

  fun openPackedPayload(
    file: FileChannel,
    input: DataInputStream,
    singleProduct: NasaCloudProperties.Product?
  ): InputStream {
    val header: Header = readHeader(file, input)
    val planes: InputStream = when {
      singleProduct == null -> PackedPlanes(file, header.heightBytes, header.thicknessBytes)
      singleProduct != header.singleProduct -> throw IOException("Unexpected NASA cloud property plane")
      else -> requireNotNull(openPlane(file, HEADER_BYTES.toLong(), header.heightBytes + header.thicknessBytes))
    }
    return SequenceInputStream(ByteArrayInputStream(header.date), planes)
  }

  fun readSingleProduct(stream: FileInputStream): NasaCloudProperties.Product? {
    return try {
      stream.channel.position(0L)
      val input: DataInputStream = DataInputStream(stream)
      if (!input.readNBytes(MAGIC_BYTES).contentEquals(MAGIC)) {
        return null
      }
      readHeader(stream.channel, input).singleProduct
    } catch (_: IOException) {
      null
    }
  }

  private fun readHeader(file: FileChannel, input: DataInputStream): Header {
    val date: ByteArray = ByteArray(DATE_BYTES)
    input.readFully(date)
    val heightBytes: Int = input.readInt()
    val thicknessBytes: Int = input.readInt()
    val storedBytes: Long = heightBytes.toLong() + thicknessBytes
    if (heightBytes < 0 || thicknessBytes < 0 || storedBytes <= 0 || HEADER_BYTES + storedBytes != file.size()) {
      throw IOException("Invalid NASA cloud property plane lengths")
    }
    return Header(date, heightBytes, thicknessBytes)
  }

  // The regular cache reader consumes alternating latitude-projected groups of heights and thickness.
  private class PackedPlanes(file: FileChannel, heightBytes: Int, thicknessBytes: Int) : InputStream() {
    private val height: Lazy<DataInputStream?> = lazy(LazyThreadSafetyMode.NONE) heightPlane@{
      return@heightPlane openPlane(file, HEADER_BYTES.toLong(), heightBytes)
    }
    private val thickness: Lazy<DataInputStream?> = lazy(LazyThreadSafetyMode.NONE) thicknessPlane@{
      return@thicknessPlane openPlane(file, HEADER_BYTES.toLong() + heightBytes, thicknessBytes)
    }
    private val singleByte: ByteArray = ByteArray(1)
    private var remaining: Int = NasaCloudProperties.PACKED_BYTES
    private var groupRemaining: Int = NasaCloudProperties.PLANE_BYTES
    private var readingHeight: Boolean = true
    private var endVerified: Boolean = false

    override fun read(): Int {
      if (read(singleByte, 0, 1) < 0) {
        return -1
      }
      return singleByte[0].toInt() and 0xFF
    }

    override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
      Objects.checkFromIndexSize(offset, count, bytes.size)
      if (count == 0) {
        return 0
      }
      if (remaining == 0) {
        verifyEnd()
        return -1
      }
      val length: Int = minOf(remaining, count)
      var copied = 0
      while (copied < length) {
        val amount: Int = minOf(length - copied, groupRemaining)
        readGroup(bytes, offset + copied, amount)
        copied += amount
        remaining -= amount
        groupRemaining -= amount
        if (groupRemaining == 0) {
          readingHeight = !readingHeight
          groupRemaining = NasaCloudProperties.PLANE_BYTES
        }
      }
      return length
    }

    private fun readGroup(bytes: ByteArray, offset: Int, count: Int) {
      val plane: DataInputStream? = if (readingHeight) {
        height.value
      } else {
        thickness.value
      }
      if (plane == null) {
        Arrays.fill(bytes, offset, offset + count, 0.toByte())
      } else {
        plane.readFully(bytes, offset, count)
      }
    }

    private fun verifyEnd() {
      if (endVerified) {
        return
      }
      if ((height.value?.read() ?: -1) != -1 || (thickness.value?.read() ?: -1) != -1) {
        throw IOException("Unexpected data after a NASA cloud property plane")
      }
      endVerified = true
    }

    override fun close() {
      try {
        if (height.isInitialized()) {
          height.value?.close()
        }
      } finally {
        if (thickness.isInitialized()) {
          thickness.value?.close()
        }
      }
    }
  }

  private fun openPlane(file: FileChannel, offset: Long, length: Int): DataInputStream? {
    if (length == 0) {
      return null
    }
    return DataInputStream(GZIPInputStream(PlaneSlice(file, offset, length), GZIP_BUFFER_BYTES))
  }

  // Positioned reads keep both compressed members on the same file even across an atomic cache replacement.
  private class PlaneSlice(private val file: FileChannel, private var position: Long, private var remaining: Int) : InputStream() {
    private val singleByte: ByteArray = ByteArray(1)

    override fun read(): Int {
      if (read(singleByte, 0, 1) < 0) {
        return -1
      }
      return singleByte[0].toInt() and 0xFF
    }

    override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
      Objects.checkFromIndexSize(offset, count, bytes.size)
      if (count == 0) {
        return 0
      }
      if (remaining == 0) {
        return -1
      }
      val read: Int = file.read(ByteBuffer.wrap(bytes, offset, minOf(remaining, count)), position)
      if (read <= 0) {
        throw EOFException("Incomplete NASA cloud property plane")
      }
      position += read
      remaining -= read
      return read
    }

    override fun available(): Int = remaining
  }
}

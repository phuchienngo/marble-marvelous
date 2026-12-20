package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Engine
import com.google.android.filament.Texture
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel

internal object FilamentKtxCubeTextureArrayLoader {
  fun createTexture(
    engine: Engine,
    input: InputStream
  ): Texture {
    val stream: DataInputStream = DataInputStream(input)
    val header: ByteArray = ByteArray(HEADER_BYTES)
    stream.readFully(header)
    val reader: ByteBuffer = ByteBuffer
      .wrap(header)
      .order(ByteOrder.LITTLE_ENDIAN)
    validateIdentifier(reader)

    reader.position(HEADER_FIELDS_OFFSET)
    val endianness: Int = reader.int
    require(endianness == LITTLE_ENDIAN_MARKER) ktxHeader@{
      return@ktxHeader "Only little-endian KTX1 files are supported"
    }
    val glType: Int = reader.int
    reader.int
    val glFormat: Int = reader.int
    val glInternalFormat: Int = reader.int
    reader.int
    val pixelWidth: Int = reader.int
    val pixelHeight: Int = reader.int
    val pixelDepth: Int = reader.int
    val arrayElements: Int = reader.int
    val faceCount: Int = reader.int
    val mipLevelCount: Int = reader.int
    val keyValueBytes: Int = reader.int

    require(glType == COMPRESSED_GL_TYPE && glFormat == COMPRESSED_GL_FORMAT) ktxHeader@{
      return@ktxHeader "Only compressed KTX1 cubemaps are supported"
    }
    require(pixelDepth == 0 && arrayElements == 0 && faceCount == CUBEMAP_FACE_COUNT) ktxHeader@{
      return@ktxHeader "KTX1 texture must be a cubemap"
    }
    require(pixelWidth == pixelHeight && pixelWidth > 0) ktxHeader@{
      return@ktxHeader "KTX1 cubemap faces must be square"
    }
    require(mipLevelCount in 1..FilamentEarthTextures.mipLevelCount(pixelWidth)) ktxHeader@{
      return@ktxHeader "Invalid KTX1 cubemap mip count"
    }
    require(keyValueBytes >= 0 && keyValueBytes % METADATA_ALIGNMENT == 0) ktxHeader@{
      return@ktxHeader "Invalid KTX1 metadata length"
    }
    val layout: FilamentKtxTiles.Layout = FilamentKtxTiles.readMetadata(stream, keyValueBytes)

    val format: Texture.InternalFormat = internalFormat(glInternalFormat)
    val compressedFormat: Texture.CompressedFormat = compressedFormat(glInternalFormat)
    require(Texture.isTextureFormatSupported(engine, format)) ktxHeader@{
      return@ktxHeader "KTX1 compressed texture format $format is not supported by ${engine.backend}"
    }

    val texture: Texture =
      Texture
        .Builder()
        .sampler(TEXTURE_TARGET)
        .usage(Texture.Usage.UPLOADABLE or Texture.Usage.SAMPLEABLE)
        .format(format)
        .width(pixelWidth)
        .height(pixelHeight)
        .levels(mipLevelCount)
        .build(engine)

    val cleanup: FailureCleanupStack = FailureCleanupStack()
    cleanup.own(texture, engine::destroyTexture)
    try {
      val channel: ReadableByteChannel = input as? ReadableByteChannel ?: Channels.newChannel(input)
      uploadLevels(stream, channel, texture, engine, mipLevelCount, compressedFormat, layout)
      require(stream.read() == -1) ktxData@{
        return@ktxData "Unexpected data after the last KTX1 mip"
      }
      engine.flush()
      cleanup.dismiss()
      return texture
    } catch (failure: Throwable) {
      cleanup.cleanUpFailure(failure)
      throw failure
    }
  }

  private fun uploadLevels(
    stream: DataInputStream,
    channel: ReadableByteChannel,
    texture: Texture,
    engine: Engine,
    mipLevelCount: Int,
    compressedFormat: Texture.CompressedFormat,
    layout: FilamentKtxTiles.Layout
  ) {
    val tile: ByteBuffer = FilamentKtxTiles.allocateTile()
    for (level: Int in 0 until mipLevelCount) {
      val faceSize: Int = texture.getWidth(level)
      val blocksPerSide: Int = ((faceSize.toLong() + ETC_BLOCK_WIDTH - 1) / ETC_BLOCK_WIDTH).toInt()
      val faceBytes: Int = Integer.reverseBytes(stream.readInt())
      require(faceBytes.toLong() == blocksPerSide.toLong() * blocksPerSide * ETC_BLOCK_BYTES) ktxLevel@{
        return@ktxLevel "Invalid KTX1 face size at mip $level"
      }
      for (face: Int in 0 until CUBEMAP_FACE_COUNT) {
        FilamentUploadBuffers.fillAndUpload(faceBytes, fill = fillFace@{ buffer: ByteBuffer ->
          if (layout != FilamentKtxTiles.Layout.LINEAR && blocksPerSide > FilamentKtxTiles.TILE_BLOCKS) {
            FilamentKtxTiles.readFace(channel, buffer, blocksPerSide, layout, tile)
          } else {
            FilamentDirectBuffers.readFully(channel, buffer)
          }
          return@fillFace
        }) upload@{ buffer: ByteBuffer, release: Runnable ->
          val descriptor: Texture.PixelBufferDescriptor = Texture.PixelBufferDescriptor(buffer, compressedFormat, faceBytes)
          descriptor.setCallback(FilamentUploadBuffers.releaseExecutor, release)
          // A cubemap face is one layer for both Filament backends.
          texture.setImage(engine, level, 0, 0, face, faceSize, faceSize, 1, descriptor)
          return@upload
        }
        if (faceBytes >= EARLY_SUBMIT_BYTES) {
          // Let the driver copy this face while the stream decodes the next one.
          engine.flush()
        }
      }
    }
  }

  private fun validateIdentifier(reader: ByteBuffer) {
    for (index in KTX_IDENTIFIER.indices) {
      require(reader.get(index) == KTX_IDENTIFIER[index]) ktxHeader@{
        return@ktxHeader "Invalid KTX1 identifier"
      }
    }
  }

  private fun internalFormat(glInternalFormat: Int): Texture.InternalFormat {
    return when {
      glInternalFormat == GL_COMPRESSED_RGB8_ETC2 -> Texture.InternalFormat.ETC2_RGB8
      glInternalFormat == GL_COMPRESSED_SRGB8_ETC2 -> Texture.InternalFormat.ETC2_SRGB8
      else -> error("Unsupported KTX1 compressed internal format: $glInternalFormat")
    }
  }

  private fun compressedFormat(glInternalFormat: Int): Texture.CompressedFormat {
    return when {
      glInternalFormat == GL_COMPRESSED_RGB8_ETC2 -> Texture.CompressedFormat.ETC2_RGB8
      glInternalFormat == GL_COMPRESSED_SRGB8_ETC2 -> Texture.CompressedFormat.ETC2_SRGB8
      else -> error("Unsupported KTX1 compressed format: $glInternalFormat")
    }
  }

  private val KTX_IDENTIFIER: ByteArray =
    byteArrayOf(
      0xAB.toByte(),
      0x4B,
      0x54,
      0x58,
      0x20,
      0x31,
      0x31,
      0xBB.toByte(),
      0x0D,
      0x0A,
      0x1A,
      0x0A
    )
  private const val COMPRESSED_GL_FORMAT: Int = 0
  private const val COMPRESSED_GL_TYPE: Int = 0
  private const val CUBEMAP_FACE_COUNT: Int = 6
  private const val EARLY_SUBMIT_BYTES: Int = 256 * 1024
  private const val ETC_BLOCK_WIDTH: Int = 4
  private const val ETC_BLOCK_BYTES: Int = 8
  private const val GL_COMPRESSED_RGB8_ETC2: Int = 0x9274
  private const val GL_COMPRESSED_SRGB8_ETC2: Int = 0x9275
  private const val HEADER_BYTES: Int = 64
  private const val HEADER_FIELDS_OFFSET: Int = 12
  private const val LITTLE_ENDIAN_MARKER: Int = 0x04030201
  private const val METADATA_ALIGNMENT: Int = 4
  internal val TEXTURE_TARGET: Texture.Sampler = Texture.Sampler.SAMPLER_CUBEMAP
}

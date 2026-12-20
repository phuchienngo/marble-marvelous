package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.phuchienngo.marblemarvelous.filament.FilamentEarthTextures.Companion.readCloudFacesBuffer
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import com.phuchienngo.marblemarvelous.weather.NasaCloudProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.util.Calendar
import java.util.zip.CRC32

internal class FilamentEarthTextures private constructor(
  private val usesAstronomyTextures: Boolean,
  private val dayMap: Texture,
  private val nightMap: Texture,
  private var cloudMaskMap: Texture,
  private val cloudDetailMap: Texture,
  private val surfaceSampler: TextureSampler,
  private val cloudMaskSampler: TextureSampler,
  private val cloudDetailSampler: TextureSampler
) {
  private var cloudPropertiesMap: Texture? = null
  private var weatherSignature: WeatherSignature? = null

  fun bind(materialInstance: MaterialInstance) {
    bindStyle(materialInstance)
    bindWeather(materialInstance, cloudMaskMap, cloudPropertiesMap)
    materialInstance.setParameter(FilamentEarthMaterial.DAY_MAP, dayMap, surfaceSampler)
    materialInstance.setParameter(FilamentEarthMaterial.NIGHT_MAP, nightMap, surfaceSampler)
  }

  fun bindCloudShell(materialInstance: MaterialInstance) {
    bindWeather(materialInstance, cloudMaskMap, cloudPropertiesMap)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_DETAIL_MAP,
      cloudDetailMap,
      cloudDetailSampler
    )
  }

  fun destroy(engine: Engine) {
    cloudPropertiesMap?.let { texture: Texture -> engine.destroyTexture(texture) }
    engine.destroyTexture(dayMap)
    engine.destroyTexture(nightMap)
    if (cloudMaskMap !== cloudDetailMap) {
      engine.destroyTexture(cloudMaskMap)
    }
    engine.destroyTexture(cloudDetailMap)
  }

  /**
   * Swaps in the latest cached NASA cloud faces. The blocking file read
   * runs off the main thread (see [readCloudFacesBuffer]); the Filament texture
   * is then built back on the caller's (render) thread. Returns false when no
   * cached faces are available yet, leaving the current mask untouched.
   */
  suspend fun reloadCloudMask(
    context: Context,
    engine: Engine,
    surfaceMaterialInstance: MaterialInstance,
    cloudMaterialInstance: MaterialInstance
  ): Boolean {
    if (usesAstronomyTextures) {
      return false
    }
    val cachedFaces: CachedFaces = readCloudFacesBuffer(context, weatherSignature) ?: return false
    val previousCloudMaskMap: Texture = cloudMaskMap
    val previousProperties: Texture? = cloudPropertiesMap
    val newCloudMaskMap: Texture = if (cachedFaces.maskMipBuffers != null) {
      buildCloudTexture(engine, cachedFaces.maskMipBuffers, CloudTextureLayout.COVERAGE)
    } else {
      previousCloudMaskMap
    }
    var newProperties: Texture? = null

    try {
      newProperties = cachedFaces.propertyMipBuffers?.let { buffers: List<ByteBuffer> ->
        buildCloudTexture(engine, buffers, CloudTextureLayout.PROPERTIES)
      }
      bindWeather(surfaceMaterialInstance, newCloudMaskMap, newProperties)
      bindWeather(cloudMaterialInstance, newCloudMaskMap, newProperties)
    } catch (throwable: Throwable) {
      try {
        bindWeather(surfaceMaterialInstance, previousCloudMaskMap, previousProperties)
        bindWeather(cloudMaterialInstance, previousCloudMaskMap, previousProperties)
      } catch (restoreFailure: Throwable) {
        throwable.addSuppressed(restoreFailure)
      }
      if (newCloudMaskMap !== previousCloudMaskMap) {
        engine.destroyTexture(newCloudMaskMap)
      }
      newProperties?.let { texture: Texture -> engine.destroyTexture(texture) }
      throw throwable
    }
    cloudMaskMap = newCloudMaskMap
    cloudPropertiesMap = newProperties
    weatherSignature = cachedFaces.signature

    if (previousCloudMaskMap !== newCloudMaskMap && previousCloudMaskMap !== cloudDetailMap) {
      engine.destroyTexture(previousCloudMaskMap)
    }
    previousProperties?.let { texture: Texture -> engine.destroyTexture(texture) }
    if (newProperties != null) {
      Log.i(TAG, "Bound satellite cloud height and optical thickness texture")
    }
    return true
  }

  private fun bindStyle(materialInstance: MaterialInstance) {
    materialInstance.setParameter(FilamentEarthMaterial.ASTRONOMY, usesAstronomyTextures)
  }

  private fun bindWeather(
    materialInstance: MaterialInstance,
    mask: Texture,
    properties: Texture?
  ) {
    // Until a cache is uploaded the mask and detail share one bundled texture.
    // Bind the flag with the texture so a failed swap also restores both.
    materialInstance.setParameter(FilamentEarthMaterial.HAS_WEATHER, mask !== cloudDetailMap)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_MASK_MAP,
      mask,
      cloudMaskSampler
    )
    materialInstance.setParameter(FilamentEarthMaterial.HAS_CLOUD_PROPERTIES, properties != null)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_PROPERTIES_MAP,
      properties ?: cloudDetailMap,
      cloudMaskSampler
    )
  }

  companion object {
    private const val TAG: String = "FilamentEarthTextures"
    internal val SURFACE_MIN_FILTER: TextureSampler.MinFilter =
      TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR
    internal const val SURFACE_ANISOTROPY: Float = 4.0f

    // Only Seasonal replaces its initial cloud texture with the NASA cache.
    fun create(context: Context, engine: Engine, style: EarthStyle): FilamentEarthTextures {
      FilamentRuntime.initialize()
      val month: Int = Calendar.getInstance().get(Calendar.MONTH) + 1
      val cleanup: FailureCleanupStack = FailureCleanupStack()
      val astronomyFiles: Set<String> = context.assets.list("astronomy").orEmpty().toSet()
      val usesAstronomyTextures: Boolean = style.usesAstronomyTextures && hasAstronomySet(astronomyFiles)
      fun load(path: String): Texture {
        val texture: Texture = loadKtxTexture(context, engine, path)
        cleanup.register release@{
          engine.destroyTexture(texture)
          return@release
        }
        return texture
      }
      try {
        val dayMap: Texture = load(
          if (usesAstronomyTextures) "astronomy/day.ktx" else FilamentEarthAssetPaths.dayMapForMonth(month)
        )
        val nightMap: Texture = load(
          if (usesAstronomyTextures) "astronomy/night.ktx" else FilamentEarthAssetPaths.NIGHT_MAP
        )
        // Use the detailed texture in all wallpapers, even before MODIS arrives.
        val cloudDetailMap: Texture = load(cloudDetailAsset(astronomyFiles))
        val textures: FilamentEarthTextures = FilamentEarthTextures(
          usesAstronomyTextures = usesAstronomyTextures,
          dayMap = dayMap,
          nightMap = nightMap,
          cloudMaskMap = cloudDetailMap,
          cloudDetailMap = cloudDetailMap,
          surfaceSampler = createSampler(),
          cloudMaskSampler = createSampler(),
          cloudDetailSampler = createSampler()
        )
        cleanup.dismiss()
        return textures
      } catch (failure: Throwable) {
        cleanup.cleanUpFailure(failure)
        throw failure
      }
    }

    internal fun hasAstronomySet(files: Set<String>): Boolean =
      files.containsAll(setOf("day.ktx", "night.ktx", "clouds.ktx"))

    internal fun cloudDetailAsset(astronomyFiles: Set<String>): String =
      if ("clouds.ktx" in astronomyFiles) {
        "astronomy/clouds.ktx"
      } else {
        FilamentEarthAssetPaths.CLOUD_DETAIL_MAP
      }

    private fun createSampler(): TextureSampler {
      val sampler: TextureSampler =
        TextureSampler(
          SURFACE_MIN_FILTER,
          TextureSampler.MagFilter.LINEAR,
          TextureSampler.WrapMode.CLAMP_TO_EDGE
        )
      sampler.setAnisotropy(SURFACE_ANISOTROPY)
      return sampler
    }

    private fun loadKtxTexture(
      context: Context,
      engine: Engine,
      assetPath: String
    ): Texture {
      val uploadBuffer: ByteBuffer = FilamentDirectBuffers.fromAsset(context, assetPath)
      return FilamentKtxCubeTextureArrayLoader.createTexture(engine, uploadBuffer)
    }

    /**
     * Reads the six cached faces, computes their content checksum, and builds
     * the complete direct-buffer mip chain, or returns null if any face is
     * missing. All CPU and file work runs in one IO context.
     */
    private suspend fun readCloudFacesBuffer(
      context: Context,
      previousSignature: WeatherSignature?
    ): CachedFaces? = withContext(Dispatchers.IO) {
      if (!NasaClouds.cacheFile(context.cacheDir).isFile) {
        return@withContext null
      }
      val baseLevelBuffer: ByteBuffer =
        ByteBuffer
          .allocateDirect(NasaClouds.CACHE_FACE_BYTES)
          .order(ByteOrder.nativeOrder())
      val date: LocalDate = NasaClouds.readCache(NasaClouds.cacheFile(context.cacheDir), baseLevelBuffer)
        ?: return@withContext null
      baseLevelBuffer.flip()
      val propertyFile = NasaCloudProperties.cacheFile(context.cacheDir)
      val properties: ByteBuffer? = if (propertyFile.isFile) {
        val buffer: ByteBuffer = ByteBuffer.allocateDirect(NasaCloudProperties.FACE_BYTES)
        if (NasaClouds.readCache(propertyFile, buffer, expectedDate = date) == date) {
          buffer.flip()
          buffer
        } else {
          null
        }
      } else {
        null
      }
      val signature = WeatherSignature(checksumOf(baseLevelBuffer), properties?.let(::checksumOf))
      if (signature == previousSignature) {
        return@withContext null
      }
      return@withContext CachedFaces(
        maskMipBuffers = if (signature.coverage != previousSignature?.coverage) {
          createCloudMipBuffers(baseLevelBuffer, CloudTextureLayout.COVERAGE)
        } else {
          null
        },
        propertyMipBuffers = properties?.let { buffer: ByteBuffer ->
          createCloudMipBuffers(buffer, CloudTextureLayout.PROPERTIES)
        },
        signature = signature
      )
    }

    /** Filament resource creation — must run on the engine (render) thread. */
    private fun buildCloudTexture(
      engine: Engine,
      mipBuffers: List<ByteBuffer>,
      layout: CloudTextureLayout
    ): Texture {
      val texture: Texture =
        Texture
          .Builder()
          .sampler(CLOUD_MASK_TEXTURE_TARGET)
          .usage(Texture.Usage.UPLOADABLE or Texture.Usage.SAMPLEABLE)
          .format(layout.internalFormat)
          .width(layout.faceSize)
          .height(layout.faceSize)
          .levels(mipBuffers.size)
          .build(engine)
      try {
        for (level: Int in mipBuffers.indices) {
          texture.setCubemapImage(engine, level, layout, mipBuffers[level])
        }
      } catch (failure: Throwable) {
        engine.destroyTexture(texture)
        throw failure
      }
      return texture
    }

    internal fun mipLevelCount(faceSize: Int): Int {
      require(faceSize > 0)
      return Int.SIZE_BITS - Integer.numberOfLeadingZeros(faceSize)
    }

    /** CRC over the buffer's remaining bytes; restores its position afterwards. */
    private fun checksumOf(buffer: ByteBuffer): Long {
      val checksum: CRC32 = CRC32()
      buffer.mark()
      checksum.update(buffer)
      buffer.reset()
      return checksum.value
    }

    private fun createCloudMipBuffers(
      baseLevelBuffer: ByteBuffer,
      layout: CloudTextureLayout
    ): List<ByteBuffer> {
      val mipBuffers = ArrayList<ByteBuffer>(mipLevelCount(layout.faceSize))
      mipBuffers.add(baseLevelBuffer)
      var sourceBuffer: ByteBuffer = baseLevelBuffer
      var sourceFaceSize: Int = layout.faceSize
      while (sourceFaceSize > 1) {
        val nextBuffer: ByteBuffer = downsampleCloudFaces(sourceBuffer, sourceFaceSize, layout.channels)
        mipBuffers.add(nextBuffer)
        sourceBuffer = nextBuffer
        sourceFaceSize /= 2
      }
      return mipBuffers
    }

    private fun downsampleCloudFaces(
      sourceBuffer: ByteBuffer,
      sourceFaceSize: Int,
      channels: Int
    ): ByteBuffer {
      val targetFaceSize: Int = sourceFaceSize / 2
      val rowBytes: Int = sourceFaceSize * channels
      val sourceFaceBytes: Int = rowBytes * sourceFaceSize
      val targetBuffer: ByteBuffer =
        ByteBuffer
          .allocateDirect(NasaClouds.FACE_COUNT * targetFaceSize * targetFaceSize * channels)
          .order(ByteOrder.nativeOrder())
      for (faceIndex: Int in 0 until NasaClouds.FACE_COUNT) {
        val faceOffset: Int = faceIndex * sourceFaceBytes
        for (targetY: Int in 0 until targetFaceSize) {
          val sourceRowOffset: Int = faceOffset + targetY * 2 * rowBytes
          for (targetX: Int in 0 until targetFaceSize) {
            for (channel: Int in 0 until channels) {
              val offset: Int = sourceRowOffset + targetX * 2 * channels + channel
              val sum: Int =
                (sourceBuffer.get(offset).toInt() and UNSIGNED_BYTE_MASK) +
                  (sourceBuffer.get(offset + channels).toInt() and UNSIGNED_BYTE_MASK) +
                  (sourceBuffer.get(offset + rowBytes).toInt() and UNSIGNED_BYTE_MASK) +
                  (sourceBuffer.get(offset + rowBytes + channels).toInt() and UNSIGNED_BYTE_MASK)
              targetBuffer.put(((sum + MIP_AVERAGE_ROUNDING) / MIP_SAMPLE_COUNT).toByte())
            }
          }
        }
      }
      targetBuffer.flip()
      return targetBuffer
    }

    @Suppress("DEPRECATION")
    private fun Texture.setCubemapImage(
      engine: Engine,
      level: Int,
      layout: CloudTextureLayout,
      uploadBuffer: ByteBuffer
    ) {
      val descriptor =
        Texture.PixelBufferDescriptor(
          uploadBuffer,
          layout.format,
          Texture.Type.UBYTE,
          1
        )
      // See FilamentUploadBuffers: the callback lets Filament release the upload
      // buffer once the async GPU upload finishes.
      descriptor.setCallback(null, FilamentUploadBuffers.RELEASE_AFTER_UPLOAD)
      val size: Int = layout.faceSize shr level
      val faceBytes: Int = size * size * layout.channels
      val faceOffsets: IntArray =
        IntArray(NasaClouds.FACE_COUNT) { faceIndex: Int ->
          return@IntArray faceIndex * faceBytes
        }
      setImage(engine, level, descriptor, faceOffsets)
    }

    private class CachedFaces(
      val maskMipBuffers: List<ByteBuffer>?,
      val propertyMipBuffers: List<ByteBuffer>?,
      val signature: WeatherSignature
    )

    private data class WeatherSignature(val coverage: Long, val properties: Long?)

    private enum class CloudTextureLayout(
      val faceSize: Int,
      val channels: Int,
      val internalFormat: Texture.InternalFormat,
      val format: Texture.Format
    ) {
      COVERAGE(NasaClouds.FACE, 1, Texture.InternalFormat.R8, Texture.Format.R),
      PROPERTIES(NasaCloudProperties.FACE_SIZE, NasaCloudProperties.CHANNELS, Texture.InternalFormat.RGBA8, Texture.Format.RGBA)
    }

    internal val CLOUD_MASK_TEXTURE_TARGET: Texture.Sampler = Texture.Sampler.SAMPLER_CUBEMAP
    private const val MIP_AVERAGE_ROUNDING: Int = 2
    private const val MIP_SAMPLE_COUNT: Int = 4
    private const val UNSIGNED_BYTE_MASK: Int = 0xFF
  }
}

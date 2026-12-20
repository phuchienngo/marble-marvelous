package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.phuchienngo.marblemarvelous.filament.FilamentEarthTextures.Companion.readCloudFacesBuffer
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
  // CRC of the six cached faces currently uploaded as the cloud mask. Lets a
  // repeat reload skip the GPU rebuild/swap when the faces are unchanged.
  private var cloudMaskSignature: Long? = null

  fun bind(materialInstance: MaterialInstance) {
    bindStyle(materialInstance)
    bindCloudMask(materialInstance, cloudMaskMap)
    materialInstance.setParameter(FilamentEarthMaterial.DAY_MAP, dayMap, surfaceSampler)
    materialInstance.setParameter(FilamentEarthMaterial.NIGHT_MAP, nightMap, surfaceSampler)
  }

  fun bindCloudShell(materialInstance: MaterialInstance) {
    bindCloudMask(materialInstance, cloudMaskMap)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_DETAIL_MAP,
      cloudDetailMap,
      cloudDetailSampler
    )
  }

  fun destroy(engine: Engine) {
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
    val cachedFaces: CachedFaces = readCloudFacesBuffer(context, cloudMaskSignature) ?: return false
    val newCloudMaskMap: Texture = buildCloudMaskTexture(engine, cachedFaces.mipBuffers)
    val previousCloudMaskMap: Texture = cloudMaskMap

    try {
      bindCloudMask(surfaceMaterialInstance, newCloudMaskMap)
      bindCloudMask(cloudMaterialInstance, newCloudMaskMap)
    } catch (throwable: Throwable) {
      try {
        bindCloudMask(surfaceMaterialInstance, previousCloudMaskMap)
        bindCloudMask(cloudMaterialInstance, previousCloudMaskMap)
      } catch (restoreFailure: Throwable) {
        throwable.addSuppressed(restoreFailure)
      }
      engine.destroyTexture(newCloudMaskMap)
      throw throwable
    }
    cloudMaskMap = newCloudMaskMap
    cloudMaskSignature = cachedFaces.checksum

    if (previousCloudMaskMap !== cloudDetailMap) {
      engine.destroyTexture(previousCloudMaskMap)
    }
    return true
  }

  private fun bindStyle(materialInstance: MaterialInstance) {
    materialInstance.setParameter(FilamentEarthMaterial.ASTRONOMY, usesAstronomyTextures)
  }

  private fun bindCloudMask(
    materialInstance: MaterialInstance,
    texture: Texture
  ) {
    // Until a cache is uploaded the mask and detail share one bundled texture.
    // Bind the flag with the texture so a failed swap also restores both.
    materialInstance.setParameter(FilamentEarthMaterial.HAS_WEATHER, texture !== cloudDetailMap)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_MASK_MAP,
      texture,
      cloudMaskSampler
    )
  }

  companion object {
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
      previousChecksum: Long?
    ): CachedFaces? = withContext(Dispatchers.IO) {
      if (!NasaClouds.cacheFile(context.cacheDir).isFile) {
        return@withContext null
      }
      val baseLevelBuffer: ByteBuffer =
        ByteBuffer
          .allocateDirect(NasaClouds.CACHE_FACE_BYTES)
          .order(ByteOrder.nativeOrder())
      if (!NasaClouds.readCachedFaces(context.cacheDir, baseLevelBuffer)) {
        return@withContext null
      }
      baseLevelBuffer.flip()
      val checksum: Long = checksumOf(baseLevelBuffer)
      if (checksum == previousChecksum) {
        return@withContext null
      }
      return@withContext CachedFaces(
        mipBuffers = createCloudMipBuffers(baseLevelBuffer),
        checksum = checksum
      )
    }

    /** Filament resource creation — must run on the engine (render) thread. */
    private fun buildCloudMaskTexture(
      engine: Engine,
      mipBuffers: List<ByteBuffer>
    ): Texture {
      val texture: Texture =
        Texture
          .Builder()
          .sampler(CLOUD_MASK_TEXTURE_TARGET)
          .usage(Texture.Usage.UPLOADABLE or Texture.Usage.SAMPLEABLE)
          .format(Texture.InternalFormat.R8)
          .width(FACE_SIZE)
          .height(FACE_SIZE)
          .levels(mipBuffers.size)
          .build(engine)
      for (level: Int in mipBuffers.indices) {
        texture.setCubemapImage(
          engine = engine,
          level = level,
          faceSize = FACE_SIZE shr level,
          uploadBuffer = mipBuffers[level]
        )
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

    private fun createCloudMipBuffers(baseLevelBuffer: ByteBuffer): List<ByteBuffer> {
      val mipBuffers = ArrayList<ByteBuffer>(mipLevelCount(FACE_SIZE))
      mipBuffers.add(baseLevelBuffer)
      var sourceBuffer: ByteBuffer = baseLevelBuffer
      var sourceFaceSize: Int = FACE_SIZE
      while (sourceFaceSize > 1) {
        val nextBuffer: ByteBuffer = downsampleCloudFaces(sourceBuffer, sourceFaceSize)
        mipBuffers.add(nextBuffer)
        sourceBuffer = nextBuffer
        sourceFaceSize /= 2
      }
      return mipBuffers
    }

    private fun downsampleCloudFaces(
      sourceBuffer: ByteBuffer,
      sourceFaceSize: Int
    ): ByteBuffer {
      val targetFaceSize: Int = sourceFaceSize / 2
      val sourceFaceBytes: Int = sourceFaceSize * sourceFaceSize
      val targetBuffer: ByteBuffer =
        ByteBuffer
          .allocateDirect(NasaClouds.FACE_COUNT * targetFaceSize * targetFaceSize)
          .order(ByteOrder.nativeOrder())
      for (faceIndex: Int in 0 until NasaClouds.FACE_COUNT) {
        val faceOffset: Int = faceIndex * sourceFaceBytes
        for (targetY: Int in 0 until targetFaceSize) {
          val sourceRowOffset: Int = faceOffset + targetY * 2 * sourceFaceSize
          for (targetX: Int in 0 until targetFaceSize) {
            val sourceOffset: Int = sourceRowOffset + targetX * 2
            val average: Int =
              (sourceBuffer.get(sourceOffset).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(sourceOffset + 1).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(sourceOffset + sourceFaceSize).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(sourceOffset + sourceFaceSize + 1).toInt() and UNSIGNED_BYTE_MASK)
            targetBuffer.put(((average + MIP_AVERAGE_ROUNDING) / MIP_SAMPLE_COUNT).toByte())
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
      faceSize: Int,
      uploadBuffer: ByteBuffer
    ) {
      val descriptor =
        Texture.PixelBufferDescriptor(
          uploadBuffer,
          Texture.Format.R,
          Texture.Type.UBYTE,
          1
        )
      // See FilamentUploadBuffers: the callback lets Filament release the upload
      // buffer once the async GPU upload finishes.
      descriptor.setCallback(null, FilamentUploadBuffers.RELEASE_AFTER_UPLOAD)
      val faceBytes: Int = faceSize * faceSize
      val faceOffsets: IntArray =
        IntArray(NasaClouds.FACE_COUNT) { faceIndex: Int ->
          return@IntArray faceIndex * faceBytes
        }
      setImage(engine, level, descriptor, faceOffsets)
    }

    private class CachedFaces(
      val mipBuffers: List<ByteBuffer>,
      val checksum: Long
    )

    internal val CLOUD_MASK_TEXTURE_TARGET: Texture.Sampler = Texture.Sampler.SAMPLER_CUBEMAP
    private const val FACE_SIZE: Int = NasaClouds.FACE
    private const val MIP_AVERAGE_ROUNDING: Int = 2
    private const val MIP_SAMPLE_COUNT: Int = 4
    private const val UNSIGNED_BYTE_MASK: Int = 0xFF
  }
}

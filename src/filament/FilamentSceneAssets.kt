package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import com.google.android.filament.Engine
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.Skybox
import com.google.android.filament.VertexBuffer
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/** Fixed render resources shared by all scenes on the same Filament engine. */
internal class FilamentSceneAssets private constructor(
  val earthVertices: VertexBuffer,
  val earthIndices: IndexBuffer,
  val earthIndexCount: Int,
  val earthRadius: Float,
  val earthMaterial: Material,
  val cloudMaterial: Material,
  val starsMaterial: Material,
  val starsIndices: IndexBuffer,
  val skybox: Skybox
) {
  fun destroy(engine: Engine) {
    engine.destroySkybox(skybox)
    engine.destroyIndexBuffer(starsIndices)
    engine.destroyMaterial(starsMaterial)
    engine.destroyMaterial(cloudMaterial)
    engine.destroyMaterial(earthMaterial)
    engine.destroyIndexBuffer(earthIndices)
    engine.destroyVertexBuffer(earthVertices)
  }

  companion object {
    fun create(context: Context, engine: Engine): FilamentSceneAssets {
      val cleanup: FailureCleanupStack = FailureCleanupStack()
      fun material(path: String): Material = cleanup.own(
        FilamentMaterialLoader.load(context, engine, path),
        engine::destroyMaterial
      )
      try {
        val mesh: FilamentEarthMeshData = context.assets.open(EARTH_MODEL_ASSET).use meshAsset@{ input: InputStream ->
          return@meshAsset FilamentG3dbEarthMesh.load(input)
        }
        val assets: FilamentSceneAssets = FilamentSceneAssets(
          earthVertices = createEarthVertices(engine, mesh, cleanup),
          earthIndices = createEarthIndices(engine, mesh, cleanup),
          earthIndexCount = mesh.indexCount,
          earthRadius = mesh.boundingHalfExtent,
          earthMaterial = material(FilamentEarthMaterial.ASSET_PATH),
          cloudMaterial = material(FilamentEarthMaterial.CLOUD_SHELL_ASSET_PATH),
          starsMaterial = material(FilamentStars.MATERIAL_ASSET_PATH),
          starsIndices = FilamentStars.createIndexBuffer(engine, cleanup),
          skybox = cleanup.own(Skybox.Builder().color(0.0f, 0.0f, 0.012f, 1.0f).build(engine), engine::destroySkybox)
        )
        cleanup.dismiss()
        return assets
      } catch (failure: Throwable) {
        cleanup.cleanUpFailure(failure)
        throw failure
      }
    }

    private fun createEarthVertices(engine: Engine, mesh: FilamentEarthMeshData, cleanup: FailureCleanupStack): VertexBuffer {
      val buffer: VertexBuffer = cleanup.own(
        VertexBuffer
          .Builder()
          .bufferCount(2)
          .vertexCount(mesh.vertexCount)
          .attribute(VertexBuffer.VertexAttribute.POSITION, POSITION_BUFFER_INDEX, VertexBuffer.AttributeType.FLOAT3, 0, 12)
          .attribute(VertexBuffer.VertexAttribute.CUSTOM0, NORMAL_BUFFER_INDEX, VertexBuffer.AttributeType.FLOAT4, 0, 16)
          .build(engine),
        engine::destroyVertexBuffer
      )
      buffer.setBufferAt(engine, POSITION_BUFFER_INDEX, directFloatBuffer(mesh.positions))
      buffer.setBufferAt(engine, NORMAL_BUFFER_INDEX, directFloatBuffer(mesh.lookupNormals))
      return buffer
    }

    private fun createEarthIndices(engine: Engine, mesh: FilamentEarthMeshData, cleanup: FailureCleanupStack): IndexBuffer {
      val buffer: IndexBuffer = cleanup.own(
        IndexBuffer.Builder().indexCount(mesh.indexCount).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine),
        engine::destroyIndexBuffer
      )
      val indices: ShortBuffer = ByteBuffer.allocateDirect(mesh.indexCount * Short.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asShortBuffer()
      indices.put(mesh.indices)
      indices.flip()
      buffer.setBuffer(engine, indices)
      return buffer
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer {
      val buffer: FloatBuffer = ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
      buffer.put(values)
      buffer.flip()
      return buffer
    }

    private const val EARTH_MODEL_ASSET: String = "earth/earth.g3db"
    private const val POSITION_BUFFER_INDEX: Int = 0
    private const val NORMAL_BUFFER_INDEX: Int = 1
  }
}

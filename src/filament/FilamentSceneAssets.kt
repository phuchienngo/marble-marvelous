package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import com.google.android.filament.Engine
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.Skybox
import com.google.android.filament.VertexBuffer

/** Fixed render resources shared by all scenes on the same Filament engine. */
internal class FilamentSceneAssets private constructor(
  val earthVertices: VertexBuffer,
  val earthIndices: IndexBuffer,
  val earthIndexCount: Int,
  val earthRadius: Float,
  val earthMaterial: Material,
  val cloudMaterial: Material,
  val starsMaterial: Material,
  val starsVertices: VertexBuffer,
  val starsIndices: IndexBuffer,
  val skybox: Skybox
) {
  fun destroy(engine: Engine) {
    engine.destroySkybox(skybox)
    engine.destroyIndexBuffer(starsIndices)
    engine.destroyVertexBuffer(starsVertices)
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
        val mesh: FilamentEarthMesh = FilamentXzAssetStream(context.assets, EARTH_MODEL_ASSET).use meshAsset@{ input: FilamentXzAssetStream ->
          return@meshAsset FilamentEarthMesh.read(input)
        }
        val assets: FilamentSceneAssets = FilamentSceneAssets(
          earthVertices = createEarthVertices(engine, mesh, cleanup),
          earthIndices = createEarthIndices(engine, mesh, cleanup),
          earthIndexCount = mesh.indexCount,
          earthRadius = mesh.radius,
          earthMaterial = material(FilamentEarthMaterial.ASSET_PATH),
          cloudMaterial = material(FilamentEarthMaterial.CLOUD_SHELL_ASSET_PATH),
          starsMaterial = material(FilamentStars.MATERIAL_ASSET_PATH),
          starsVertices = FilamentStars.createVertexBuffer(engine, cleanup),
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

    private fun createEarthVertices(engine: Engine, mesh: FilamentEarthMesh, cleanup: FailureCleanupStack): VertexBuffer {
      val buffer: VertexBuffer = cleanup.own(
        VertexBuffer
          .Builder()
          .bufferCount(1)
          .vertexCount(mesh.vertexCount)
          .attribute(
            VertexBuffer.VertexAttribute.POSITION, VERTEX_BUFFER_INDEX, VertexBuffer.AttributeType.FLOAT3, 0,
            FilamentEarthMesh.VERTEX_STRIDE_BYTES
          )
          .attribute(
            VertexBuffer.VertexAttribute.CUSTOM0, VERTEX_BUFFER_INDEX, VertexBuffer.AttributeType.FLOAT4,
            FilamentEarthMesh.NORMAL_OFFSET_BYTES, FilamentEarthMesh.VERTEX_STRIDE_BYTES
          )
          .build(engine),
        engine::destroyVertexBuffer
      )
      buffer.setBufferAt(engine, VERTEX_BUFFER_INDEX, mesh.vertices)
      return buffer
    }

    private fun createEarthIndices(engine: Engine, mesh: FilamentEarthMesh, cleanup: FailureCleanupStack): IndexBuffer {
      val buffer: IndexBuffer = cleanup.own(
        IndexBuffer.Builder().indexCount(mesh.indexCount).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine),
        engine::destroyIndexBuffer
      )
      buffer.setBuffer(engine, mesh.indices)
      return buffer
    }

    private const val EARTH_MODEL_ASSET: String = "earth/earth.mesh.xz"
    private const val VERTEX_BUFFER_INDEX: Int = 0
  }
}

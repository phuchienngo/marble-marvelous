package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.tan
import kotlin.random.Random

internal class FilamentStars private constructor(
  val entity: Int,
  private val materialInstance: MaterialInstance
) {
  fun resize(aspectRatio: Float, verticalFovDegrees: Float) {
    val halfHeight: Float =
      (tan(Math.toRadians((verticalFovDegrees * 0.5f).toDouble())) * STAR_PLANE_DISTANCE).toFloat()
    materialInstance.setParameter(HALF_EXTENT_PARAM, halfHeight * aspectRatio, halfHeight)
  }

  /**
   * Advances the shader twinkle animation. Cheap: sets a single float uniform,
   * no vertex upload. Call once per rendered frame.
   */
  fun setTime(elapsedSeconds: Float) {
    materialInstance.setParameter(TIME_PARAM, elapsedSeconds)
  }

  fun destroy(
    engine: Engine,
    entityManager: EntityManager
  ) {
    engine.destroyEntity(entity)
    entityManager.destroy(entity)
    engine.destroyMaterialInstance(materialInstance)
  }

  companion object {
    @Suppress("ktlint:momo-kotlin-convention:require-named-args-on-boolean-literal-calls")
    fun create(
      engine: Engine,
      entityManager: EntityManager,
      material: Material,
      vertexBuffer: VertexBuffer,
      indexBuffer: IndexBuffer,
      cleanup: FailureCleanupStack
    ): FilamentStars {
      val materialInstance: MaterialInstance = cleanup.own(material.createInstance(), engine::destroyMaterialInstance)
      val entity: Int = cleanup.own(entityManager.create(), entityManager::destroy)
      RenderableManager
        .Builder(RENDERABLE_COUNT)
        .geometry(
          PRIMITIVE_INDEX,
          RenderableManager.PrimitiveType.TRIANGLES,
          vertexBuffer,
          indexBuffer,
          0,
          STAR_COUNT * INDICES_PER_STAR
        )
        .material(PRIMITIVE_INDEX, materialInstance)
        .boundingBox(
          Box(
            0.0f,
            0.0f,
            0.0f,
            STAR_PLANE_DISTANCE,
            STAR_PLANE_DISTANCE,
            STAR_PLANE_DISTANCE
          )
        )
        .culling(false)
        .castShadows(false)
        .receiveShadows(false)
        .build(engine, entity)
      cleanup.own(entity, engine::destroyEntity)
      return FilamentStars(entity, materialInstance)
    }

    fun createVertexBuffer(engine: Engine, cleanup: FailureCleanupStack): VertexBuffer {
      val vertexBuffer: VertexBuffer = cleanup.own(
        VertexBuffer
          .Builder()
          .bufferCount(VERTEX_BUFFER_COUNT)
          .vertexCount(STAR_COUNT * VERTICES_PER_STAR)
          .attribute(
            VertexBuffer.VertexAttribute.POSITION,
            VERTEX_BUFFER_INDEX,
            VertexBuffer.AttributeType.FLOAT3,
            POSITION_OFFSET_BYTES,
            VERTEX_STRIDE_BYTES
          )
          .attribute(
            VertexBuffer.VertexAttribute.COLOR,
            VERTEX_BUFFER_INDEX,
            VertexBuffer.AttributeType.FLOAT2,
            COLOR_OFFSET_BYTES,
            VERTEX_STRIDE_BYTES
          )
          .attribute(
            VertexBuffer.VertexAttribute.CUSTOM0,
            VERTEX_BUFFER_INDEX,
            VertexBuffer.AttributeType.FLOAT3,
            CUSTOM0_OFFSET_BYTES,
            VERTEX_STRIDE_BYTES
          )
          .build(engine),
        engine::destroyVertexBuffer
      )
      vertexBuffer.setBufferAt(engine, VERTEX_BUFFER_INDEX, createVertices())
      return vertexBuffer
    }

    fun createIndexBuffer(engine: Engine, cleanup: FailureCleanupStack): IndexBuffer {
      val buffer: IndexBuffer = cleanup.own(
        IndexBuffer
          .Builder()
          .indexCount(STAR_COUNT * INDICES_PER_STAR)
          .bufferType(IndexBuffer.Builder.IndexType.USHORT)
          .build(engine),
        engine::destroyIndexBuffer
      )
      buffer.setBuffer(engine, directShortBuffer(createIndices()))
      return buffer
    }

    private fun createVertices(): FloatBuffer {
      val buffer: FloatBuffer =
        ByteBuffer
          .allocateDirect(STAR_COUNT * VERTICES_PER_STAR * VERTEX_STRIDE_BYTES)
          .order(ByteOrder.nativeOrder())
          .asFloatBuffer()
      val random: Random = Random(STAR_SEED)
      for (starIndex in 0 until STAR_COUNT) {
        val x: Float = random.nextFloat() * 2.0f - 1.0f
        val y: Float = random.nextFloat() * 2.0f - 1.0f
        val size: Float = STAR_MIN_SIZE + random.nextFloat() * (STAR_MAX_SIZE - STAR_MIN_SIZE)
        val brightness: Float = STAR_MIN_BRIGHTNESS + random.nextFloat() * (STAR_MAX_BRIGHTNESS - STAR_MIN_BRIGHTNESS)
        val opacity: Float = STAR_MIN_OPACITY + random.nextFloat() * (STAR_MAX_OPACITY - STAR_MIN_OPACITY)
        val twinklePhase: Float = random.nextFloat() * TWO_PI
        val twinkleSpeed: Float = TWINKLE_SPEED_MIN + random.nextFloat() * (TWINKLE_SPEED_MAX - TWINKLE_SPEED_MIN)
        val twinkleAmount: Float = TWINKLE_AMOUNT_MIN + random.nextFloat() * (TWINKLE_AMOUNT_MAX - TWINKLE_AMOUNT_MIN)
        for (corner in 0 until VERTICES_PER_STAR) {
          buffer.put(x).put(y).put(size)
          buffer.put(brightness).put(opacity)
          buffer.put(twinklePhase).put(twinkleSpeed).put(twinkleAmount)
        }
      }
      buffer.flip()
      return buffer
    }

    private fun createIndices(): ShortArray {
      val indices: ShortArray = ShortArray(STAR_COUNT * INDICES_PER_STAR)
      var offset = 0
      for (starIndex in 0 until STAR_COUNT) {
        val vertexOffset: Short = (starIndex * VERTICES_PER_STAR).toShort()
        indices[offset++] = vertexOffset
        indices[offset++] = (vertexOffset + 1).toShort()
        indices[offset++] = (vertexOffset + 2).toShort()
        indices[offset++] = vertexOffset
        indices[offset++] = (vertexOffset + 2).toShort()
        indices[offset++] = (vertexOffset + 3).toShort()
      }
      return indices
    }

    private fun directShortBuffer(values: ShortArray): ShortBuffer {
      val buffer: ShortBuffer =
        ByteBuffer
          .allocateDirect(values.size * SHORT_BYTES)
          .order(ByteOrder.nativeOrder())
          .asShortBuffer()
      buffer.put(values)
      buffer.flip()
      return buffer
    }

    private const val COLOR_OFFSET_BYTES: Int = 12
    private const val CUSTOM0_OFFSET_BYTES: Int = 20
    private const val FLOAT_BYTES: Int = 4
    private const val FLOATS_PER_VERTEX: Int = 8
    private const val HALF_EXTENT_PARAM: String = "halfExtent"
    private const val INDICES_PER_STAR: Int = 6
    const val MATERIAL_ASSET_PATH: String = "filament/stars.filamat"
    private const val POSITION_OFFSET_BYTES: Int = 0
    private const val PRIMITIVE_INDEX: Int = 0
    private const val RENDERABLE_COUNT: Int = 1
    private const val SHORT_BYTES: Int = 2
    private const val STAR_COUNT: Int = 150
    private const val STAR_MAX_BRIGHTNESS: Float = 0.86f
    private const val STAR_MAX_OPACITY: Float = 0.46f
    private const val STAR_MAX_SIZE: Float = 0.010f
    private const val STAR_MIN_BRIGHTNESS: Float = 0.52f
    private const val STAR_MIN_OPACITY: Float = 0.16f
    private const val STAR_MIN_SIZE: Float = 0.0035f
    private const val STAR_PLANE_DISTANCE: Float = 18.0f
    private const val STAR_SEED: Int = 1701
    private const val TIME_PARAM: String = "time"
    private const val TWO_PI: Float = 6.2831855f

    // Twinkle params fed to the shader per star (custom0). Speed sets how fast
    // each star cycles; amount sets how deeply it dims (1.0 = fully off at the
    // trough). The dim/flash sharpness lives in stars.mat.
    private const val TWINKLE_SPEED_MIN: Float = 0.4f
    private const val TWINKLE_SPEED_MAX: Float = 2.1f
    private const val TWINKLE_AMOUNT_MIN: Float = 0.35f
    private const val TWINKLE_AMOUNT_MAX: Float = 1.0f
    private const val VERTEX_BUFFER_COUNT: Int = 1
    private const val VERTEX_BUFFER_INDEX: Int = 0
    private const val VERTEX_STRIDE_BYTES: Int = FLOATS_PER_VERTEX * FLOAT_BYTES
    private const val VERTICES_PER_STAR: Int = 4
  }
}

package com.phuchienngo.marblemarvelous.filament

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat

class FilamentEarthMeshTest {
  @Test
  fun loadsOriginalEarthMeshWithExpectedCounts() {
    val mesh: FilamentEarthMesh = loadMesh()

    assertEquals(5122, mesh.vertexCount)
    assertEquals(29520, mesh.indexCount)
    assertEquals(mesh.vertexCount * FilamentEarthMesh.VERTEX_STRIDE_BYTES, mesh.vertices.remaining())
    assertEquals(mesh.indexCount * Short.SIZE_BYTES, mesh.indices.remaining())
    assertEquals(1.315011f, mesh.radius, EPSILON)
  }

  @Test
  fun copiesOriginalPositionsAndLookupNormals() {
    val mesh: FilamentEarthMesh = loadMesh()

    assertEquals(-0.005078f, mesh.vertices.getFloat(0), EPSILON)
    assertEquals(-1.314069f, mesh.vertices.getFloat(4), EPSILON)
    assertEquals(-0.049502f, mesh.vertices.getFloat(8), EPSILON)

    assertEquals(-0.004874f, mesh.vertices.getFloat(12), EPSILON)
    assertEquals(-0.998859f, mesh.vertices.getFloat(16), EPSILON)
    assertEquals(-0.047508f, mesh.vertices.getFloat(20), EPSILON)
  }

  @Test
  fun keepsIndicesInsideVertexRange() {
    val mesh: FilamentEarthMesh = loadMesh()
    for (index: Int in 0 until mesh.indexCount) {
      val vertexIndex: Int = mesh.indices.getShort(index * Short.SIZE_BYTES).toInt() and UNSIGNED_SHORT_MASK
      assertTrue(vertexIndex in 0 until mesh.vertexCount)
    }
  }

  @Test
  fun restoresTheOriginalPositionsNormalsAndIndices() {
    val mesh: FilamentEarthMesh = loadMesh()
    val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    digest.update(mesh.vertices)
    digest.update(mesh.indices)
    assertEquals(RENDER_MESH_SHA256, HexFormat.of().formatHex(digest.digest()))
  }

  @Test
  fun readsTheLegacyMeshWithoutTheNormalPadding() {
    val legacy: ByteArrayOutputStream = ByteArrayOutputStream()
    DataOutputStream(legacy).use mesh@{ output: DataOutputStream ->
      output.writeBytes("EM01")
      output.writeInt(Integer.reverseBytes(3))
      output.writeInt(Integer.reverseBytes(3))
      output.writeInt(Integer.reverseBytes(1.0f.toRawBits()))
      for (vertex in 1..3) {
        for (component in 0..6) {
          val value: Float = (vertex * 10 + component).toFloat()
          output.writeInt(Integer.reverseBytes(value.toRawBits()))
        }
      }
      for (index in 0..2) {
        output.writeShort(java.lang.Short.reverseBytes(index.toShort()).toInt())
      }
      return@mesh
    }

    val read: FilamentEarthMesh = FilamentEarthMesh.read(ByteArrayInputStream(legacy.toByteArray()))
    assertEquals(3 * 6 * Float.SIZE_BYTES, read.vertices.remaining())
    assertEquals(15.0f, read.vertices.getFloat(5 * Float.SIZE_BYTES), EPSILON)
    assertEquals(20.0f, read.vertices.getFloat(6 * Float.SIZE_BYTES), EPSILON)
    assertEquals(2, read.indices.getShort(2 * Short.SIZE_BYTES).toInt())
  }

  private fun loadMesh(): FilamentEarthMesh =
    XZInputStream(File(MESH_PATH).inputStream()).use packedMesh@{ input: XZInputStream ->
      return@packedMesh FilamentEarthMesh.read(input)
    }

  private companion object {
    const val MESH_PATH: String = "assets/earth/earth.mesh.xz"
    const val RENDER_MESH_SHA256: String = "9e3bce99ee98816afa6db1e66c6942fb1115fa9d506fc99a42ea2bf395b76839"
    const val EPSILON: Float = 0.00001f
    const val UNSIGNED_SHORT_MASK: Int = 0xFFFF
  }
}

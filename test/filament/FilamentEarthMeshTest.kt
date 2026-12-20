package com.phuchienngo.marblemarvelous.filament

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream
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
    assertEquals(1.0f, mesh.vertices.getFloat(24), EPSILON)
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
  fun restoresTheOriginalMeshBytes() {
    val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    XZInputStream(File(MESH_PATH).inputStream()).use packedMesh@{ input: XZInputStream ->
      digest.update(input.readBytes())
      return@packedMesh
    }
    assertEquals(MESH_SHA256, HexFormat.of().formatHex(digest.digest()))
  }

  private fun loadMesh(): FilamentEarthMesh =
    XZInputStream(File(MESH_PATH).inputStream()).use packedMesh@{ input: XZInputStream ->
      return@packedMesh FilamentEarthMesh.read(input)
    }

  private companion object {
    const val MESH_PATH: String = "assets/earth/earth.mesh.xz"
    const val MESH_SHA256: String = "8a023507de309538ad09d278f88f45e0ffbb6eb798594ea53196d1c55e61c3fb"
    const val EPSILON: Float = 0.00001f
    const val UNSIGNED_SHORT_MASK: Int = 0xFFFF
  }
}

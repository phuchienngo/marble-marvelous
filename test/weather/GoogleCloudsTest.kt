package com.phuchienngo.marblemarvelous.weather

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant

class GoogleCloudsTest {
  @Test
  fun acceptsOnlyFreshSnapshotsFromTheCloudCdn() {
    val now: Instant = Instant.parse("2026-12-21T05:00:00Z")
    val baseUrl: String = "http://mw1.gstatic.com/mw-weather/clouds-cubemap/"
    assertEquals("20261221_0000", GoogleClouds.readFreshVersion("${baseUrl}20261221_0000/", now))
    assertNull(GoogleClouds.readFreshVersion("${baseUrl}20261220_2100/", now))
    assertNull(GoogleClouds.readFreshVersion("${baseUrl}20261221_0600/", now))
    assertNull(GoogleClouds.readFreshVersion("${baseUrl}20261131_0000/", now))
    assertNull(GoogleClouds.readFreshVersion("${baseUrl}20261221_0000/?redirect=elsewhere", now))
    assertNull(GoogleClouds.readFreshVersion(baseUrl.replace("gstatic.com", "example.org") + "20261221_0000/", now))
  }

  @Test
  fun decodesCloudIntensityForBothBc1Palettes() {
    val tile: ByteBuffer = ByteBuffer.allocate(32_896).order(ByteOrder.LITTLE_ENDIAN)
    tile.putInt(0, 0x20534444)
    tile.putInt(4, 124)
    tile.putInt(12, 256)
    tile.putInt(16, 256)
    tile.putInt(80, 4)
    tile.putInt(84, 0x31545844)
    tile.putShort(128, 0xf800.toShort())
    tile.putShort(130, 0x001f)
    tile.putInt(132, 0xe4)
    tile.putShort(136, 0)
    tile.putShort(138, 0xf800.toShort())
    tile.putInt(140, 0xe4)
    val face: ByteArray = ByteArray(GoogleClouds.FACE_SIZE * GoogleClouds.FACE_SIZE)
    GoogleClouds.decodeTile(tile.array(), face, 0, 0)
    assertArrayEquals(byteArrayOf(-1, 0, -86, 85, 0, -1, 127, 0), face.copyOfRange(0, 8))
    assertThrows(IOException::class.java) truncated@{
      GoogleClouds.decodeTile(tile.array().copyOf(128), face, 0, 0)
      return@truncated
    }
  }
}

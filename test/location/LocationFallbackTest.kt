package com.phuchienngo.marblemarvelous.location

import com.phuchienngo.marblemarvelous.permissions.LocationPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.ByteBuffer

class LocationFallbackTest {
  @Test
  fun approximateLocationIsUsableEvenWhenFineIsDenied() {
    val requests: Array<String> = LocationPermissions.requested()
    assertEquals(
      setOf("android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION"),
      requests.toSet()
    )
    assertTrue(LocationPermissions.isGranted(requests, intArrayOf(0, -1)))
    assertTrue(LocationPermissions.isGranted(requests, intArrayOf(0, 0)))
    assertFalse(LocationPermissions.isGranted(requests, intArrayOf(-1, -1)))
    assertFalse(LocationPermissions.isGranted(requests, intArrayOf()))
  }

  @Test
  fun findsCountryCoordinatesInThePackedTable() {
    val records: ByteArray = ByteBuffer.allocate(22)
      .put("USA".encodeToByteArray())
      .putFloat(38.0f)
      .putFloat(-97.0f)
      .put("VNM".encodeToByteArray())
      .putFloat(16.1667f)
      .putFloat(107.8333f)
      .array()
    assertEquals(
      GeoLocation(longitudeDegrees = 107.8333f, latitudeDegrees = 16.1667f),
      UserLocationEarth.readCountryLocation(DataInputStream(ByteArrayInputStream(records)), "VNM")
    )
    assertNull(UserLocationEarth.readCountryLocation(DataInputStream(ByteArrayInputStream(records)), "XXX"))
  }

  @Test
  fun fromUtcOffsetMapsVietnamOffsetToEastLongitude() {
    val location: GeoLocation = LocationFallback.fromUtcOffset(VIETNAM_OFFSET_MILLIS)

    assertEquals(105.0f, location.longitudeDegrees, EPSILON)
    assertEquals(0.0f, location.latitudeDegrees, EPSILON)
  }

  companion object {
    private const val EPSILON: Float = 0.0001f
    private const val VIETNAM_OFFSET_MILLIS: Int = 7 * 60 * 60 * 1000
  }
}

package com.phuchienngo.marblemarvelous.location

import com.phuchienngo.marblemarvelous.permissions.LocationPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
  fun parsesCountryFallbackWithoutSerializationRuntime() {
    val json: String = """{"VNM":["Vietnam",16.0,106.0]}"""

    assertEquals(
      GeoLocation(longitudeDegrees = 106.0f, latitudeDegrees = 16.0f),
      UserLocationEarth.parseCountryLocation(json, "VNM")
    )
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

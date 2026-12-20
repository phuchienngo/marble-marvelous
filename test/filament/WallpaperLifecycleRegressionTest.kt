package com.phuchienngo.marblemarvelous.filament

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime

class WallpaperLifecycleRegressionTest {
  @Test
  fun atomicWeatherCacheReplacementInvalidatesResidentTextures() {
    val directory: Path = Files.createTempDirectory("weather-cache-test")
    try {
      val modified: FileTime = FileTime.fromMillis(1_700_000_000_000L)
      val coverage: Path = Files.write(directory.resolve("coverage"), byteArrayOf(1))
      val properties: Path = Files.write(directory.resolve("properties"), byteArrayOf(2))
      Files.setLastModifiedTime(properties, modified)

      val original: WeatherCacheVersion? = WeatherCacheVersion.read(coverage.toFile(), properties.toFile())
      assertNotNull(original)
      assertEquals(original, WeatherCacheVersion.read(coverage.toFile(), properties.toFile()))

      val replacement: Path = Files.write(directory.resolve("replacement"), byteArrayOf(3))
      Files.setLastModifiedTime(replacement, modified)
      Files.move(replacement, properties, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      val updated: WeatherCacheVersion? = WeatherCacheVersion.read(coverage.toFile(), properties.toFile())
      assertNotNull(updated)
      assertNotEquals(original, updated)

      Files.delete(properties)
      val coverageOnly: WeatherCacheVersion? = WeatherCacheVersion.read(coverage.toFile(), properties.toFile())
      assertNotNull(coverageOnly)
      assertNotEquals(updated, coverageOnly)
      Files.delete(coverage)
      assertNull(WeatherCacheVersion.read(coverage.toFile(), properties.toFile()))
    } finally {
      directory.toFile().deleteRecursively()
    }
  }

  @Test
  fun motionClockPreservesElapsedVisibleTimeAcrossPauseAndResume() {
    val clock: FilamentEarthMotionClock = FilamentEarthMotionClock()

    clock.setPaused(paused = false, frameTimeNanos = secondsToNanos(10L))
    assertEquals(5.0f, clock.elapsedSeconds(secondsToNanos(15L)), EPSILON)

    clock.setPaused(paused = true, frameTimeNanos = secondsToNanos(15L))
    clock.setPaused(paused = false, frameTimeNanos = secondsToNanos(30L))

    assertEquals(6.0f, clock.elapsedSeconds(secondsToNanos(31L)), EPSILON)
  }

  @Test
  fun motionClockIgnoresRepeatedResume() {
    val clock: FilamentEarthMotionClock = FilamentEarthMotionClock()

    clock.setPaused(paused = false, frameTimeNanos = secondsToNanos(10L))
    clock.setPaused(paused = false, frameTimeNanos = secondsToNanos(12L))

    assertEquals(5.0f, clock.elapsedSeconds(secondsToNanos(15L)), EPSILON)
  }

  @Test
  fun refreshRegistrationTracksVisibilityTransitions() {
    var starts = 0
    var stops = 0
    val registration: WallpaperRefreshRegistration =
      WallpaperRefreshRegistration(
        start = startRefresh@{
          starts++
          return@startRefresh
        },
        stop = stopRefresh@{
          stops++
          return@stopRefresh
        }
      )

    registration.updateVisibility(visible = false)
    registration.updateVisibility(visible = true)
    registration.updateVisibility(visible = true)
    registration.updateVisibility(visible = false)

    assertEquals(1, starts)
    assertEquals(1, stops)
  }

  @Test
  fun closingRefreshRegistrationBalancesVisibleRegistration() {
    var starts = 0
    var stops = 0
    val registration: WallpaperRefreshRegistration =
      WallpaperRefreshRegistration(
        start = startRefresh@{
          starts++
          return@startRefresh
        },
        stop = stopRefresh@{
          stops++
          return@stopRefresh
        }
      )

    registration.updateVisibility(visible = true)
    registration.close()
    registration.close()

    assertEquals(1, starts)
    assertEquals(1, stops)
  }

  private fun secondsToNanos(seconds: Long): Long = seconds * NANOS_PER_SECOND

  private companion object {
    const val EPSILON: Float = 0.0001f
    const val NANOS_PER_SECOND: Long = 1_000_000_000L
  }
}

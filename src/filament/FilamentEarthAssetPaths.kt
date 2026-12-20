package com.phuchienngo.marblemarvelous.filament

internal object FilamentEarthAssetPaths {
  const val CLOUD_DETAIL_MAP: String = "earth/clouds.ktx.xz"
  const val NIGHT_MAP: String = "earth/nightMap.ktx.xz"

  fun dayMapForMonth(month: Int): String {
    require(month in MIN_MONTH..MAX_MONTH) validMonth@{
      return@validMonth "month must be in 1..12"
    }
    return when {
      month !in MARCH..NOVEMBER -> WINTER_MAP
      month in JUNE..<SEPTEMBER -> SUMMER_MAP
      else -> SPRING_FALL_MAP
    }
  }

  fun seasonalPackMask(path: String): Int? =
    when {
      path == SPRING_FALL_MAP -> 1
      path == SUMMER_MAP -> 2
      path == WINTER_MAP -> 4
      else -> null
    }

  private const val SPRING_FALL_MAP: String = "earth/dayMap-Spring-Fall.ktx.xz"
  private const val SUMMER_MAP: String = "earth/dayMap-Summer.ktx.xz"
  private const val WINTER_MAP: String = "earth/dayMap-Winter.ktx.xz"
  private const val MARCH: Int = 3
  private const val MAX_MONTH: Int = 12
  private const val JUNE: Int = 6
  private const val MIN_MONTH: Int = 1
  private const val NOVEMBER: Int = 11
  private const val SEPTEMBER: Int = 9
}

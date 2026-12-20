package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Filament

internal object FilamentRuntime {
  private var initialized: Boolean = false

  @Synchronized
  fun initialize() {
    if (initialized) {
      return
    }
    Filament.init()
    initialized = true
  }
}

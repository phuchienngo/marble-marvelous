package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Filament
import java.util.concurrent.atomic.AtomicBoolean

internal object FilamentRuntime {
  private val initialized: AtomicBoolean = AtomicBoolean()

  @Suppress("ktlint:momo-kotlin-convention:require-named-args-on-boolean-literal-calls")
  fun initialize() {
    if (!initialized.compareAndSet(false, true)) {
      return
    }
    Filament.init()
  }
}

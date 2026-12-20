package com.phuchienngo.marblemarvelous.filament

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FailureCleanupStackTest {
  @Test
  fun cleanUpFailureRunsActionsInReverseRegistrationOrder() {
    val cleanedResources: MutableList<String> = mutableListOf()
    val stack: FailureCleanupStack = FailureCleanupStack()

    for (resource: String in listOf("engine", "swap-chain", "renderer")) {
      val owned: String = stack.own(resource) release@{ name: String ->
        cleanedResources.add(name)
        return@release
      }
      assertEquals(resource, owned)
    }

    stack.cleanUpFailure(RuntimeException("init failed"))

    assertEquals(listOf("renderer", "swap-chain", "engine"), cleanedResources)
  }

  @Test
  fun cleanUpFailureAddsCleanupErrorsAsSuppressedFailures() {
    val initFailure: RuntimeException = RuntimeException("init failed")
    val cleanupFailure: RuntimeException = RuntimeException("cleanup failed")
    val stack: FailureCleanupStack = FailureCleanupStack()

    stack.own(cleanupFailure, ::throwCleanupFailure)

    stack.cleanUpFailure(initFailure)

    assertSame(cleanupFailure, initFailure.suppressed.single())
  }

  @Test
  fun dismissSkipsRegisteredCleanupActions() {
    var cleanupCount = 0
    val stack: FailureCleanupStack = FailureCleanupStack()

    stack.register cleanup@{
      cleanupCount += 1
      return@cleanup
    }
    stack.dismiss()
    stack.cleanUpFailure(RuntimeException("init failed"))

    assertEquals(0, cleanupCount)
  }
  private fun throwCleanupFailure(failure: RuntimeException) {
    throw failure
  }
}

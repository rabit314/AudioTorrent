package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import org.junit.Assert.*
import org.junit.Test

class AutomaticBookTextTest {
  private val identity = BookIdentity("The Case Study", "Nicole Lundrigan")

  @Test fun resolverRecoversTitleAndAuthorForManualSearchPrefill() {
    val resolved = BookIdentityResolver.resolve("Nicole Lundrigan - The Case Study.m4b")
    assertEquals(identity, resolved)
  }

  @Test fun futurePreparationDoesNotReplaceCurrentReadyStatus() {
    assertNull(ReadAlongState(phase = ReadAlongPhase.READY, preparingAhead = true).progressLabel)
    assertEquals("Importing companion text…", ReadAlongState(phase = ReadAlongPhase.LOADING, message = "Importing companion text…").progressLabel)
  }
}

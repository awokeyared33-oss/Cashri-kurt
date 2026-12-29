package com.example.data.sync.v2

import java.util.ArrayDeque

/**
 * Redacted, bounded in-memory diagnostic recorder covering the 9 LAN v2 sync stages
 * specified in `OWNER_AUTO_SYNC_HANDOFF.txt` §8.
 *
 * Security guarantees:
 * - Never records PINs, private keys, session keys, auth tokens, pairing nonces, or full payloads.
 * - Redacts sensitive key/value patterns and caps every entry message length.
 * - Fixed ring buffer prevents unbounded memory growth on 2 GB RAM devices.
 */
enum class SyncDiagnosticStage {
  DEVICE_SESSION_STATE,
  DISCOVERY_ADDRESS,
  TCP_HTTP_CONNECT,
  HTTP_STATUS,
  FRAME_VALIDATION,
  CATALOG_PARSE,
  IDENTITY_VERIFICATION,
  ROOM_TRANSACTION,
  UI_REFRESH_COMPLETE,
}

data class SyncDiagnosticEvent(
  val timestampEpochMs: Long,
  val stage: SyncDiagnosticStage,
  val success: Boolean,
  val summary: String,
) {
  override fun toString(): String =
    "[${if (success) "OK" else "FAIL"}] ${stage.name}: $summary"
}

class OwnerV2SyncDiagnostics(
  private val maxEvents: Int = DEFAULT_MAX_EVENTS,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private val lock = Any()
  private val events = ArrayDeque<SyncDiagnosticEvent>(maxEvents.coerceAtLeast(1))

  fun record(
    stage: SyncDiagnosticStage,
    success: Boolean,
    summary: String,
  ) {
    val safe = SyncDiagnosticEvent(
      timestampEpochMs = clockMs(),
      stage = stage,
      success = success,
      summary = redact(summary),
    )
    synchronized(lock) {
      while (events.size >= maxEvents.coerceAtLeast(1)) {
        events.removeFirst()
      }
      events.addLast(safe)
    }
  }

  fun snapshot(): List<SyncDiagnosticEvent> = synchronized(lock) {
    events.toList()
  }

  fun lastFailureSummary(): String? = synchronized(lock) {
    events.descendingIterator().asSequence().firstOrNull { !it.success }?.let {
      "${it.stage.name}: ${it.summary}"
    }
  }

  fun clear() = synchronized(lock) {
    events.clear()
  }

  companion object {
    const val DEFAULT_MAX_EVENTS = 60
    private const val MAX_SUMMARY_CHARS = 200

    val default: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics()

    private val SENSITIVE_KV_REGEX = Regex(
      pattern = """(?i)(pin|authToken|sessionId|token|signature|privateKey|secret|pairingNonce|ciphertextB64|frameNonce)\s*([=:])\s*("[^"]*"|[^\s,;}\]]+)""",
    )
    private val LONG_BASE64_REGEX = Regex("""[A-Za-z0-9+/=_-]{48,}""")

    internal fun redact(raw: String): String {
      val trimmed = raw.trim()
      if (trimmed.isEmpty()) return ""
      val noSecrets = SENSITIVE_KV_REGEX.replace(trimmed) { m ->
        "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]"
      }
      val noBlobs = LONG_BASE64_REGEX.replace(noSecrets, "[REDACTED_BLOB]")
      return noBlobs.take(MAX_SUMMARY_CHARS)
    }
  }
}

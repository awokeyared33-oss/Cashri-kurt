# KURT & JAMBO — TRANSPORT, SECURITY & SESSION DECISION REPORT

**Date:** 2026-12-24  
**Covers Contracts:** `C01` (Pairing/Discovery), `C02` (Transport/Encryption/LAN Security), `C03` (Auth & Session TTL), `C04` (Tenant Isolation), `C09` (Offline Queue/Retry Protocol)  
**Scope:** Option comparison and decision guidance only. **Zero networking code, manifest permissions, or transport dependencies were added.**  
**Owner Evidence Caveat:** Owner's `LanSecureChannel.kt`, `ServerSocket` HTTP framing, and Room v12 code are **not present in this workspace** and must be audited directly before final security sign-off.

---

## 1. Current Verified Transport & Security Baseline

| Dimension | Cashier (Directly Verified) | Owner (Externally Supplied — Uninspected) |
|---|---|---|
| **Network Permissions** | None (`AndroidManifest.xml:1-28`, merged release manifest `3,450 B`) | Unknown (likely `INTERNET` / LAN Wi-Fi permissions — uninspected) |
| **Network Security Config** | None present (offline-only) | Unknown (uninspected) |
| **Transport Code** | Zero (`OkHttp`, `Retrofit`, `ServerSocket`, `HttpURLConnection` = `0` hits) | Raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD |
| **At-Rest Secret Storage** | Android Keystore AES-256-GCM (`OwnerPairingStorage.kt`, `SessionStorage.kt`); plaintext `ByteArray` zeroed in `finally` | Unknown (uninspected) |
| **Backup Protection** | Room DB + WAL/SHM/journal + both Keystore pref XMLs excluded in `backup_rules.xml` & `data_extraction_rules.xml` (hardware dry-run pending `KJ-VIS-001`) | Unknown (uninspected) |
| **PIN Handling** | `PBKDF2WithHmacSHA256` 120,000 iter, constant-time compare, `CharArray` wiped in `finally` (`PinHashVerifier.kt:13-94`) | Unknown (uninspected) |
| **Session TTL** | `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`, `AuthModels.kt:42-44`), nullable `expiresAtEpochMs: Long?` | **`LanSecureChannel.kt` uses 15-minute session TTL** |
| **Retry / Polling** | Zero polling; bounded integer exponential backoff (max 5 attempts, 30s→15m, batch 20, stale 2m) | Unknown (uninspected) |

---

## 2. Transport Architecture Comparison (`C02`) — Decision `D-01`

**Decision Category:** **Technical + Security + Operational + Business Risk Approval**

| Option | Description | Security Properties | Android 7.0+ (API 24+) & 2 GB RAM Impact | Key Risks & Cons |
|---|---|---|---|---|
| **Option A: Keep Owner's Raw `ServerSocket` HTTP + `LanSecureChannel` v2 AEAD** | Cashier implements matching raw socket HTTP parser + `LanSecureChannel` v2 AEAD framing directly using `java.net.Socket` + `javax.crypto`. | App-layer confidentiality & integrity *only if* handshake, key derivation, nonce uniqueness, replay window, AAD binding, and framing parser are cryptographically audited and defect-free. | **Very lightweight:** 0 new dependencies (~20–40 KB DEX estimate), tiny RAM footprint, works fully offline on LAN. | **High custom-protocol risk:** Hand-rolled HTTP framing over `ServerSocket` is prone to request-smuggling, slowloris/DoS on 2 GB RAM host, header injection, subtle AEAD nonce-reuse after crash, and lacks standard tooling/inspection. Android `cleartextTrafficPermitted` doesn't apply to raw `Socket`, bypassing platform policy guardrails. |
| **Option B (Recommended Technical Candidate): Standard TLS 1.2/1.3 HTTPS with Pinned Self-Signed Device Cert / mTLS** | Owner serves HTTPS over LAN using standard TLS (Android `SSLSocket` / minimal client) with cert fingerprint pinned during `C01` QR pairing (or mTLS client cert in Android Keystore). | Battle-tested TLS 1.2/1.3 transport encryption, forward secrecy (ECDHE), built-in replay/framing protection, zero custom crypto framing, standard Android `network_security_config.xml` compatibility (`cleartextTrafficPermitted="false"`). | **Lightweight if using platform `HttpsURLConnection`/`SSLSocket`:** 0 new dependencies (avoid heavy TLS bundles); small RAM overhead (~1–2 MB session buffers). OkHttp (commented out in `app/build.gradle.kts:136`) adds larger DEX footprint (~500 KB–1 MB before R8) — evaluate before choosing. **Check API 24 TLS 1.3 availability** (TLS 1.2 guaranteed on API 24+; TLS 1.3 native on API 29+). | Requires **modifying frozen Owner app** to replace raw `ServerSocket` HTTP with TLS server socket (e.g., `SSLServerSocket`) and cert-generation/pinning flow. Needs careful local-CA or cert-pinning rotation plan. |
| **Option C: Hybrid Transitional (TLS 1.2/1.3 + App-Layer Signed Envelope or Audited AEAD Inside TLS)** | Wrap Owner's v2 AEAD framing inside TLS, or use TLS transport + detached HMAC/signature over critical financial payloads (`saleId`, `grandTotalMinor`, `businessId`). | Defense-in-depth; eliminates raw cleartext HTTP framing risk while preserving payload-level non-repudiation. | Higher CPU/memory cost on 2 GB RAM devices (double encryption if AEAD inside TLS); extra code complexity. | Slows Phase C; double-encryption redundant unless compliance requires end-to-end signed receipts beyond transport security. |

### Open Technical Requirements Regardless of Option Selected
1. **Strict Payload Caps:** Max header size (e.g., 8 KB), max request body (e.g., 1 MB), strict socket read/connect timeouts (e.g., 5 s connect / 15 s read), max concurrent connections on Owner host (bounded for ~2 GB RAM devices).
2. **Android Network Security:** Keep `android:usesCleartextTraffic="false"` globally (or explicit `network_security_config.xml` blocking cleartext on all non-loopback domains); never bypass `X509TrustManager` with trust-all code.
3. **Replay Protection:** Unique nonce/counter or TLS sequence + bounded `sentAtEpochMs` skew check + server-side `idempotencyKey` deduplication.
4. **LAN Discovery Security:** Pairing must NEVER trust an unauthenticated mDNS/broadcast responder — always pin Owner public key/cert fingerprint via out-of-band QR or verified short-lived pairing code (`C01`).
5. **Audit Gate:** Option A **cannot** be approved without direct line-by-line cryptographic audit of `LanSecureChannel.kt` and fuzz/boundary testing of its HTTP parser.

**Pending Approval (`D-01`):** Security Lead + Principal Architect recommend **Option B (TLS 1.2+ with pinned cert)**; Owner freeze exception & **Business Owner** sign-off required to decide Option A vs B vs C.

---

## 3. Authentication & Session Lifecycle / TTL (`C03`) — Decision `D-02` & `D-03`

**Decision Category:** **Technical + Security + Operational Policy**

### Why the Current Conflict Occurs
Owner's `LanSecureChannel.kt` enforces a **15-minute session TTL**, whereas Cashier has **no hardcoded TTL** (`UnspecifiedOwnerSessionPolicy`) and checks `expiresAtEpochMs` fail-closed during `verifyActiveSession()` (`MainActivity.kt:95`), `BusinessIdentityVerifier.verifyForSync()` (`OwnerConnectionModels.kt:209`), and `RoomSaleRepository.finalizeCashSale()` (`SaleFinalizerRepository.kt:130`).
If Cashier blindly applies a 15-minute TTL to `CashierSession.expiresAtEpochMs`, a busy restaurant cashier would be **logged out and blocked mid-checkout every 15 minutes** (or whenever the Owner phone sleeps / leaves Wi-Fi)!

### Proposed 3-Tier Identity & TTL Separation (Option Comparison)

| Option | Channel Session TTL (`LanSecureChannel`) | Cashier Login Session TTL (`CashierSession`) | Device Pairing Credential | Operational Impact |
|---|---|---|---|---|
| **Option 1: Single 15-min TTL for Everything** | 15 min | 15 min (hard logout) | Long-lived | **Poor UX / High disruption:** Blocks checkout every 15 min, especially offline. |
| **Option 2 (Recommended Candidate): Decoupled 3-Tier TTL** | **15 min** (keeps Owner `LanSecureChannel.kt` unchanged) with silent re-handshake using paired device key | **Configurable by Business Owner** (e.g., idle lock 15–60 min OR shift-bound 8–12 h, never expiring mid-tender on an already-started sale) | Long-lived until explicitly revoked/unpaired on Owner or Cashier | Preserves 15-min LAN cryptographic freshness *and* keeps offline POS reliable for real restaurant shifts. |
| **Option 3: Short-Lived Bearer + Refresh Token** | 15 min access token | Refresh token valid for shift / day (requires LAN reachability to refresh) | Long-lived | Good security on always-online Wi-Fi, risky if Owner device leaves venue temporarily. |

### Credential Exchange & Offline Policy (`D-03` — Open)
- **Must decide:** How does a Cashier authenticate initially and offline?
  - Online-only PIN check via Owner encrypted channel (fails offline after reboot/logout).
  - *OR* Owner pushes salted PBKDF2-HMAC-SHA256 verifier hash (`PinHashVerifier.kt`) encrypted in Keystore to paired Cashier for offline shift sign-in (with revocation check on next sync).
- **Brute-force protection:** Must define max failed PIN attempts and cooldown duration (currently unspecified on Cashier `LoginScreen` / `SessionManager`).
- **Session Revocation:** When Owner deactivates a cashier or revokes a device, Cashier must clear session/pairing immediately on the next `AuthFailed` / `PAIRING_REJECTED` response while preserving unsynced finalized sales safely.

---

## 4. Pairing, Discovery & Tenant Isolation (`C01`, `C04`) — Decisions `D-04` & `D-05`

**Decision Category:** **Technical + Security + Operational**

- **Pairing Mechanism Options (`D-04`):**
  1. **QR Code Scan + Short-Lived One-Time Code:** Fastest for restaurant staff, pins IP/port + Owner cert/pubkey fingerprint + `businessId` + 2–5 min nonce. *Size/Camera note:* Cashier currently has CameraX commented out (`app/build.gradle.kts:96-99`) — adding QR scanning adds significant APK size; consider zero-dependency manual 6–8 digit pairing code + IP entry *or* lightweight ZXing-free Android ML Kit/intent evaluation before approving CameraX.
  2. **Manual Owner IP/Port + One-Time Pairing Code + Fingerprint Verification:** Zero camera permission, **0 new dependencies**, works on 2 GB RAM devices without camera hardware. Slight manual-entry UX cost.
  3. **mDNS (`NsdManager` — built into Android SDK) + Manual Pairing Code:** Zero new dependencies, discovers Owner LAN endpoint automatically, requires manual code confirmation + pinned key to prevent spoofing.
- **Multi-Branch Scope (`D-05`):** Confirm whether `C04` v1.0 is single-store (`businessId` only) or multi-branch (`businessId` + `branchId`).

---

## 5. Offline Queue, Sync Trigger & Conflict Recovery (`C09`) — Decision `D-06`

**Decision Category:** **Technical + Operational**

- **Cashier Baseline (Ready):** `sync_outbox` (`UNIQUE idempotencyKey`), `Mutex`, `batchSize = 20`, `maxAttempts = 5`, `30 s -> 15 min` integer exponential backoff, `staleInProgressMs = 120_000L` recovery, zero continuous polling.
- **Open Decisions Required From Owner / Operations:**
  1. **Upload Granularity:** Single-sale endpoint (`POST /sales`) vs batch endpoint (`POST /sales/batch`, max 20 items, per-item acks). Batch reduces TLS/AEAD round trips on 2 GB RAM phones and flaky Wi-Fi.
  2. **Auto-sync Trigger Policy:** Manual "Sync Now" only vs opportunistic foreground sync (on sale finalize + app resume when paired & on Wi-Fi, zero background polling) vs `WorkManager` periodic sync (adds dependency + battery overhead — avoid unless strictly required).
  3. **Max-Attempt Escalation:** What happens operationally when a sale exceeds `maxAttempts = 5` or receives `SaleSyncAck.Rejected`? Needs explicit admin resolution runbook (export diagnostic bundle without secrets, reconcile on Owner, never silently drop finalized sales).
  4. **Clock Skew Handling:** Both apps use `System.currentTimeMillis()`. Define max acceptable clock skew (e.g., ±5 min for replay nonces; NEVER reject a legitimate historical offline sale solely because the Cashier battery died and clock drifted — flag `clientCreatedAtEpochMs` + `serverReceivedAtEpochMs`).
  5. **Owner Reference Storage:** Decide whether Cashier should add `ownerReference: String?` (Room v6) to persist the authoritative reference returned inside `SaleSyncAck.Accepted` / `DuplicateAccepted`.

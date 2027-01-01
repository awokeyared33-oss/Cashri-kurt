# Kurt & Jambo LAN v2 Customer Menu CMS Protocol Specification

Extracted from live Owner source: `OwnerSyncServer.kt`, `OwnerLanV2Protocol.kt`, `LanSecureChannel.kt`, `SyncSecurityManager.kt`, `CatalogSyncTracker.kt`, `SmartBusinessLanSyncBridge.kt`, `ProductImageStore.kt`, and `SmartBusinessRepository.kt`.

---

## 1. Live Owner HTTP Endpoints (Default Port `8089`)

### Unencrypted Liveness Endpoint
| Method & Path | Purpose | Notes |
| --- | --- | --- |
| `GET /api/status` or `GET /api/discovery` | Owner liveness & capability probe | Returns `status`, `role`, `protocolVersion`, `cipherSuite`, `businessId`, `keyThumbprint`, `catalogVersion`, `imagesVersion`, `recoveryInProgress`, `serverTimestamp`. **Does NOT include `menuCmsVersion`.** |

### Encrypted LAN v2 Endpoints (`POST` only)
| Method & Path | Auth State | Purpose |
| --- | --- | --- |
| `POST /api/v2/handshake/init` | Public (rate-capped by active challenges) | Issues 60 s challenge nonce + server ephemeral P-256 public key + server ECDSA signature |
| `POST /api/v2/register/complete` | Ephemeral ECDH (`domain = "REGISTER"`) + QR pairing nonce | Registers Cashier device as `PENDING` (requires manual Owner approval; PIN forbidden) |
| `POST /api/v2/handshake/complete` | Ephemeral ECDH + pinned device ECDSA signature | Establishes 15 min encrypted session (`sessionId`) |
| `POST /api/v2/handshake/refresh` | Active session + fresh ephemeral ECDH + ECDSA signature | Rotates `sessionId` and traffic keys before expiry; fails closed on any error |
| `POST /api/v2/sync/state` | Active encrypted session | **Lightweight version check including `menuCmsVersion` & `hasMenuCmsChanges`** |
| `POST /api/v2/catalog` | Active encrypted session | POS products, categories (uses CMS categories if present), financial policy, optional tables |
| `POST /api/v2/products/image` | Active encrypted session | **Download-only** chunked product image fetch (128 KiB default, 256 KiB max) |
| `POST /api/v2/transactions/push` | Active encrypted session + ECDSA batch signature | Cashier → Owner sales upload |
| `POST /api/v2/auth/cashier/verify` | Active encrypted session | Staff ID & PIN verification |
| `POST /api/v2/smartbusiness/tables` | Active encrypted session | Dining tables sync (QR secrets only when `includeQrSecrets = true`) |
| `POST /api/v2/smartbusiness/staff` | Active encrypted session | Staff directory (no PINs/hashes) |
| `POST /api/v2/smartbusiness/qr-orders/sync` | Active encrypted session | QR order reconciliation |
| `POST /api/v2/smartbusiness/menu-cms` | Active encrypted session | **Customer Menu CMS snapshot sync** (config, banners, categories, item metadata) |
| `POST /api/v2/smartbusiness/menu-cms/asset` | Active encrypted session | **Download-only chunked CMS asset download** (logo, cover, banner images) |

### Disabled Legacy Endpoints
`POST /api/auth/challenge`, `POST /api/auth/verify`, `POST /api/register`, `GET /api/catalog`, `POST /api/transactions/push` return **HTTP `426`** unless `allowLegacyPlaintextV1 = true` (default `false`).

---

## 2. Transport Framing, Limits & Timeouts

From `OwnerSyncServer.kt` & `LanSecureChannel.kt`:

- `PROTOCOL_VERSION = 2`
- `CIPHER_SUITE = "ECDH-P256-HKDF-SHA256-AES-256-GCM"`
- HTTP limits:
  - `MAX_HEADER_LINE_BYTES = 4096` (4 KiB)
  - `MAX_TOTAL_HEADER_BYTES = 16384` (16 KiB)
  - `MAX_HEADER_COUNT = 50`
  - `MAX_BODY_BYTES = 1_048_576` (1 MiB)
  - Duplicate/negative/overflow `Content-Length` rejected with `400`
  - `SOCKET_READ_TIMEOUT_MS = 10_000`
  - `WORKER_CORE_POOL_SIZE = 2`, `WORKER_MAX_POOL_SIZE = 4`, `WORKER_QUEUE_CAPACITY = 8`
- Frame limits:
  - `MAX_PLAINTEXT_JSON_BYTES = 700_000`
  - `MAX_CIPHERTEXT_B64_CHARS = 960_000`
  - `MAX_ACTIVE_CHALLENGES = 64`
  - `MAX_ACTIVE_SESSIONS = 64`
  - `CHALLENGE_TTL_MS = 60_000` (60 s)
  - `SESSION_TTL_MS = 900_000` (15 min)
  - `SESSION_REFRESH_RECOMMEND_WINDOW_MS = 180_000` (3 min)
  - `MAX_TIMESTAMP_SKEW_MS = 300_000` (±5 min)
  - `MAX_SEEN_FRAME_NONCES_PER_SESSION = 128`

---

## 3. Cryptography & Authentication Requirements

1. **Device Identity Keys:** Persistent NIST P-256 (`secp256r1`) EC keypair stored in `AndroidKeyStore` (alias `KurtJumbo_DeviceIdentityKey_v1`). Signatures use `SHA256withECDSA` over Base64 `NO_WRAP`.
2. **Pairing QR Format (`kurtjumbo://pair?...`):**
   - Query params: `v=2`, `biz`, `role`, `dev`, `host`, `port`, `pk`, `n` (one-time 5-min pairing nonce), `exp`.
   - Owner PIN is **never** included and **rejected** over the network (`400`).
   - Owner must manually approve the device (`PENDING` → `APPROVED`).
3. **Session Key Agreement (`ECDH` + `HKDF-SHA256`):**
   - Strictly validates both static and ephemeral keys lie on NIST P-256 (`validateNistP256PublicKey`).
   - Initial handshake salt: `SHA-256("$challengeNonce|$ownerEphemeralPublicKeyB64|$cashierEphemeralPublicKeyB64")`.
   - Refresh salt: `SHA-256("V2_REFRESH|$oldSessionId|$refreshNonce|$serverNonce|$ownerEphemeralPublicKeyB64|$cashierEphemeralPublicKeyB64")`.
   - HKDF info: `"KJ-LAN-v2|$domain|$sessionId|$deviceId|$businessId"` (`domain = "REGISTER"`, `"HANDSHAKE_REPLY"`, or `"TRAFFIC"`).
   - Output length: **72 bytes** = `c2sKey(32) || s2cKey(32) || c2sIvPrefix(4) || s2cIvPrefix(4)`.
4. **AES-256-GCM Frame Encryption (`SecureFrameEnvelope`):**
   - Cipher: `AES/GCM/NoPadding`, 128-bit auth tag.
   - IV (12 bytes / 96 bits): `prefix4 || seq64` (big-endian `Long`, strictly `seq > 0` and strictly increasing per direction).
   - AAD (UTF-8 bytes):
     `"KJ-LAN-v2|$direction|$sessionId|$deviceId|$businessId|$endpoint|$seq|$frameNonce"`
     where `$direction` is `"C2S"` (Cashier → Owner) or `"S2C"` (Owner → Cashier).
   - `frameNonce`: 16 random bytes Base64 `NO_WRAP` (length 12–128 chars accepted). Never reuse within a session.
5. **Signature Payloads:**
   - Server `handshake/init`: `"$nonce|$timestamp|$businessId|$serverEphemeralPublicKey"`
   - Client `register/complete` outer: `"V2_REG|$challengeNonce|$deviceId|$businessId|$clientEphemeralPublicKey|$frameNonce|$ciphertextB64"`
   - Client `register/complete` inner: `"$deviceId|$businessId|$cashierName"`
   - Client `handshake/complete`: `"V2_AUTH|$challengeNonce|$deviceId|$businessId|$serverEphemeralPublicKey|$clientEphemeralPublicKey"`
   - Client `handshake/refresh`: `"V2_REFRESH_REQ|$oldSessionId|$refreshNonce|$deviceId|$businessId|$clientTimestamp|$clientEphemeralPublicKey"`
   - Server `handshake/refresh`: `"V2_REFRESH_RES|$oldSessionId|$newSessionId|$refreshNonce|$serverNonce|$deviceId|$businessId|$serverTimestamp|$sessionExpiresAtMs|$clientEphemeralPublicKey|$serverEphemeralPublicKey"`
6. **Replay Defense:**
   - `seq` must be strictly greater than `lastC2sSeq` on every frame.
   - `frameNonce` must not appear in the bounded 128-entry FIFO cache.
   - Replay window advances **only after** GCM tag verification succeeds.

---

## 4. Business ID & Asset-Key Validation

1. **Business ID Regex:** `^[A-Za-z0-9_-]{6,64}$` (`SyncSecurityManager.BUSINESS_ID_REGEX`).
2. **Every request validates `businessId` at three layers:**
   - Outer `SecureFrameEnvelope.businessId == session.businessId == SyncSecurityManager.getBusinessId()`
   - Inner DTO `req.businessId == session.businessId` and `req.deviceId == session.deviceId`
   - Bridge/store queries filter strictly by exact `businessId` (`SmartBusinessDatabase.computeDbFileName` hashes `businessId` to an isolated `kj_smart_biz_<sha256_16>.db`).
3. **CMS Asset Key Format:**
   - `cmsAssetPrefix(businessId) = "cms_" + first_4_bytes_hex(SHA-256(businessId.trim()))` (8 lowercase hex chars, e.g., `cms_a1b2c3d4`).
   - Logo key: `"${prefix}_logo"`
   - Cover key: `"${prefix}_cover"`
   - Banner key: `"${prefix}_b_${cleanBannerId}"` where `cleanBannerId = bannerId.replace(Regex("[^A-Za-z0-9_-]"), "").take(16).ifBlank { "default" }`.
   - Validation on Owner (`isAllowedCmsAssetKey`): must match `^[A-Za-z0-9_.-]{1,80}$` (no `..`, `/`, `\`, `\0`) **AND** start with `"${prefix}_"`.
   - Product image keys are simply `productId` and are fetched from `POST /api/v2/products/image` (NOT `/menu-cms/asset`).

---

## 5. `menuCmsVersion` Synchronization Logic

- Tracked by `CatalogSyncTracker` in SharedPreferences `kurt_jumbo_sync_versions`.
- Persists monotonic `menu_cms_version: Long`.
- **Every `ChangeDomain.MENU_CMS` event increments BOTH `catalogVersion` and `menuCmsVersion` by `1`.**
- Owner increments `menuCmsVersion` on:
  - `saveMenuDetail`, `saveMenuItemFull`, `deleteMenuItemSafely`
  - `saveMenuConfig` (also bumps `SETTINGS` and `config.contentVersion`)
  - `saveMenuBanner`, `toggleBannerEnabled`, `moveBannerOrder`, `deleteMenuBanner`
  - `saveMenuCategory`, `toggleCategoryVisibility`, `moveCategoryOrder`, `deleteCustomCategory` (also bumps `CATEGORY`)
  - `saveCmsAssetBytes` (logo/cover/banner), `removeCmsAsset`
  - `saveProductImageFromUri`, `removeProductImage` (Note: `ProductImageStore` also bumps `IMAGE` + `PRODUCTS` internally)
  - Business recovery activation
- **Delta short-circuit on Owner (`POST /api/v2/smartbusiness/menu-cms`):**
  - If `!req.includeUnchanged && req.sinceMenuCmsVersion > 0L && req.sinceMenuCmsVersion == snap.menuCmsVersion`:
    Owner returns `upToDate = true`, `config = null`, and empty `banners`, `categories`, `itemDetails`.
  - **Otherwise** (including when `includeUnchanged = true`, or `sinceMenuCmsVersion == 0L`, or version changed):
    Owner returns the **full snapshot** (`upToDate = false`) for `session.businessId`.
- **Important Caveat:** `menuCmsVersion` is a single global counter on Owner (not per-business). After switching active business on Owner or recovering from backup, Cashier should pass `sinceMenuCmsVersion = 0L` (or `includeUnchanged = true`) if `businessId` changed or if any local table is empty. Also note that `saveMenuConfig` checks `logoImageId`/`coverImageId` against `ProductImageStore` metadata when building the snapshot.

---

## 6. Exact End-to-End Synchronization Sequence

```text
1. GET /api/status
   - Verify status == "ONLINE", role == "OWNER", protocolVersion == 2
   - Verify businessId matches paired Owner businessId
   - If recoveryInProgress == true -> pause and retry later
   - Compute initial clockOffsetMs = serverTimestamp - System.currentTimeMillis()

2. POST /api/v2/handshake/init   (empty body)
   - Verify serverSignature using pinned Owner public key
   - Check nonce & serverEphemeralPublicKey (must be valid NIST P-256)

3. [First time only] POST /api/v2/register/complete
   - Include one-time pairingNonce from QR code (NO PIN)
   - Wait for Owner to approve device manually

4. POST /api/v2/handshake/complete
   - Generate fresh client ephemeral P-256 keypair, sign V2_AUTH payload
   - Decrypt reply under HANDSHAKE_REPLY keys -> save sessionId & sessionExpiresAtMs
   - Derive TRAFFIC keys (c2sSeq starts at 1, s2cSeq starts at 1)
   - Update clockOffsetMs from response.clockOffsetMs

5. POST /api/v2/sync/state   (encrypted SecureFrameEnvelope)
   - Send lastKnownCatalogVersion, lastKnownProductsVersion, lastKnownCategoriesVersion,
     lastKnownImagesVersion, lastKnownSettingsVersion, lastKnownTablesVersion,
     lastKnownMenuCmsVersion
   - Check recoveryInProgress -> if true, pause & retry
   - Check refreshRecommended -> if true, call step 8 (/api/v2/handshake/refresh)
   - If hasCatalogChanges or hasProductChanges or hasCategoryChanges -> sync /api/v2/catalog
   - If hasMenuCmsChanges -> proceed to step 6
   - Note: Owner also sends deletedProductIds so Cashier can remove stale product metadata/images

6. POST /api/v2/smartbusiness/menu-cms   (encrypted)
   - Send sinceMenuCmsVersion = lastSyncedMenuCmsVersion, includeUnchanged = false
     (use includeUnchanged = true on first sync or manual full refresh)
   - If upToDate == true -> done with metadata
   - If upToDate == false:
       - Upsert config (if non-null), replace/reconcile banners, categories, itemDetails
       - Delete local banners/categories/itemDetails no longer in snapshot for that businessId
       - Persist menuCmsVersion ONLY AFTER DB commit succeeds

7. Download Changed Images (chunked, sequential per asset)
   - Compare local (imageId, version, sha256) against snapshot values:
     a) Config logo: if logoAssetKey is non-empty -> POST /api/v2/smartbusiness/menu-cms/asset
        (if logoAssetKey is empty and logoImageId is empty -> delete local logo)
     b) Config cover: if coverAssetKey is non-empty -> POST /api/v2/smartbusiness/menu-cms/asset
        (if coverAssetKey is empty and coverImageId is empty -> delete local cover)
     c) Each banner: if assetKey is non-empty -> POST /api/v2/smartbusiness/menu-cms/asset
        (if assetKey is empty and imageId is empty -> delete local banner image)
     d) Each itemDetail / product: POST /api/v2/products/image (using productId, NOT assetKey)
   - Chunk loop:
       - Start offsetBytes = 0, maxChunkBytes = 131072 (128 KiB; max 262144 / 256 KiB)
       - First response gives imageId, totalSizeBytes, sha256, version, mimeType
       - Pass imageId on subsequent chunks to detect mid-download replacement (409)
       - Base64.decode(dataB64, NO_WRAP) -> append to temp file
       - Repeat with offsetBytes = nextOffsetBytes while hasMore == true
       - Verify final byte length == totalSizeBytes AND SHA-256 == sha256 before atomic rename!

8. POST /api/v2/handshake/refresh   (encrypted under OLD session)
   - Send when SyncStateResponseDto.refreshRecommended == true (within 3 min of expiry)
   - Generate fresh client ephemeral P-256 keypair & refreshNonce (16..128 printable non-'|' chars)
   - Decrypt reply under OLD session, verify serverSignature, install NEW sessionId + NEW keys,
     reset c2sSeq = 1, s2cSeq = 1, zeroize old keys.
   - On ANY failure, Owner closes old session -> run full handshake (steps 2 & 4).
```

---

## 7. Image Upload vs. Download Clarification

- **Owner-local upload:** Owner saves CMS logo/cover/banner images locally via `SmartBusinessRepository.saveCmsAssetFromUri()` → `saveCmsAssetBytes()` → `ProductImageStore.saveOrReplaceProductImage()`.
  - Hard cap: `2 MiB` (`2,097,152` bytes).
  - Format check: **magic bytes only** (`JPEG: FF D8 FF`, `PNG: 89 50 4E 47 0D 0A 1A 0A`, `WebP: RIFF....WEBP`).
  - Atomically written via temp file + rename inside app-private `files/media/product_images/`.
- **LAN v2 network transfer:** **Strictly Owner → Cashier download-only.** Cashier must NOT attempt to push CMS images to Owner.
- **Customer QR Menu serving (if Cashier hosts QR menu):** See `07_CMS_IMAGE_AND_ASSET_HANDLING.txt` for `GET /api/qr/v1/menu/asset/<assetKey>?biz=<businessId>` and `GET /api/qr/v1/menu/image/<productId>?biz=<businessId>`.

---

## 8. HTTP Status & Error Code Matrix

| HTTP | `code` (if present) | Meaning | Cashier Action |
| --- | --- | --- | --- |
| `400` | `INVALID_ASSET_REQUEST` / `INVALID_IMAGE_REQUEST` / `INVALID_PRODUCT_ID` | Bad JSON, unsupported protocol version, negative offset, unsafe key | Fix payload / log; do not tight-loop retry |
| `401` | `SESSION_EXPIRED` | Unknown or expired session | Run full handshake (`/handshake/init` → `/handshake/complete`) |
| `401` | `CLOCK_SKEW_EXCEEDED` | Client clock outside ±5 min (`serverTimestamp` included) | Update `clockOffsetMs` from `serverTimestamp` and retry |
| `401` | `CHALLENGE_INVALID` / `CHALLENGE_EXPIRED` | Replayed or expired handshake challenge | Restart `/handshake/init` |
| `401` | `REAUTH_REQUIRED` / `REFRESH_REPLAY_DETECTED` | Refresh rejected; old session closed | Zeroize old keys; run full handshake |
| `401` | (no code) | Bad GCM tag, replayed `seq`, or replayed `frameNonce` | Re-sync seq or start fresh handshake |
| `403` | `INVALID_ASSET_KEY` | Key doesn't match `cms_<bizhash>_` or contains unsafe chars | Verify `businessId` & key helper derivation |
| `403` | (no code) | `businessId` mismatch, `deviceId` mismatch, unapproved/revoked device, unpinned key | Stop syncing; prompt Owner approval or re-pair |
| `404` | `IMAGE_NOT_FOUND` / `IMAGE_REMOVED` / `IMAGE_FILE_MISSING` / `PRODUCT_NOT_FOUND` / `STORAGE_UNAVAILABLE` | Asset missing or removed (tombstone) | Delete stale local copy if `IMAGE_REMOVED`; skip if missing |
| `409` | `ASSET_REPLACED` (CMS) / `IMAGE_REPLACED` (Product) | Image changed mid-download (`currentImageId`, `currentVersion` returned) | Abort temp file, re-fetch CMS/catalog metadata, restart from offset `0` |
| `416` | `RANGE_NOT_SATISFIABLE` | `offsetBytes > totalSizeBytes` (`totalSizeBytes` returned) | Abort temp file, restart download from offset `0` |
| `426` | (no code) | Called disabled legacy plaintext v1 endpoint | Switch to `/api/v2/*` |
| `429` | (no code) | Too many pairing attempts or handshake challenges | Exponential backoff |
| `503` | `RECOVERY_IN_PROGRESS` | Owner DB recovery running (`retryable: true`) | Pause sync & retry later (pairing preserved) |
| `503` | `SMART_BUSINESS_UNAVAILABLE` | Owner CMS bridge not attached | Surface status & retry later |
| `503` | (no code) | Worker pool overloaded or session cap reached | Retry with backoff |

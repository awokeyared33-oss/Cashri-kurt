# Cashier CMS Integration Checklist & Edge Cases

## Pre-Flight Verification
- [ ] Confirm Cashier speaks **`PROTOCOL_VERSION = 2`** (`ECDH-P256-HKDF-SHA256-AES-256-GCM`) — legacy plaintext v1 returns HTTP `426`.
- [ ] Confirm Cashier does **NOT** implement against `SyncContractV2Models.kt` (inactive/unwired on Owner).
- [ ] Confirm Cashier uses exact `cmsAssetPrefix(businessId)` derivation (`"cms_" + first_4_bytes_hex(SHA-256(businessId.trim()))`).
- [ ] Confirm Cashier validates `businessId` matches `^[A-Za-z0-9_-]{6,64}$` and equals the paired Owner `businessId` on every response.
- [ ] Confirm Cashier never sends Owner PIN over the network during `/api/v2/register/complete`.

## Sync & Persistence Checklist
- [ ] Call `GET /api/status` first to check `protocolVersion == 2`, `businessId`, `recoveryInProgress`, and initial `clockOffsetMs`. (Remember: `menuCmsVersion` is **not** in `/api/status`.)
- [ ] Call encrypted `POST /api/v2/sync/state` with `lastKnownMenuCmsVersion`; check `hasMenuCmsChanges`, `recoveryInProgress`, `refreshRecommended`, and `deletedProductIds`.
- [ ] Proactively call `POST /api/v2/handshake/refresh` when `refreshRecommended == true` (within 3 min of session expiry). On any refresh error, zeroize old session keys and run a full handshake.
- [ ] Call `POST /api/v2/smartbusiness/menu-cms` with `sinceMenuCmsVersion` and `includeUnchanged = false`.
- [ ] Pass `sinceMenuCmsVersion = 0L` (or `includeUnchanged = true`) on first install, after `businessId` switch, or if local CMS tables are empty.
- [ ] Persist `config`, `banners`, `categories`, and `itemDetails` atomically in a Room transaction, deleting local rows absent from a full (`upToDate == false`) snapshot for that `businessId`.
- [ ] Persist `lastKnownMenuCmsVersion = response.menuCmsVersion` **only after** the Room transaction commits cleanly.

## Image & Asset Edge Cases
- [ ] Use `POST /api/v2/smartbusiness/menu-cms/asset` for `logoAssetKey`, `coverAssetKey`, and banner `assetKey` only.
- [ ] Use `POST /api/v2/products/image` for product photos (keyed by `productId`).
- [ ] Never attempt to upload CMS images from Cashier to Owner over LAN v2 (download-only).
- [ ] Enforce `MAX_IMAGE_BYTES = 2 MiB`, `DEFAULT_CHUNK_BYTES = 128 KiB`, `MAX_CHUNK_BYTES = 256 KiB` (safe for 2 GB RAM devices and `700 KB` GCM plaintext cap).
- [ ] Verify JPEG/PNG/WebP magic bytes, total byte length == `totalSizeBytes`, and SHA-256 == `sha256` before atomic temp-file rename.
- [ ] On HTTP `409` (`ASSET_REPLACED` / `IMAGE_REPLACED`): discard temp file, re-fetch CMS/catalog metadata, restart download at `offsetBytes = 0`.
- [ ] On HTTP `416` (`RANGE_NOT_SATISFIABLE`): discard temp file, restart download at `offsetBytes = 0`.
- [ ] On HTTP `404` (`IMAGE_REMOVED`): delete stale local image file and clear metadata.
- [ ] If `assetKey` and `imageId` are both empty in the CMS snapshot, delete the corresponding local image file.

## Error & Operational Handling
- [ ] `401 CLOCK_SKEW_EXCEEDED`: adjust `clockOffsetMs = response.serverTimestamp - System.currentTimeMillis()` and retry.
- [ ] `401 SESSION_EXPIRED` / `REAUTH_REQUIRED` / `REFRESH_REPLAY_DETECTED`: zeroize session keys and re-run `/handshake/init` → `/handshake/complete` (do **not** clear pairing).
- [ ] `403`: stop syncing and inspect (`businessId` mismatch, `INVALID_ASSET_KEY`, unapproved/revoked device, unpinned key).
- [ ] `429` / `503`: back off and retry later (`RECOVERY_IN_PROGRESS` preserves pairing).

## Security Invariants
- [ ] Store downloaded images strictly in app-private storage (`files/media/product_images/`), never public storage.
- [ ] Validate every `assetKey` / `productId` against `^[A-Za-z0-9_.-]{1,80}$` (reject `..`, `/`, `\`, `\0`) and verify canonical directory prefix before reading or writing.
- [ ] CMS payloads never contain QR signing secrets, staff PINs, PBKDF2 hashes, Owner TIN, or product `costPrice`.
- [ ] Never log decrypted session keys, nonces, or signatures.

# Kurt & Jambo — Cashier Owner-V6 CMS Integration Handoff

This package contains the **exact, unmodified source code excerpts and wire-protocol specification** extracted from the live **Kurt & Jambo Owner** Android project (`com.aistudio.aurorapos.kvzqjm`, `versionName = 3.0.0`, `versionCode = 3`) so the **Cashier** workspace can implement full Customer Menu CMS synchronization compatibility.

> **Important Version Clarification (Factual Source Inspection)**
> - There is **no** literal `"v6"` schema or protocol identifier inside the live Owner `smartbusiness/` or `sync/` source files (the only `v6` matches are `IPv6`).
> - Live Owner database and protocol versions are:
>   - **LAN Sync Protocol:** `PROTOCOL_VERSION = 2` (`ECDH-P256-HKDF-SHA256-AES-256-GCM`), served over TCP port `8089`.
>   - **Owner POS Database (`AuroraDatabase`):** Room `version = 10` (27 tables, untouched by CMS).
>   - **Per-Business Smart Business Database (`SmartBusinessDatabase`):** Room `version = 3` (adds `customer_menu_config`, `customer_menu_banners`, `customer_menu_categories`, and CMS columns on `menu_item_details`).
>   - **Business Registry Database (`SmartBusinessRegistryDatabase`):** Room `version = 1` (device-local registry only).
> - `SyncContractV2Models.kt` exists in the repo but is **NOT** wired to the live LAN v2 endpoints (`OwnerLanV2Protocol.kt:32-33`). Do not implement against it.
> - **Image Transfer Direction:** On LAN v2, CMS assets (logo, cover, banners) and product images are **download-only (Owner → Cashier)** via chunked `POST /api/v2/smartbusiness/menu-cms/asset` and `POST /api/v2/products/image`. There is **no** LAN v2 image upload endpoint.

---

## Contents of `CASHIER_OWNER_V6_CMS_HANDOFF/`

| File | Description | What To Do In Cashier Workspace |
| --- | --- | --- |
| `00_README_AND_FILE_COPY_GUIDE.md` | Package overview, version facts, and manual copy guide | **Read first** (reference only) |
| `01_LAN_V2_CMS_PROTOCOL_SPEC.md` | Exact endpoints, sync sequence, auth/encryption, `menuCmsVersion` logic, `businessId` rules, error matrix | **Implement against** (reference spec) |
| `02_OWNER_LAN_V2_PROTOCOL_SOURCE.txt` | Verbatim `OwnerLanV2Protocol.kt` handlers & `OwnerSyncServer.kt` routing/status/limits | **Reference only** (server-side Owner code; mirror request/response framing on Cashier client) |
| `03_CMS_AND_SYNC_DATA_MODELS.txt` | Verbatim Moshi `@JsonClass(generateAdapter = true)` DTOs from `SyncPayloadModels.kt` | **Copy / Adapt into Cashier** (`com.example.sync` or Cashier's matching package) |
| `04_SMART_BUSINESS_CMS_BRIDGE_SOURCE.txt` | Verbatim `SmartBusinessLanSyncBridge.kt` CMS snapshot builder, category sync, & asset-key guard | **Reference only** (shows exact Owner field population & `isAllowedCmsAssetKey` check) |
| `05_CMS_ENTITIES_AND_SCHEMA.txt` | Verbatim CMS Room entities, DAOs, and `SmartBusinessDatabase` v2→v3 migration | **Copy / Adapt into Cashier** (if Cashier mirrors CMS tables locally in Room) |
| `06_MENU_CMS_VERSION_TRACKING.txt` | Verbatim `CatalogSyncTracker.kt` & Owner `SmartBusinessRepository.kt` CMS key helpers and mutation triggers | **Reference / Adapt** (`cmsAssetPrefix`/`cmsLogoAssetKey`/`cmsCoverAssetKey`/`cmsBannerAssetKey` helpers are useful on Cashier) |
| `07_CMS_IMAGE_AND_ASSET_HANDLING.txt` | Verbatim `ProductImageStore.kt`, Owner CMS asset save/remove methods, and QR server asset-serving routes | **Copy / Adapt** (`ProductImageStore` magic-byte checks, 2 MiB cap, SHA-256, chunk sizes, and QR serving logic if Cashier hosts local QR menu) |
| `08_CRYPTO_AUTH_AND_BUSINESS_ID_SECURITY.txt` | Verbatim `LanSecureChannel.kt`, `SyncSecurityManager.kt`, and `RemotePairingRateLimiter.kt` | **Copy / Adapt** (`LanSecureChannel` and `SyncSecurityManager` are shared crypto/validation primitives; `RemotePairingRateLimiter` is Owner-side reference) |
| `09_CHECKLIST_AND_EDGE_CASES.md` | Cashier implementation checklist, edge cases (`409`, `416`, `401`, `426`, `429`, `503`), and security rules | **Use for QA / Verification** (reference only) |

---

## Which Files To Manually Copy Into Cashier

Copy/adapt these **client-compatible Kotlin components** from the `.txt` files into your Cashier project (keeping package names aligned with your Cashier codebase and ensuring Moshi + Room + Kotlin dependencies match):

1. **DTOs (required)** — from `03_CMS_AND_SYNC_DATA_MODELS.txt`:
   - `SecureFrameEnvelope`, `EncryptedRegisterEnvelope`, `EncryptedHandshakeCompleteRequest`
   - `AuthChallengeResponse`, `AuthChallengeVerifyResponse`, `DeviceRegistrationRequest`, `DeviceRegistrationResponse`
   - `SessionRefreshRequestDto`, `SessionRefreshResponseDto`
   - `SyncStateRequestDto`, `SyncStateResponseDto`
   - `CatalogSyncRequestDto`, `CatalogSyncResponse`, `ProductSyncDto`, `CategorySyncDto`
   - `ProductImageChunkRequestDto`, `ProductImageChunkResponseDto`
   - `SmartBusinessMenuConfigSyncDto`, `SmartBusinessBannerSyncDto`, `SmartBusinessCategorySyncDto`, `SmartBusinessMenuItemMetaSyncDto`
   - `SmartBusinessMenuCmsSyncRequestDto`, `SmartBusinessMenuCmsSyncResponseDto`
   - `SmartBusinessAssetChunkRequestDto`, `SmartBusinessAssetChunkResponseDto`
2. **Crypto & Identity Primitives (required)** — from `08_CRYPTO_AUTH_AND_BUSINESS_ID_SECURITY.txt`:
   - `LanSecureChannel.kt` (must stay byte-for-byte compatible for ECDH P-256, HKDF-SHA256, AES-256-GCM, IV prefix+seq, and AAD strings).
   - `SyncSecurityManager.kt` (`BUSINESS_ID_REGEX`, `kurtjumbo://pair?...` parsing, P-256 signature verification, KeyStore identity key).
     - Note: Check `SyncSecurityManager.kt` references to `KurtJumboApp.instance`, `com.example.util.AppPreferencesManager`, and `com.example.security.SecurityCrypto` and wire them to Cashier's equivalents.
3. **CMS Asset Key Helpers (required)** — from `06_MENU_CMS_VERSION_TRACKING.txt`:
   - `cmsAssetPrefix(businessId)`, `cmsLogoAssetKey(businessId)`, `cmsCoverAssetKey(businessId)`, `cmsBannerAssetKey(businessId, bannerId)` — must match Owner's SHA-256 first-4-bytes (`cms_<8-hex>`) derivation exactly.
4. **Local Image Store (recommended)** — from `07_CMS_IMAGE_AND_ASSET_HANDLING.txt`:
   - `ProductImageStore.kt` — adapt `AppStorageManager` / `KurtJumboApp.instance` references to Cashier's private internal storage (`files/media/product_images/`). Keep `MAX_IMAGE_BYTES = 2 MiB`, `DEFAULT_CHUNK_BYTES = 128 KiB`, `MAX_CHUNK_BYTES = 256 KiB`, `isSafeIdentifier()`, magic-byte checks, and SHA-256 validation.
5. **Local CMS Room Entities & DAOs (recommended if Cashier persists CMS & serves Customer QR Menu offline)** — from `05_CMS_ENTITIES_AND_SCHEMA.txt`:
   - `MenuItemDetailEntity`, `CustomerMenuConfigEntity`, `CustomerMenuBannerEntity`, `CustomerMenuCategoryEntity`
   - `MenuItemDetailDao`, `CustomerMenuConfigDao`, `CustomerMenuBannerDao`, `CustomerMenuCategoryDao`
   - `SmartBusinessDatabase.MIGRATION_2_3` (reference if Cashier already has a `SmartBusinessDatabase` v2).
6. **Do NOT copy directly into Cashier (Owner server-side reference only):**
   - `OwnerLanV2Protocol.kt` & `OwnerSyncServer.kt` (`02_...txt`) — Owner HTTP server & session table.
   - `SmartBusinessLanSyncBridge.kt` (`04_...txt`) — Owner snapshot builder.
   - `CatalogSyncTracker.kt` (`06_...txt`) — Owner-authoritative version counter (Cashier only persists the last synced `menuCmsVersion` received from Owner).
   - `RemotePairingRateLimiter.kt` (`08_...txt`) — Owner-side pairing/PIN rate limiter.

---

## Security Exclusions Verified

This handoff folder contains **zero**:
- Signing keys, `debug.keystore`, `.env` files, or API keys
- Passwords, Owner PINs, staff PINs, PBKDF2 hashes, or QR signing secrets
- Customer CRM records, sales transactions, order histories, or private business data
- Unrelated Owner POS/finance/UI source files

# KJ SMART BUSINESS 3Y — CASHIER & WAITER LOCAL INTEGRATION CONTRACT (v1)

**Contract Version:** `1` (`QR_CONTRACT_VERSION = 1`)  
**Owner App Authority:** Kurt & Jumbo Owner (`com.aistudio.aurorapos.kvzqjm`)  
**Dedicated QR Ordering Port:** `8091` (`QR_ORDERING_DEFAULT_PORT`)  
**Existing Cashier LAN Sync Port:** `8089` (`OwnerSyncServer`, unchanged)  
**Discovery Service Type:** `_kjmenu._tcp.` (DNS-SD / Android `NsdManager`)  
**Cloud Requirement:** **NONE** (100% offline local Wi-Fi / Hotspot operation)

---

## 1. Network Topologies & Dynamic IP Recovery

1. **Shared Local Wi-Fi Router (Recommended):**
   - Owner, Cashier, Waiter, and customer phones join the same venue Wi-Fi SSID (internet optional/absent).
   - Owner registers DNS-SD service `_kjmenu._tcp.` with name `KJMenu-<businessIdPrefix>` and port `8091`.
   - When DHCP reassigns the Owner IP, Cashier/Waiter apps rediscover the Owner via `NsdManager` (`_kjmenu._tcp.`) and confirm identity with `GET /api/qr/v1/beacon`.
2. **Business-as-Hotspot (AP Mode):**
   - Owner device enables Android Portable Hotspot (typical gateway IP `192.168.43.1` or `192.168.x.1`).
   - Customer phones, Cashier, and Waiter connect directly to the Owner hotspot.
   - Owner displays its current bound IP/port in **Tables & QR**.
3. **Customer-to-Business / Portable Hotspot Bridge:**
   - A dedicated pocket router or secondary hotspot phone provides local LAN connectivity without mobile data.
   - Printed table QR codes may use the **host-independent deep link** format (`kjmenu://t?v=1&biz=...&tid=...&qv=...&sig=...`) so printed stickers remain valid even when IP addresses change.

---

## 2. Cryptographic Table QR Format & Anti-Tampering

Every dining table has an immutable `tableId`, a unique 256-bit `qrTokenSecret` (never transmitted), and a monotonic `qrVersion` integer.

- **Local HTTP URL Format:**
  ```text
  http://<HOST>:8091/menu?v=1&biz=<businessId>&tid=<tableId>&qv=<qrVersion>&sig=<hmacB64Url128>
  ```
- **Stable Deep-Link Format:**
  ```text
  kjmenu://t?v=1&biz=<businessId>&tid=<tableId>&qv=<qrVersion>&sig=<hmacB64Url128>
  ```
- **HMAC Signature Formula:**
  ```text
  canonical = "v1|" + businessId + "|" + tableId + "|" + qrVersion
  sig = Base64UrlNoPad(HMAC-SHA256(key = Base64UrlDecode(qrTokenSecret), data = UTF8(canonical))[0..15])
  ```
- Verification uses constant-time comparison (`MessageDigest.isEqual`).
- Any tampering with `businessId`, `tableId`, or `qrVersion`, or any table deactivation, returns **`403 Forbidden`**.
- Rotating a table's QR secret increments `qrVersion` and immediately invalidates previously printed QR stickers.

---

## 3. Authentication & Isolation Rules

| Endpoint Group | Auth Mechanism | Notes |
|---|---|---|
| `/api/qr/v1/beacon` | Public LAN | Identifies `businessId`, names, port, time. |
| `/menu`, `/api/qr/v1/menu`, `/api/qr/v1/menu/image/{productId}` | Valid table HMAC | Strictly scoped to active `businessId`. Never exposes `costPrice`, margins, or file paths. |
| `/api/qr/v1/session`, `/api/qr/v1/orders`, `/api/qr/v1/orders/status` | Valid table HMAC + opaque `sessionToken` | Only SHA-256 hash of `sessionToken` is persisted in SQLite (`customer_sessions`). TTL = 90 days. |
| `/api/qr/v1/staff/*` | HTTP Header `X-KJ-Staff-Token: <token>` | CSPRNG 256-bit per-business token generated on Owner device (**Businesses** tab). Verified in constant time. Missing/invalid returns **`401 Unauthorized`**. |

**Financial Safety Rule:**  
Customer-submitted orders and AI modules **CANNOT** approve payments, set `paymentStatus = PAID`, or modify financial ledgers. Owner server **always**:
1. Ignores client-supplied prices, totals, or payment status.
2. Recomputes authoritative `unitPriceSnapshot` and `lineTotalEtb` from local catalog.
3. Forces `paymentStatus = "UNPAID"` and `status = "PENDING"`.

---

## 4. Exact HTTP API Reference

### 4.1 Discovery Beacon
`GET /api/qr/v1/beacon` → `200 OK`
```json
{
  "contractVersion": 1,
  "service": "KJ_SMART_BUSINESS_QR_ORDERING",
  "businessId": "BIZ-...",
  "businessNameEnglish": "Kurt & Jumbo",
  "businessNameAmharic": "ኩርት እና ጃምቦ",
  "port": 8091,
  "serverTimeEpochMs": 1767180000000,
  "nsdServiceType": "_kjmenu._tcp."
}
```

### 4.2 Public Digital Menu
`GET /api/qr/v1/menu?biz=<biz>&tid=<tid>&qv=<qv>&sig=<sig>` → `200 OK` | `403 INVALID_TABLE_QR`  
Returns `PublicMenuResponseDto` containing `items[]` with: `productId`, `nameEnglish`, `nameAmharic`, `categoryId`, `sellingPriceEtb`, `unitLabelEnglish`, `unitLabelAmharic`, `isWeightBased`, `inStock`, `status`, `descriptionEnglish`, `descriptionAmharic`, `ingredients`, `allergens`, `caloriesKcal`, `proteinGrams`, `carbsGrams`, `fatGrams`, `nutritionNotes`, `prepTimeMinutes`, `servingSizeLabel`, `isFeatured`, `displayOrder`, `imageUrl`.

### 4.3 Customer Product Image
`GET /api/qr/v1/menu/image/{productId}?biz=<biz>` → `200 OK (image/jpeg|png|webp)` | `400` | `404`  
Served strictly from app-private `ProductImageStore` after allowlist and `businessId` checks.

### 4.4 Returning-Customer Session Handshake
`POST /api/qr/v1/session` → `200 OK` | `400` | `403`
```json
{
  "businessId": "BIZ-...",
  "tableId": "tbl_...",
  "qrVersion": 1,
  "sig": "...",
  "existingSessionToken": "kjsess_... (optional)",
  "customerName": "Abebe",
  "customerPhone": "0911223344"
}
```
Response returns `sessionId`, `sessionToken`, `isReturningCustomer`, `customerId`, `previousOrderCount`, `expiresAtMs`.

### 4.5 Submit Customer Order (Idempotent)
`POST /api/qr/v1/orders` → `201 Created` | `200 OK (idempotent replay)` | `400` | `401` | `403` | `409 ITEM_UNAVAILABLE/OUT_OF_STOCK`
```json
{
  "businessId": "BIZ-...",
  "tableId": "tbl_...",
  "qrVersion": 1,
  "sig": "...",
  "sessionToken": "kjsess_...",
  "idempotencyKey": "unique-client-uuid-8-to-100-chars",
  "customerName": "Abebe",
  "customerPhone": "0911223344",
  "notes": "Less ice",
  "items": [
    { "productId": "prod_1", "quantity": 2, "weightKg": 0.0, "cookingStyle": "", "specialNotes": "" }
  ]
}
```

### 4.6 Customer Order Status (Session-Scoped)
`GET /api/qr/v1/orders/status?biz=<biz>&orderId=<orderId>&sessionToken=<sessionToken>` → `200 OK` | `400` | `401` | `404`

### 4.7 Cashier / Waiter — List Order Queue
`GET /api/qr/v1/staff/orders` (optional `?status=PENDING,RECEIVED_BY_CASHIER`)  
Required header: `X-KJ-Staff-Token: <per-business-token>`  
Returns `200 OK` array of `CustomerOrderResponseDto` | `401 UNAUTHORIZED`.

### 4.8 Cashier / Waiter — Advance Order Status
`POST /api/qr/v1/staff/orders/status`  
Required header: `X-KJ-Staff-Token: <per-business-token>`
```json
{
  "orderId": "qro_...",
  "newStatus": "RECEIVED_BY_CASHIER",
  "staffName": "Cashier 1",
  "deviceId": "CASHIER-TAB-01"
}
```
Returns `200 OK` updated `CustomerOrderResponseDto` | `401` | `404` | `409 INVALID_TRANSITION`.

---

## 5. Order Lifecycle State Machine

```text
PENDING
  ├──► RECEIVED_BY_CASHIER ──► PREPARING ──► SERVED ──► COMPLETED
  ├──► PREPARING ──────────────────────────► SERVED ──► COMPLETED
  └──► CANCELLED
```
- `COMPLETED` and `CANCELLED` are terminal states.
- Invalid transitions return `409 INVALID_TRANSITION`.
- Settlement of `paymentStatus` occurs exclusively inside the Cashier/Owner POS transaction workflow; the QR order endpoint never marks an order as paid.
- When Cashier completes payment for a QR order, Cashier links the resulting `SaleTransaction` receipt via its normal LAN v2 sync on port `8089`.

---

## 6. Error Envelope

All errors return JSON:
```json
{
  "error": "ERROR_CODE",
  "message": "Human-readable explanation.",
  "contractVersion": 1
}
```
Standard HTTP codes: `400 Bad Request`, `401 Unauthorized`, `403 Forbidden`, `404 Not Found`, `409 Conflict`, `429 Too Many Requests`, `500 Internal Server Error`.

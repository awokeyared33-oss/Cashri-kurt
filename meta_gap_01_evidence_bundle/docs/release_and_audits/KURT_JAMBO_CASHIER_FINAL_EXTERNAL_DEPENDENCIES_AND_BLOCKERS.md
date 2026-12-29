# Kurt & Jambo Cashier — Final External Dependencies & Blockers

**Date:** 2026-12-20  
**Scope:** Explicit inventory of every missing external contract, hardware spec, business decision, and signing/testing dependency blocking live commercial release. None have been invented or fabricated.

---

## 1. Missing Kurt & Jambo Owner Contracts (`KJ-BLK-001`)

| Contract Domain | Current Cashier Groundwork | Missing Owner Specification |
| --- | --- | --- |
| Pairing Protocol | `OwnerPairingGateway` / `FailClosedOwnerPairingGateway` | Approved QR/code format, TTL, revocation, pairing endpoint |
| Authentication & Session Contract | `CashierAuthRepository` / `FailClosedOwnerAuthRepository` / `SessionPolicy` | Cashier login API, token format, refresh/expiry TTL, PIN reset policy |
| Business Identity Contract | `BusinessIdentityVerifier`, `businessId` scoping across all DAOs | Official tenant ID format, multi-branch rules, verification signature/payload |
| Staff & Permissions (RBAC) | `StaffProfile`, 9 `ProtectedOperation` entries, `FailClosedPermissionPolicy` | Authoritative staff directory sync, role/permission matrix, supervisor PIN override rules |
| Catalog & Modifier Schema | `CatalogDao`, `CatalogModels`, `SelectedOptionsCodec` | Server-to-Cashier delta sync schema, modifier groups, pricing/stock authority |
| Fiscal & Tax Policies | `TaxConfiguration.Unconfigured` vs `ZeroTax` vs `Configured` | Authoritative tax rates, inclusive/exclusive mode, rounding mode, tax-ID/fiscal receipt format |
| Discount Policies | `DiscountSpec.None`, `DiscountAuthorizationPolicy.Unconfigured` | Allowed discount types, caps, role authorization, **plus fixing `KJ-FIN-002` before enabling** |
| Official Receipt Numbering | Provisional `localReference` (`isProvisionalReference = true`) | Fiscal/sequential official receipt numbering contract & business address/contact headers |
| Payment Contracts | Cash only; Card/Bank/Mobile Money/Credit disabled | Payment processor specs, terminal/provider references, settlement/reconciliation rules |
| Sale Acknowledgment & Sync Protocol | `sync_outbox`, `RoomOwnerSyncCoordinator`, `UnavailableOwnerSyncTransport` | API base URL (HTTPS), endpoints, auth headers, batch size, duplicate-ack semantics |
| Conflict Resolution & Shift Reconciliation | Immutable local snapshots; open/close shift timestamps only | Conflict policy for rejected sales, stock adjustments, opening float, expected drawer & variance rules |
| Advanced Reporting Policies | Gross/cash sales, top products, cashiers, shifts, CSV/TXT export | COGS/profit/margin formulas, refund/void accounting, inventory deduction policies |

---

## 2. Other External / Pre-Release Blockers

| ID | Dependency / Blocker | Required External Input | Blocks Dev Closure? | Blocks Commercial Release? |
| --- | --- | --- | --- | --- |
| `KJ-BLK-002` | Thermal ESC/POS Printer Integration | Printer model, transport (BT/USB/LAN), paper width (58mm/80mm), protocol, test hardware | **No** (local sales & share work safely) | **Yes** (for printing) |
| `KJ-REL-001` | Production `applicationId` (+ optional `.debug` suffix & icon WebP) | Official Kurt & Jambo business-owned reverse-domain identifier | **No** | **Yes** |
| `KJ-CFG-004` | Release Upload Keystore | Genuine `my-upload-key.jks` + `KEYSTORE_PATH`/`STORE_PASSWORD`/`KEY_PASSWORD` outside source control | **No** | **Yes** |
| `KJ-VIS-001` | Physical Android Device QA | Real Android 7.0+ (~2 GB RAM), modern reference, and Android 12+ devices | **No** (intentionally postponed post-dev) | **Yes** |
| `KJ-SEC-004` (dry-run) | OS Backup / Device Transfer Dry-Run | Physical Android 7.0–11 & 12+ test run | **No** (XML & tests verified) | **Yes** (confirmation) |
| `KJ-CFG-001` | `google-services.json` (only if Firebase ever used) | Decision whether to remove `google-services` plugin or supply config | **No** | **No** |

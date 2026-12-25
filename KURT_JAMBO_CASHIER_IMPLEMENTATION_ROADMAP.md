# Kurt & Jambo Cashier — Implementation Roadmap

**Last Updated:** 2026-12-20

| Batch | Title | Scope Summary | Status |
| --- | --- | --- | --- |
| 0 | Project Inspection & Audit | Baseline architecture, Gradle/SDK/dependency audit, identity preservation | Complete |
| 1 | Design System & App Shell | Brand palette (`KJColors`), Inter/Manrope fonts, launcher icon, edge-to-edge shell, curved raised circular bottom nav | Complete |
| 2 | Login, Auth & Session Management | Approved blue organic wave panel, input validation, PBKDF2/Keystore session handling, fail-closed Owner auth boundary | Complete + Refined |
| 3 | Sales Home, Local Catalog & Photography | Approved Sales layout, Room catalog (business-isolated, indexed, minor-unit ETB), live search/categories/filters, preview dialog, debug-only compressed photos, minimal cart badge bridge | Complete |
| 4 | Product Details, Financial Engine & Cart | Full cart persistence (Room v2 `MIGRATION_1_2`), quantity steppers, modifier-aware line identity, minor-unit overflow-safe subtotal/discount/tax engine, price-change tracking, confirmation dialogs, checkout entry boundary | Complete |
| 5 | Payment, Checkout & Receipts | Offline-first cash checkout, Room v3 `MIGRATION_2_3`, atomic idempotent sale finalization & sync outbox, integer tender/change validation, fail-closed external methods, immutable receipts, preview/share, fail-safe printer abstraction | Complete |
| 6 | Sales History & Transaction Details | Persisted `Orders` timeline, wildcard-safe search, DST-safe date presets & custom inclusive range, operational payment filter, bounded pagination, read-only immutable details, receipt re-preview/share/fail-safe print, authoritative Today's Sales summary isolation | Complete |
| 7 | Owner Pairing, Verification & Offline Sync | Fail-closed pairing & sync contracts, Keystore AES-256-GCM storage, Room v3 outbox engine, mutex/recovery/backoff, validated catalog sync, upgraded Sync tab UI | Groundwork Complete / Live Sync Blocked (`KJ-BLK-001`) |
| 8 | Staff, Access Control, Shifts & Profile Security | Room v4 `MIGRATION_3_4`, local `staff_profiles`, offline-first `cashier_shifts` with `Mutex` & restart recovery, fail-closed `ProtectedOperation` boundary, safe cashier switching, authoritative shift summaries, upgraded `ProfileScreen` | Local Groundwork Complete / Live Policies Blocked (`KJ-BLK-001`), Printer Blocked (`KJ-BLK-002`) |
| 9 | Advanced Reporting, Sales Analytics, Product Performance & POS Operations | Centralized Room v4 `ReportingDao` (API 24+ safe, zero window functions), DST-safe 8 date presets, trend chart (plain Compose `Box`), product/cashier/shift paginated analytics, mixed-currency protection, CSV/TXT SAF & Sharesheet export with formula neutralization & UTF-8 BOM, `StaffShiftDao` `sessionSource` isolation fix | Complete (Offline-First Verified) / Live Policies Blocked (`KJ-BLK-001`), Printer Blocked (`KJ-BLK-002`) |
| 10 | Final Audit, Remediation, Security, Performance & Release Readiness | Fixed all 8 `KJ-LNT-001` lint errors + 1 warning + 4 hints, hardened `backup_rules.xml`/`data_extraction_rules.xml` (`KJ-SEC-002`) and `KeystoreSessionStorage` (`KJ-SEC-003`), verified authentic `v1→v4` SQLite migration, added cross-batch regression suite (125/125 passing), published all 8 final audit & release readiness reports | Complete (Local Source Ready) / External Blockers Open (`KJ-BLK-001`, `KJ-BLK-002`, `KJ-CFG-004`, `KJ-VIS-001`) |
| 2A | Production Configuration Remediation (Not Batch 11) | Closed `KJ-SEC-004` (Room DB + WAL/SHM/journal excluded from Auto Backup, cloud backup, and device transfer), `KJ-DEP-001` (`firebase-appcheck-debug` removed from release), and `KJ-CFG-003` (unused Firebase/networking/tooling deps commented out; clean debug APK **21.03 MB**, -22.9%). Enabled & verified R8 + resource shrinking with targeted `proguard-rules.pro` (`classes.dex`: 3.04 MB uncomp / 1.53 MB zlib-6 comp). Added `KJStep2AProductionConfigTest` (136/136 passing). Kept `applicationId = "com.example"` unchanged pending business-owned ID. | **B. PASS WITH DOCUMENTED RESTRICTIONS** |
| 3 | Physical Android Device Qualification (Not Batch 11) | Completed all possible source/artifact/security/lightweight pre-checks; documented zero connected devices (`Linux 4.19.0-gvisor x86_64`, no `/dev/bus/usb`, no `/dev/kvm`, no ADB) and absent release signing keystore (`KJ-CFG-004`). Published all 6 Step 3 reports honestly without fabricated metrics or R8 runtime claims. | **D. BLOCKED (`KJ-VIS-001`)** |
| Final Audit | Complete Project Audit & Development Closure (Not Batch 11) | Independent source/DB/finance/security audit + fresh 136/136 tests, lint (0E/0H), APK (21,028,915 B), R8 DEX (3,042,096 B uncomp / 1,534,155 B zlib-6 comp), and manifest (88 lines) verification; 8 final closure reports published; ready to move to separate Owner app. | **B. DEVELOPMENT COMPLETE WITH DOCUMENTED EXTERNAL RESTRICTIONS** |


---

## Addendum — Sequenced Post-Audit Roadmap (2026-12-24)

*(Prior roadmap rows preserved intact. Full details in `KURT_JAMBO_CASHIER_FINAL_DEVELOPMENT_ROADMAP.md`.)*

1. **Phase A (Next Recommended Unblocked Task — Standalone Hardening):** Enable Room `exportSchema = true` (`KJ-DB-001`), add `products.isTaxable` via `MIGRATION_4_5` (`KJ-DB-002`), eliminate N+1 shift summary query (`KJ-PRF-001`), wrap `saveCatalog` in `@Transaction` (`KJ-DB-003`), escape `CatalogDao` LIKE wildcards (`KJ-DB-004`), check full `expectedBreakdown` fields (`KJ-FIN-003`), fix `KJ-FIN-002` intersection math behind fail-closed defaults, and clean minor lint/hygiene items (`KJ-CFG-002`, `KJ-RES-001`, `KJ-TST-001`, `KJ-SEC-006`).
2. **Phase B (Joint Gate — `KJ-BLK-001`):** Freeze Owner–Cashier Contract Spec `v1.0` covering `C01–C13` (resolving conflicts `C03`, `C05`, `C06`, `C07`, `C08` and transport approval `C02`).
3. **Phase C:** Implement live Owner transport & sync adapters once Phase B is signed off.
4. **Phase D (`KJ-BLK-002`):** Implement ESC/POS thermal printing & timezone-safe receipt formatting once printer specs are supplied.
5. **Phase E (`KJ-REL-001`, `KJ-CFG-004`, `KJ-VIS-001`):** Apply approved production `applicationId`, sign release APK/AAB with `my-upload-key.jks`, and execute Step 3 physical qualification on ~2 GB RAM and modern Android devices.


---

## Addendum — Phase A Completed; Remaining Gates (2026-12-24)

- **Phase A (Standalone Pre-Integration Hardening):** **COMPLETE — Verdict A** (`A1–A9` implemented, Room v5 exported & tested, `146/146` tests passing, `0` lint errors).
- **Remaining Phases (Sequenced):**
  1. **Phase B (`KJ-BLK-001` — External Gate):** Freeze joint Owner–Cashier Contract Spec `v1.0` (`C01–C13`), resolving money representation (`C05`), transport security (`C02`), auth TTL (`C03`), catalog schema (`C07`), transaction/discount DTOs (`C06`/`C08`), and v1 scope for refunds (`C10`) & `customerId` (`C12`).
  2. **Phase C:** Implement live Owner transport & sync adapters replacing fail-closed stubs once Phase B is signed off (and add `sales.shiftId` `KJ-DB-005` if required by `C11`).
  3. **Phase D (`KJ-BLK-002` — External Gate):** Implement ESC/POS thermal printing & business timezone receipt formatting (`KJ-TMP-001`) once printer specs are supplied.
  4. **Phase E (`KJ-REL-001`, `KJ-CFG-004`, `KJ-VIS-001` — Commercial Release Gate):** Apply approved production `applicationId`, sign release APK/AAB with `my-upload-key.jks`, and execute Step 3 physical qualification on ~2 GB RAM and modern Android devices.
  5. **Optional Hygiene Backlog (Non-Blocking):** `KJ-CFG-002`, `KJ-RES-001`, `KJ-SEC-006`, `KJ-TST-001`, `KJ-MOD-001`, unused color/string cleanup.


---

## Addendum — Phase B Draft Specification Completed; Pending Freeze Approvals (2026-12-24)

- **Phase B (Joint Owner–Cashier Contract Spec `v1.0`):** **DRAFT COMPLETE — Verdict B (Pending Approvals)** — All 6 deliverables published covering `C01–C13` (`0` verified, `1` proposed, `5` conflicts, `5` missing, `2` requiring business approval) and `D-01..D-16` open decisions.
- **Gate Before Phase C:**
  1. Direct inspection of the frozen **Kurt & Jambo Owner** repository (`Room v12`) + append-only updates to Owner master trackers (`D-16`).
  2. Written sign-offs from Business Owner, Tax/Accounting & Legal Advisor, Security Lead, Owner/Cashier Tech Leads, and Operations/Hardware Lead on `D-01..D-16`.
  3. Separate explicit authorization to begin **Phase C** live pairing/transport/sync implementation (preserving lightweight API 24+ / ~2 GB RAM design constraints).
- **Subsequent Phases Unchanged:** **Phase C** (Transport & Sync Adapters) → **Phase D** (`KJ-BLK-002` ESC/POS Printing + `KJ-TMP-001` Timezone) → **Phase E** (`KJ-REL-001` `applicationId`, `KJ-CFG-004` Signing Keystore, `KJ-VIS-001` Physical Device Qualification).


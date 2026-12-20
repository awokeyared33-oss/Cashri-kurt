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
| 6 | Sales History & Transaction Details | Persisted `Orders` timeline, date/method filters, search, receipt re-preview, refund/void boundary | Next (awaiting approval) |
| 7 | Owner Synchronization Layer | Pairing, token/key lifecycle, push sales outbox, pull catalog deltas, conflict policy | Blocked on Owner contracts (`KJ-BLK-001`) |
| 8 | Profile, Printer & Localization | Shift details, ESC/POS printer configuration & test print, language selection, diagnostics | Printer blocked on hardware spec (`KJ-BLK-002`) |
| 9 | Full Integration & Visual Polish | End-to-end polish, unused template dep pruning review, accessibility pass, compact/tablet sizing | Planned |
| 10 | Final Verification & Release Reports | Release APK build check, R8/ProGuard verification, performance checklist, final handover | Planned |

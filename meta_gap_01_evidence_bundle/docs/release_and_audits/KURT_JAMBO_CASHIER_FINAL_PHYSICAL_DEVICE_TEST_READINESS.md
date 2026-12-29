# Kurt & Jambo Cashier — Final Physical Device Test Readiness

**Date:** 2026-12-20  
**Defect ID:** `KJ-VIS-001`  
**Sequencing Status:** **INTENTIONALLY DEFERRED** until Cashier development closure (confirmed per agreed project sequence: finish Cashier source → build separate Owner app / contracts → integrate → execute physical-device QA → sign & release).

---

## 1. Current Verification Status (Honest Disclosure)

- **Physical devices tested so far:** **0** (`Linux 4.19.0-gvisor x86_64` container lacks `/dev/bus/usb`, `/dev/kvm`, emulator, and ADB).
- **NOT verified on hardware:**
  - Real Android device installation, restart, and upgrade continuity.
  - Android 7.0 (API 24) hardware compatibility.
  - Android 12+ (API 31+) runtime behavior and `<cloud-backup>` / `<device-transfer>` dry-runs.
  - Real ~2 GB RAM cold/warm startup, PSS RAM, CPU, scrolling jank, memory pressure, and battery life.
  - Minified release (R8) runtime smoke test (requires `KJ-CFG-004` keystore + final `applicationId`).
  - Hardware `AndroidKeyStore` (TEE/`StrongBox`) and runtime `logcat` audit.
  - TalkBack navigation, font scaling (130%–200%), IME behavior, rotation, gesture insets, SAF CSV save, and Sharesheet intents.
  - Pixel-level comparison against approved UI design references.

---

## 2. Ready-to-Execute Post-Development Hardware Checklist

When target hardware is available (1 × ~2 GB RAM Android 7.0+, 1 × modern Android 12+ device):

1. **Build & Install:** Apply final `applicationId` (`KJ-REL-001`), sign minified release with genuine upload keystore (`KJ-CFG-004`), install both fresh debug and signed release builds, verify launcher icon/label and restart/upgrade data retention.
2. **UI & Accessibility Sweep:** Inspect all 14 screens/dialogs (Login, Sales, Product Details, Cart, Checkout Entry, Checkout, Sale Success, History, Transaction Details, Sync, Profile/Shifts, Reports, Reports Dialogs) for clipping, 48.dp touch targets, IME scroll, TalkBack, font scaling, and light/dark behavior.
3. **Offline Radio-Off Cycle:** Disable Wi-Fi/cellular, complete a sale (once Owner tax config or explicit `ZeroTax` test build is wired), preview/share receipt, view history/shifts/reports, kill & restart offline, verify persistence and honest sync status.
4. **R8 Runtime Smoke Test:** Exercise Room CRUD + `v1 → v4` upgrade, Keystore session/pairing save/load/corrupt-wipe, persisted enum serialization (`SessionSource`, `BusinessVerificationStatus`, `ShiftStatus`, `PaymentMethod`, `SaleStatus`, `SyncOutboxStatus`, `PaymentStatus`, `FinancialRoundingMode`, `TaxMode`, `TrendGranularity`), and CSV/TXT exports; verify zero R8 crashes.
5. **Security & Backup Dry-Run:** Confirm `logcat` contains zero PINs/tokens, verify `kurt_jambo_cashier.db*` and both encrypted prefs XMLs are excluded from OS Auto Backup / cloud backup / device transfer.
6. **~2 GB RAM Profiling:** Record actual cold/warm startup (ms), steady/peak PSS RAM (MB), frame jank (%), DB query latency, and background battery.

*Detailed Step 3 template reports remain preserved in `KURT_JAMBO_CASHIER_DEVICE_INVENTORY.md` through `KURT_JAMBO_CASHIER_STEP_3_FINAL_DEVICE_QUALIFICATION.md`.*

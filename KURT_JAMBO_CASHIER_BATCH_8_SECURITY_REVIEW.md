# Kurt & Jambo Cashier — Batch 8 Security Review

**Date:** 2026-12-20  
**Scope:** Staff Identity (`staff_profiles`), Access Control (`ProtectedOperation`), Session Switching (`SessionManager`), Shift Lifecycle (`cashier_shifts`), Shift Reporting (`StaffShiftDao`), and Profile UI (`ProfileScreen`)  
**Static Security Scan Result:** **CLEAN** (zero `Float`/`Double` math, zero `java.time`/`java.util.Base64`, zero `Log.*`/`println`, zero hardcoded URLs/API keys/secrets/passwords in Batch 8 code; only 3 KDoc comments explicitly documenting prohibited patterns)

---

## 1. Security Controls Verified

| Control Area | Verification | Result |
| --- | --- | --- |
| **No Fabricated Accounts or Credentials** | `staff_profiles` stores only `businessId`, `staffId`, `displayName`, `roleLabel`, `isActive`, `lastSeenAtEpochMs`, `updatedAtEpochMs`. `DEBUG_PREVIEW` sessions are ignored. Zero PINs, passwords, or auth tokens stored. | PASS |
| **Cross-Business Isolation** | Composite PK `(businessId, staffId)` on `staff_profiles`; all DAO queries bind `:businessId`, `:cashierId`, and `:sessionSource`. Verified by unit test (`biz_alpha` vs `biz_beta`). | PASS |
| **Session-Source Isolation** | `observeActiveShift`, `getActiveShift`, and `startShiftAtomically` filter by `sessionSource` so `DEBUG_PREVIEW` shifts never collide with or shadow `OWNER_AUTHENTICATED` shifts. Production shift summaries exclude `BLOCKED_DEBUG_PREVIEW` sales. | PASS |
| **Fail-Closed Permission Boundary** | `FailClosedPermissionPolicy` denies all 9 `ProtectedOperation` entries pending genuine Owner contracts (`KJ-BLK-001`). `safeEvaluatePermission()` catches any exception and fails closed. | PASS |
| **Safe Cashier Switching** | `SessionManager.switchCashier()` clears the prior session immediately, enforces `expectedBusinessId`, wipes the `CharArray` PIN in `finally`, and leaves state `Unauthenticated` on failure. | PASS |
| **Session Expiration Enforcement** | `RoomStaffAndShiftRepository.startShift()` and `endShift()` reject expired sessions (`EXPIRED_SESSION`) and invalid/blank IDs (`INVALID_SESSION`, `MISSING_BUSINESS_ID`). | PASS |
| **Historical Identity Immutability** | `cashier_shifts.cashierDisplayNameSnapshot` and `sales.cashierDisplayName` remain unchanged after renaming a live `staff_profiles` record. | PASS |
| **Integer Minor-Unit Financial Math** | Shift totals (`totalSalesMinor`, `cashSalesMinor`) use SQL `INTEGER`/`Long` exclusively with a grouped `payments` subquery to prevent join duplication. | PASS |
| **Parameterized SQL Queries** | All Room DAO queries use bound parameters (`:businessId`, `:cashierId`, `:shiftId`, etc.); zero string interpolation in SQL. | PASS |
| **Sensitive Data Logging** | Static scan confirmed zero `Log.*` or `println` calls in all Batch 8 files. | PASS |
| **Android API 24+ Compatibility** | Static scan confirmed zero `java.time.*` and zero `java.util.Base64` references in Batch 8 files. | PASS |

## 2. Static Scan Command & Output

```bash
grep -rnIE 'Float|Double|java\.time|java\.util\.Base64|Log\.|println|http://|https://|apiKey|password|secret' \
  app/src/main/java/com/example/domain/staff \
  app/src/main/java/com/example/data/staff \
  app/src/main/java/com/example/data/local/StaffShiftEntities.kt \
  app/src/main/java/com/example/data/local/StaffShiftDao.kt \
  app/src/main/java/com/example/ui/profile \
  app/src/main/java/com/example/ui/screens/ProfileScreen.kt
```

Matches (all KDoc comments):
- `StaffAndAccessModels.kt:10` — documents that PINs, passwords, tokens, and fabricated accounts are never stored.
- `ShiftModels.kt:44` — documents `Long` minor-unit usage rather than `Float`/`Double`.
- `StaffShiftEntities.kt:10` — documents zero PINs, passwords, tokens, or fabricated accounts stored.

## 3. Residual Risks & External Dependencies

- **No Server-Side Authorization (`KJ-BLK-001`):** Until Owner role/permission/override APIs and cryptographic verification contracts are delivered, client-side permission evaluation intentionally denies all 9 sensitive operations.
- **No Shift Cash Reconciliation Policy (`KJ-BLK-001`):** Opening cash floats, expected drawer balances, cash counts, and discrepancy policies are intentionally omitted to avoid inventing financial controls.
- **Release Signing Key Absent (`KJ-CFG-004`):** Production keystore `/app/applet/my-upload-key.jks` is not present in this environment. No signing config or debug keystore was modified.

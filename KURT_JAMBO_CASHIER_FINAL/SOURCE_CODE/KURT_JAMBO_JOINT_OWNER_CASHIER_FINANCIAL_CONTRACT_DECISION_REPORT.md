# KURT & JAMBO — FINANCIAL, MONEY, TAX & TRANSACTION CONTRACT DECISION REPORT

**Date:** 2026-12-24  
**Covers Contracts:** `C05` (Money & Rounding), `C06` (Tax & Discounts), `C07` (Catalog Pricing/Taxability), `C08` (Transaction DTOs), `C10` (Refunds/Voids), `C12` (`customerId`), `C13` (Receipts/Fiscal Numbering/TZ)  
**Safeguard Notice:** **Zero financial code or defaults were changed.** Cashier remains strictly fail-closed (`TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `discountEligible = true`, `FINANCIAL_CONFIG_INCOMPLETE`, `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`). No tax rate, discount rule, or rounding policy is activated or decided on behalf of the business owner.

---

## 1. Current Verified Financial Baseline

| Dimension | Cashier (Directly Verified — Phase A Baseline) | Owner (Externally Supplied — Uninspected) |
|---|---|---|
| **Money Type** | **100% integer `Long` minor units** (`CurrencyConfig.ETB`, `fractionDigits = 2`, `100` santim = `1` ETB). Zero `Float`/`Double` in `FinancialEngine.kt` or `SaleFinalizerRepository.kt`. | **`Double` ETB** (`Long` santim proposed, unapproved) |
| **Rounding** | 5 explicit modes (`HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, `UP`), exact `BigInteger` intermediate math (`FinancialEngine.kt:37-52,850-887`). | Uninspected |
| **Tax Policy Default** | `TaxConfiguration.Unconfigured` (`RoomCartRepository.kt:46`, `CartModels.kt:159`); blocks checkout with `FINANCIAL_CONFIG_INCOMPLETE` (`SaleFinalizerRepository.kt:224-229`). | Uninspected |
| **Discount Default** | `DiscountSpec.None`; `DiscountAuthorizationPolicy.Unconfigured`; `CartLineItem.toFinancialLineInput()` sets `discountEligible = true` (`CartModels.kt:93`). | Transaction push/offline DTOs **lack discount fields** |
| **Line Allocations** | Phase A deterministic largest-remainder `BigInteger` allocations persisted to `sale_items` (`discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `SaleFinalizerRepository.kt:334-336`). | Uninspected |
| **Mixed Fixed Discount + Active Tax** | Rejected fail-closed with `FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` (`FinancialEngine.kt:356-371`). | Uninspected |
| **Product Taxability** | `products.isTaxable` persisted in Room v5 (`CatalogEntities.kt:49-50`, default `1`); `discountEligible` **not** persisted on `products`. | `CatalogSyncResponse` lacks `catalogVersion` and `isActive`; `isTaxable` unconfirmed |
| **Refunds / Voids** | Zero `processRefund`/`voidSale` workflow; pure read-only helper `calculateCappedLineRefundMinor` only (`FinancialEngine.kt:738-764`). | Transaction push/offline DTOs **lack refund fields** |
| **Customer ID** | `0` occurrences in `app/src/main/`. | Transaction push/offline DTOs **lack `customerId`** |

---

## 2. Money Representation & Deterministic `Double -> Long` Conversion Contract (`C05`) — Decision `D-07`

**Decision Category:** **Financial + Technical + Business Approval**

### 2.1 Wire Format Options Comparison

| Option | Format | Precision & Safety | Lightweight / API 24+ Impact | Verdict / Notes |
|---|---|---|---|---|
| **Option A (Recommended Technical Standard): Integer Minor Units (`Long`, santim)** | JSON integer (`12550` = `125.50 ETB`), paired with `currencyCode: "ETB"` and `currencyFractionDigits: 2`. | Exact integer representation; zero binary float drift; natively matches Cashier `FinancialEngine` and Room v5. | Minimal JSON bytes, zero `BigDecimal` allocation on hot paths, API 24+ native. | Requires Owner approval and migration/adapter for Owner's `Double` storage. |
| **Option B: Exact Decimal String** | JSON string (`"125.50"`), parsed via `BigDecimal` / strict parser (`CashTenderValidator.parseToMinorUnits`). | Exact if formatted without scientific notation; human-readable. | Slightly larger payloads + string parsing allocation; requires strict regex validation. | Viable alternative if Owner keeps decimal API externally, but slower and still requires `Long` internally on Cashier. |
| **Option C: IEEE-754 `Double` on Wire** | JSON floating-point (`125.5`). | **UNSAFE for accounting:** `0.1 + 0.2 != 0.3`; rounding drift accumulates across tax, line allocations, and Z-reports. | No advantage. | **Technically rejected as unsafe** for commercial POS financial ledgers. |

### 2.2 Deterministic Overflow-Safe Conversion Contract (Owner `Double` -> `Long` Minor Units)

**IMPORTANT:** Never perform `((amount * 100).toLong())` (truncates `19.99 * 100 = 1998.9999999999998 -> 1998` — loses 1 santim!). **No silent conversion is enabled.** If an approved transition adapter converts historical or Owner `Double` ETB values into `Long` minor units, it **MUST** follow this exact contract:

1. **Reject Non-Finite Values:** If `value.isNaN()` or `value.isInfinite()` -> **FAIL** (`INVALID_NON_FINITE_AMOUNT`).
2. **Reject Negative Values (unless explicitly signed adjustment type):** If `value < 0.0` for prices/totals/tenders -> **FAIL** (`NEGATIVE_AMOUNT`).
3. **Convert via Canonical Decimal String (NOT binary multiply):** `BigDecimal.valueOf(value)` (uses `Double.toString`, preserving shortest decimal representation rather than raw binary IEEE-754 mantissa) — **NOT** `BigDecimal(double)`.
4. **Validate Fractional Scale:** Let `fractionDigits = currencyConfig.fractionDigits` (`2` for ETB).
   - Strip trailing insignificant zeros (`bd.stripTrailingZeros()`).
   - If `scale() > fractionDigits`:
     - **Strict Mode (Recommended for Sync & Catalog Prices):** **REJECT** (`EXCESS_PRECISION`) and quarantine for human review — never silently drop sub-santim value.
     - **Rounding Mode (Only if explicitly approved for legacy migration):** `setScale(fractionDigits, approvedRoundingMode)` (e.g., `HALF_UP` or `HALF_EVEN`) AND emit an audit log recording `originalDecimal`, `convertedMinor`, and `roundingDelta`.
5. **Exact Scaling & Bounds Check:**
   - `scaled = bd.movePointRight(fractionDigits)` (after scale check, `scale() <= 0`, convert via `toBigIntegerExact()`).
   - Enforce agreed operational cap: proposed `MAX_AMOUNT_MINOR = 9_999_999_999_999L` (`99,999,999,999.99 ETB`, >900x safety headroom against `Long.MAX_VALUE = 9,223,372,036,854,775,807` for intermediate sums) and strictly `<= Long.MAX_VALUE` / `>= 0`.
   - If out of bounds -> **FAIL** (`AMOUNT_OVERFLOW`).
6. **JSON Wire Validation:** When decoding `*Minor` integer fields on either app, reject JSON strings (`"100"`), floating-point literals (`100.5` or `100.0`), booleans, and nulls where non-null is required.

### 2.3 Pending Business/Finance Approvals Under `C05`
- Confirm **`Long` minor units (santim)** as canonical wire unit (vs decimal string).
- Confirm commercial rounding mode: **`HALF_UP`** (standard retail rounding) vs **`HALF_EVEN`** (bankers' rounding).
- Confirm supported currencies for v1.0 (`ETB` only vs multi-currency).
- Confirm maximum single-line / single-order amount cap.

---

## 3. Tax Policy & Inclusive/Exclusive Semantics (`C06`) — Decision `D-08`

**Decision Category:** **Legal / Tax Compliance + Financial + Business Approval**

*(Do NOT invent Ethiopian or other jurisdiction tax rates — business owner and tax/accounting advisor must confirm applicable rates and exemptions.)*

| Policy Dimension | Options to Approve | Cashier Readiness |
|---|---|---|
| **Tax Registration Mode** | `ZeroTax` (non-VAT/exempt business) vs `Configured` (VAT/TOT rate in basis points, e.g., `1500 bps = 15%` only if verified by tax advisor). | Ready (`TaxConfiguration.ZeroTax` vs `TaxConfiguration.Configured`). |
| **Inclusive vs Exclusive Pricing** | `TaxMode.INCLUSIVE` (menu prices already include tax) vs `TaxMode.EXCLUSIVE` (tax added at checkout). | Ready (both modes implemented & unit-tested in `FinancialEngine.kt:417-438`). |
| **Discount-vs-Tax Order** | `applyAfterDiscount = true` (tax computed on post-discount net price — standard for commercial trade discounts) vs `false` (tax computed on pre-discount price — sometimes required for third-party cash vouchers). | Ready (`TaxConfiguration.Configured.applyAfterDiscount`). |
| **Per-Product Taxability** | Which items are taxable vs tax-exempt? | Ready (`products.isTaxable` persisted in Room v5; needs Owner catalog feed). |
| **Multi-Tax / Compound Tax** | Single flat tax per line (v1) vs multiple stacked taxes (e.g., VAT + service charge + excise). | **Gap:** Cashier currently supports **one** tax rate per order (`TaxConfiguration.Configured`). Multi-tax requires contract & engine extension if required. |
| **Service Charge** | Not applicable vs separate line/fee (taxable or exempt?). | **Not implemented** — requires explicit business scope decision. |

---

## 4. Discount Eligibility, Authorization & Mixed Taxable/Exempt Allocation (`C06`) — Decisions `D-09` & `D-10`

**Decision Category:** **Financial + Tax Compliance + Business/Operations Approval**

### 4.1 Discount Policy (`D-09`)
- Confirm which discount types are enabled in v1.0: `None`, `PercentageBps`, `FixedMinor`, line-level vs order-level, stackable vs single.
- Confirm per-product `discountEligible` flag (currently hardcoded `true` in `CartModels.kt:93`, absent from `LocalProductEntity`).
- Confirm role authorization matrix (`DiscountAuthorizationPolicy`: max % / max fixed amount per role; supervisor PIN override rules linked to `C11`).
- Confirm Owner DTO updates to persist & accept: `discountAmountMinor`, `discountType`, `discountRateBps` (if `%`), `discountLabel`, `discountAuthorizedBy`.

### 4.2 Mixed Fixed-Amount Discount Across Taxable & Exempt Lines (`D-10`)
Cashier Phase A **explicitly rejects** `DiscountSpec.FixedMinor` spanning both taxable-eligible and exempt-eligible lines when `TaxConfiguration.Configured(rateBasisPoints > 0, applyAfterDiscount = true)` (`FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`, `FinancialEngine.kt:356-371`).

| Option | Behavior | Tax & Audit Implications |
|---|---|---|
| **Option 1: Proportional Allocation (Largest-Remainder)** | Apportion fixed discount proportionally across eligible line subtotals using `FinancialEngine.allocateProportionallyLargestRemainder` (`BigInteger`, earliest index breaks ties). | Fair & mathematically exact (`sum == total`); matches common retail invoice practice — **requires tax advisor sign-off** confirming jurisdiction acceptability. |
| **Option 2: Taxable-First Allocation** | Apply fixed discount to taxable-eligible lines first, spillover to exempt lines. | Minimizes customer tax bill; may be scrutinized depending on voucher/discount legal nature. |
| **Option 3: Exempt-First Allocation** | Apply fixed discount to exempt-eligible lines first, spillover to taxable lines. | Maximizes tax base; conservative for tax remittance, less intuitive for customers. |
| **Option 4 (Current Cashier Safe Default): Disallow Mixed Fixed Vouchers** | Keep `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` rejection; require cashiers to apply `%` discounts or per-line/separate-receipt vouchers instead. | Zero unapproved tax assumptions; simplest compliance posture for v1.0 if fixed vouchers are rare. |

**Status:** **NO option is activated.** Option 4 remains active in Cashier code until signed tax/business approval selects Options 1–3 or formally locks Option 4 for v1.0.

---

## 5. Catalog Versioning, Deactivation, Taxability & Modifiers (`C07`) — Decision `D-11`

**Decision Category:** **Technical + Product/Business**

- **Reconciling Missing Fields:**
  - `catalogVersion: Long` (monotonic per `businessId`) — missing on **both** Owner `CatalogSyncResponse` and Cashier `CatalogSyncPayload`. Must be added to both before Phase C.
  - `isActive: Boolean` — **present** on Cashier (`LocalProductEntity.isActive`), **missing** on Owner `CatalogSyncResponse`. Owner MUST supply `isActive` so deleted/archived items deactivate gracefully without breaking historical sale references.
  - `isTaxable: Boolean` — **present** on Cashier Room v5 (`LocalProductEntity.isTaxable`, default `true`), unconfirmed on Owner.
  - `discountEligible: Boolean` — **absent** from `LocalProductEntity` (present only in `FinancialLineInput`, hardcoded `true`). Add in Room v6 only if Owner defines per-product discount exclusions.
  - `modifierGroups` — **absent** from Cashier SQLite persistence (`CatalogEntities.kt:32-52`) and unconfirmed on Owner. Decide: defer modifiers to v1.1 OR define exact JSON/table schema for v1.0.
  - **Product Images:** Cashier currently uses zero-network bundled debug assets + local paths (no Coil enabled, `app/build.gradle.kts:115`). For 2 GB RAM devices, recommend **text-first or bounded compressed thumbnails** (no multi-MB image downloads).

---

## 6. Transaction DTO, Refund/Void & `customerId` Reconciliation (`C08`, `C10`, `C12`) — Decisions `D-12`, `D-13`, `D-14`

### 6.1 Transaction Push DTO (`C08` — `D-12`)
**Gap Summary Comparing Cashier `SaleSyncPayload` vs Reported Owner DTOs:**

| Field / Group | Cashier `SaleSyncPayload` | Owner DTO (Reported) | Action Needed for `v1.0` |
|---|---|---|---|
| `idempotencyKey`, `saleId`, `businessId`, `localReference` | Present | Uninspected | Lock `UNIQUE(businessId, idempotencyKey)` on Owner |
| `*Minor` integer totals & payments | Present (`Long`) | **`Double` ETB** | Align on `C05` (`Long` santim recommended) |
| `discountAmountMinor`, line `discountAllocationMinor` | Present | **Missing** | Add to Owner DTO |
| `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions` | Persisted locally in Room v5; **omitted from `SaleSyncPayload`** | Uninspected | Decide which fields are required on wire |
| `taxableBaseMinor`, `taxAmountMinor`, `taxMode`, `taxRateBasisPoints`, `isTaxable`, line `taxAllocationMinor`, `finalLineTotalMinor` | Present | Uninspected | Confirm Owner field names & validation rules |
| `shiftId` | **Missing** (`KJ-DB-005`) | Uninspected | Decide if v1 requires exact FK (`sales.shiftId` Room v6) |
| `ownerReference` (returned in `SaleSyncAck`) | Received in DTO; **not persisted in `sales`** | Uninspected | Decide whether Cashier persists authoritative receipt # (Room v6) |
| `customerId` | **Missing** (`0` hits) | **Missing** | `D-14` (`C12`) scope decision |
| `refund*` / `void*` | **Missing** (`0` hits) | **Missing** | `D-13` (`C10`) scope decision |
| Multi-tender payments (`payments[]`) | Single payment object in `SaleSyncPayload` | Uninspected | Confirm v1 is single-tender CASH only (or extensible array) |

### 6.2 Refunds & Voids Scope (`C10` — `D-13`)
- **Decision Category:** **Business Policy + Financial/Tax Compliance + Technical**
- **Options:**
  - *Option A:* **Defer Refunds/Voids to v1.1** (keep sales strictly immutable in v1.0; document out-of-scope manual Owner adjustment procedure).
  - *Option B:* **Include Full/Partial Refunds & Voids in v1.0** using separate append-only adjustment entities (`CREATE_REFUND` / `VOID_SALE`), supervisor PIN override (`C11`), exact capped line refund formula (`FinancialEngine.calculateCappedLineRefundMinor`), tax reversal documentation, and stock-restoration policy.

### 6.3 Customer Identity Scope (`C12` — `D-14`)
- **Decision Category:** **Business Scope + Legal/Privacy**
- **Options:**
  - *Option A:* **Defer `customerId` to v1.1** (omit on wire; anonymous walk-in retail cash POS in v1.0).
  - *Option B:* **Reserve optional nullable `customerId: String? = null`** in v1.0 DTO (minor-compatible hook, no customer lookup/credit UI yet).
  - *Option C:* **Full customer directory + credit/B2B buyer TIN in v1.0** (requires privacy/retention rules and Owner credit authorization policy).

---

## 7. Receipts, Fiscal Numbering & Business Timezone (`C13`) — Decision `D-15`

**Decision Category:** **Legal / Fiscal Compliance + Operational + Hardware (`KJ-BLK-002`)**

1. **Header Metadata:** Exact legal name, branch name, physical address, phone, TIN, VAT registration number, and footer disclaimer.
2. **Official Receipt Numbering:** Confirm whether `KJ-LOC-yyMMdd-XXXXXXXX` (UTC, 32-bit random suffix `KJ-FIN-005`) suffices offline as provisional ref before receiving sequential `ownerReference` — OR whether local tax law requires hardware fiscal device / pre-allocated contiguous receipt blocks per terminal.
3. **Canonical Timezone (`KJ-TMP-001`):** Wire timestamps stay **UTC epoch ms**; display/receipt formatting and "Today's Sales" day boundaries should use explicit IANA `businessTimeZoneId` (e.g., `"Africa/Addis_Ababa"` if operating in Ethiopia — **confirm with business owner**, do not assume).
4. **Hardware Spec (`KJ-BLK-002`):** ESC/POS printer model, BT/USB/LAN interface, 58mm vs 80mm paper width, Ethiopic script printing mode (bitmap raster vs resident font), cash drawer kick-out pin/policy.

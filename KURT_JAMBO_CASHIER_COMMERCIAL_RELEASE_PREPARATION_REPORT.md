# Kurt & Jambo Cashier — Commercial Release Preparation Report

**Date:** 2026-12-26  
**Scope:** Independent commercial installation preparation (read-only engineering verification, proposals, and release-readiness checklist).  
**Production Code / Gradle / Manifest / Room v5 Modifications:** **NONE** (zero files changed in `app/`, `gradle/`, `build.gradle.kts`, `settings.gradle.kts`, `metadata.json`, or `app/schemas/`).  
**Live Networking / Payment / Tax Changes:** **NONE** (fail-closed defaults preserved).  
**Owner Repository Note:** Owner repository is **not present** in this workspace. The reported Owner `300/300` test result is **externally reported — NOT re-verified here**. Cashier tests (`167/167`) **were freshly executed and verified** in this workspace.

---

## Executive Summary

| Area | Status | Verified Result |
|---|---|---|
| **Cashier Unit & Robolectric Tests** | **PASS (Fresh Run)** | **20 suites, 167/167 passed, 0 failures, 0 errors, 0 skipped** |
| **Debug APK Build (`assembleDebug`)** | **PASS** | `21,066,171 B` (`20.09 MB`) — `sha256: bfbc7474...` |
| **Release Kotlin + R8 Minification** | **PASS** | `classes.dex`: `3,053,564 B` (`2.91 MB`) raw / `~1.54 MB` compressed (**95.3% smaller** than debug DEX) |
| **Release Resource Shrinking** | **PASS (Optimization Found)** | `876,304 B` raw / `694,892 B` compressed; **leftover `374,570 B` fallback `.jpg` still bundled** |
| **Android Lint (Debug / Release)** | **PASS (0 Errors)** | Debug: `0` errors, `66` warnings · Release: `0` errors, `56` warnings |
| **Merged Release Manifest** | **CLEAN** | Zero `INTERNET`, zero `FirebaseInitProvider`, zero `FirebaseAppCheckDebugRegistrar` |
| **Room Database Baseline** | **FROZEN at v5** | `4.json` (`41,003 B`) and `5.json` (`41,241 B`) intact & verified |
| **Commercial Release Approval** | **BLOCKED (External)** | Pending approved `applicationId`, release upload keystore, `D-01–D-16` / `KJ-BLK-002`, and physical-device QA |

---

## 1. Unique Reverse-Domain `applicationId` Proposal (NOT Applied)

Do **not** apply any `applicationId` until the business owner confirms an owned, permanent domain or legal reverse-domain identifier. Google Play treats `applicationId` as permanent after the first upload.

### Proposed Format (Placeholder — No Business Domain Invented)

| Build Type | Proposed `applicationId` Template | Notes |
|---|---|---|
| **`release` (Production)** | `<reversed-verified-business-domain>.kurtjambo.cashier` | Must use lowercase ASCII letters/digits/dots only, start with a letter in each segment, no hyphens/underscores (example pattern only: `com.<verified-domain>.kurtjambo.cashier`). |
| **`debug` (QA Side-by-Side)** | `applicationIdSuffix = ".debug"` → `<reversed-verified-business-domain>.kurtjambo.cashier.debug` | Allows installing QA debug and commercial release side-by-side on the same terminal without overwriting production data. |
| **Kotlin `namespace` (Recommended)** | Keep `namespace = "com.example"` for v1.0 | Separates OS install identity (`applicationId`) from internal R-class/source package (`namespace`), avoiding unnecessary churn across `proguard-rules.pro`, imports, and Room schema paths. |

---

## 2. Configuration & Distribution Dependencies Affected by `applicationId` Change

Every dependency below was verified directly against live project files:

| Component / File | Verified Current Value | Impact When Changing `applicationId` Only | Additional Impact If Also Changing `namespace` / Source Package |
|---|---|---|---|
| `app/build.gradle.kts:16` (`defaultConfig.applicationId`) | `"com.example"` | **MUST update** to approved ID (and optionally add `applicationIdSuffix = ".debug"` on `buildTypes.debug`). | Same, plus update `android { namespace = ... }` (`app/build.gradle.kts:12`). |
| Merged Manifest `package` (`processReleaseMainManifest/AndroidManifest.xml:3`) | `package="com.example"` | **Auto-updated** by AGP during manifest merge. | Auto-updated. |
| Auto-generated permission (`processReleaseMainManifest/AndroidManifest.xml:12,15`) | `com.example.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | **Auto-updated** by AndroidX/AGP to `<new-id>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. | Auto-updated. |
| Startup provider authority (`processReleaseMainManifest/AndroidManifest.xml:41`) | `com.example.androidx-startup` | **Auto-updated** by AGP `${applicationId}` placeholder. | Auto-updated. |
| Google Play Console & Signing (`app/build.gradle.kts:28-34`) | `my-upload-key.jks`, `keyAlias = "upload"` | **New Play Console app listing required**; first upload permanently binds `applicationId` + Play App Signing certificate. | Same. |
| OS App Identity & Existing Device Data | Stored under `/data/user/0/com.example/` | **Installed as a brand-new app.** Existing `kurt_jambo_cashier.db`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`, and Android Keystore keys (`kj_cashier_session_key_v1`, `kj_owner_pairing_key_v1`) **will NOT migrate** from `com.example`. Document cutover or clean-install policy for any pilot terminals. | Same. |
| `app/src/main/java/com/example/ui/components/KJProductCard.kt:66,70,72` | `context.packageName` | **Safe (dynamic).** Uses `context.packageName` at runtime. | Safe. |
| `app/proguard-rules.pro:8-53` | 10 `-keepclassmembers enum com.example.domain.*` rules | **Safe (unchanged).** | **MUST update** all 10 enum FQCNs or R8 will break Room/prefs enum restoration! |
| `app/schemas/com.example.data.local.KurtJamboDatabase/{4,5}.json` | Directory tied to `KurtJamboDatabase` FQCN | **Safe (unchanged).** | **Breaks schema history path** unless moved and matched to new FQCN. |
| `google-services.json` (`app/build.gradle.kts:8,82`) | Absent (`MissingGoogleServicesStrategy.WARN`) | If Firebase is later enabled, `package_name` in `google-services.json` **must** match the new `applicationId` (or remove plugin if unused). | Same. |
| Future `FileProvider` / App Links / Deep Links | None present today | When adding receipt PDF sharing or deep links later, always use `${applicationId}.fileprovider` (never hardcode `com.example`). | Same. |
| Future Owner–Cashier Pairing Allowlist | None implemented yet | If Owner verifies Cashier package name/SHA-256 signature (`C01`), bind Owner to the new `applicationId` + release signing cert digest. | Same. |
| `metadata.json` / `strings.xml` / `settings.gradle.kts` | `"Kurt & Jambo Cashier"` | Already aligned; no change required for `applicationId`. | No change required. |
| `app/src/main/res/values/themes.xml` & `AndroidManifest.xml:27,31` | `Theme.MyApplication` | Optional hygiene rename to `Theme.KurtJamboCashier` (unrelated to `applicationId`). | Optional hygiene rename. |
| Test Suite (`KJStep2AProductionConfigTest.kt`, Robolectric tests) | Relative file paths & `ApplicationProvider.getApplicationContext()` | **Safe (dynamic).** | Update package declarations/imports across `app/src/test/`. |

---

## 3. Room `v5 → v6` Independent `deviceId` Migration Proposal (NOT Applied)

> **Status:** Proposal only. Room `v5` (`4.json`, `5.json`), `KurtJamboDatabase.kt`, and `SaleEntities.kt` remain **unchanged** until joint contract (`C01`/`C08`/`C09`) and migration approval.

### 3.1 Architecture Decision: Separate Device Identity Storage + Nullable Historical Column

1. **Per-Install `deviceId` Persistence (`DeviceIdentityStorage`):**  
   Store a randomly generated UUID v4 once per terminal install in a dedicated `SharedPreferences` file (`kj_device_identity_prefs.xml`). **Exclude it from BOTH `backup_rules.xml` and `data_extraction_rules.xml` (`<cloud-backup>` and `<device-transfer>`)** so restoring or cloning a device never duplicates an identity across two terminals. Do **not** use `ANDROID_ID`, IMEI, or MAC address.
2. **Database Schema (`sales.deviceId`):**  
   Add nullable `deviceId TEXT DEFAULT NULL` + composite index `index_sales_businessId_deviceId` to `sales`. Pre-v6 historical rows remain honestly `NULL` (never backfilled with a fake or newly generated ID).
3. **Batching Consideration:**  
   Per `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_V1_0_DRAFT.md` §5, coordinate before bumping `version = 6` to decide whether approved items (`shiftId`, `ownerReference`, `branchId`, `taxPolicyType`, `discountEligible`) should be bundled into a single `MIGRATION_5_6` instead of multiple schema bumps.

### 3.2 Copy-Ready Implementation Snippets (Do NOT Apply Yet)

#### A. `DeviceIdentityStorage.kt` *(proposed new file: `app/src/main/java/com/example/data/security/DeviceIdentityStorage.kt`)*
```kotlin
package com.example.data.security

import android.content.Context
import java.util.UUID

interface DeviceIdentityStorage {
  fun getOrCreateDeviceId(): String
}

class InMemoryDeviceIdentityStorage(
  private var cachedId: String? = null,
) : DeviceIdentityStorage {
  override fun getOrCreateDeviceId(): String {
    val existing = cachedId?.takeIf { it.isNotBlank() }
    if (existing != null) return existing
    return UUID.randomUUID().toString().also { cachedId = it }
  }
}

/**
 * Generates and persists a stable per-install UUID v4 without using hardware identifiers.
 * MUST be excluded from backup_rules.xml and data_extraction_rules.xml so cloned devices
 * never share the same terminal identity.
 */
class SharedPrefsDeviceIdentityStorage(
  context: Context,
) : DeviceIdentityStorage {
  private val prefs = context.applicationContext
    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @Synchronized
  override fun getOrCreateDeviceId(): String {
    val existing = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
    if (existing != null) return existing
    val created = UUID.randomUUID().toString()
    prefs.edit().putString(KEY_DEVICE_ID, created).commit()
    return created
  }

  companion object {
    const val PREFS_NAME = "kj_device_identity_prefs"
    private const val KEY_DEVICE_ID = "install_device_id_v1"
  }
}
```

#### B. Backup Exclusion Additions *(both `backup_rules.xml` and `data_extraction_rules.xml` `<cloud-backup>` + `<device-transfer>`)*
```xml
<!-- Exclude per-install device identity so restores/transfers never clone terminal IDs -->
<exclude domain="sharedpref" path="kj_device_identity_prefs.xml" />
```
Also add `"sharedpref" to "${SharedPrefsDeviceIdentityStorage.PREFS_NAME}.xml"` to `expectedSensitiveExcludes()` in `KJStep2AProductionConfigTest.kt`.

#### C. `SaleEntities.kt` — `LocalSaleEntity` Changes
```kotlin
@Entity(
  tableName = "sales",
  indices = [
    Index(value = ["idempotencyKey"], unique = true),
    Index(value = ["localReference"], unique = true),
    Index(value = ["businessId", "createdAtEpochMs"]),
    Index(value = ["businessId", "syncStatus"]),
    Index(value = ["businessId", "deviceId"]), // NEW in v6
  ],
)
data class LocalSaleEntity(
  // ... existing 24 columns unchanged ...
  val receiptCreatedAtEpochMs: Long,
  val deviceId: String? = null, // NEW in v6 (NULL for pre-v6 sales)
)
```

#### D. `KurtJamboDatabase.kt` — `version = 6` & `MIGRATION_5_6`
```kotlin
// Update @Database(..., version = 6, exportSchema = true)

/**
 * Explicit non-destructive migration from Phase A (v5) to v6.
 * Adds nullable `sales.deviceId` and composite index for per-terminal auditing without
 * fabricating historical device identities for pre-v6 sales.
 */
val MIGRATION_5_6: Migration = object : Migration(5, 6) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL(
      "ALTER TABLE `sales` ADD COLUMN `deviceId` TEXT DEFAULT NULL",
    )
    db.execSQL(
      "CREATE INDEX IF NOT EXISTS `index_sales_businessId_deviceId` ON `sales` (`businessId`, `deviceId`)",
    )
  }
}

// Register in getInstance():
// .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
```

#### E. `FinalizedSale`, `RoomSaleRepository`, & `SaleSyncPayload` Wiring
```kotlin
// PaymentAndSaleModels.kt -> FinalizedSale:
val deviceId: String? = null

// SaleFinalizerRepository.kt -> RoomSaleRepository constructor:
private val deviceIdentityStorage: DeviceIdentityStorage? = null // wire SharedPrefsDeviceIdentityStorage in MainActivity

// Inside finalizeCashSale() when constructing LocalSaleEntity:
deviceId = deviceIdentityStorage?.getOrCreateDeviceId()

// Inside toDomain():
deviceId = sale.deviceId

// OwnerSyncModels.kt -> SaleSyncPayload:
val deviceId: String? = null
// Inside fromFinalizedSale():
deviceId = sale.deviceId
```

#### F. Optional Read Query (`SaleDao.kt`)
```kotlin
@Query(
  """
  SELECT * FROM sales
  WHERE businessId = :businessId AND deviceId = :deviceId
  ORDER BY createdAtEpochMs DESC
  LIMIT :limit
  """,
)
suspend fun getSalesForDevice(
  businessId: String,
  deviceId: String,
  limit: Int = 50,
): List<LocalSaleEntity>
```

### 3.3 Copy-Ready Migration, Persistence & Rollback/Failure Tests

> **Note:** `androidx.room:room-testing` is not currently a dependency in `app/build.gradle.kts`, so this suite follows the exact `SQLiteDatabase` + Robolectric pattern already used in `KJPhaseAHardeningTest.kt` — **zero new dependencies required**.

```kotlin
package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.KurtJamboDatabase
import com.example.data.security.SharedPrefsDeviceIdentityStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * PROPOSED TEST SUITE — add only after Room v5 -> v6 migration is approved and implemented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomV5ToV6DeviceIdMigrationTest {

  private fun createV5SalesTableSql(): String = """
    CREATE TABLE IF NOT EXISTS `sales` (
      `saleId` TEXT NOT NULL,
      `idempotencyKey` TEXT NOT NULL,
      `localReference` TEXT NOT NULL,
      `businessId` TEXT NOT NULL,
      `cashierId` TEXT NOT NULL,
      `cashierDisplayName` TEXT NOT NULL,
      `sessionSource` TEXT NOT NULL,
      `createdAtEpochMs` INTEGER NOT NULL,
      `currencyCode` TEXT NOT NULL,
      `currencyFractionDigits` INTEGER NOT NULL,
      `subtotalMinor` INTEGER NOT NULL,
      `discountAmountMinor` INTEGER NOT NULL,
      `discountLabel` TEXT,
      `taxableBaseMinor` INTEGER NOT NULL,
      `taxAmountMinor` INTEGER NOT NULL,
      `taxMode` TEXT,
      `taxRateBasisPoints` INTEGER,
      `taxLabel` TEXT,
      `grandTotalMinor` INTEGER NOT NULL,
      `roundingMode` TEXT NOT NULL,
      `saleStatus` TEXT NOT NULL,
      `syncStatus` TEXT NOT NULL,
      `isProvisionalReference` INTEGER NOT NULL,
      `receiptCreatedAtEpochMs` INTEGER NOT NULL,
      PRIMARY KEY(`saleId`)
    )
  """.trimIndent()

  private fun seedV5Sale(db: SQLiteDatabase, saleId: String = "sale-v5-1") {
    db.execSQL(
      """
      INSERT INTO `sales` (
        `saleId`, `idempotencyKey`, `localReference`, `businessId`, `cashierId`,
        `cashierDisplayName`, `sessionSource`, `createdAtEpochMs`, `currencyCode`,
        `currencyFractionDigits`, `subtotalMinor`, `discountAmountMinor`, `discountLabel`,
        `taxableBaseMinor`, `taxAmountMinor`, `taxMode`, `taxRateBasisPoints`, `taxLabel`,
        `grandTotalMinor`, `roundingMode`, `saleStatus`, `syncStatus`,
        `isProvisionalReference`, `receiptCreatedAtEpochMs`
      ) VALUES (
        ?, 'idem-v5-1', 'KJ-LOC-261226-00000001', 'biz-1', 'cash-1',
        'Test Cashier', 'OWNER_AUTHENTICATED', 1766000000000, 'ETB',
        2, 10000, 0, NULL,
        10000, 0, NULL, 0, 'Tax',
        10000, 'HALF_UP', 'PENDING_OWNER_SYNC', 'PENDING',
        1, 1766000000000
      )
      """.trimIndent(),
      arrayOf(saleId),
    )
  }

  private fun openSupportDb(file: File, version: Int): SupportSQLiteOpenHelper =
    FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
        .name(file.absolutePath)
        .callback(object : SupportSQLiteOpenHelper.Callback(version) {
          override fun onCreate(db: SupportSQLiteDatabase) = Unit
          override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        })
        .build(),
    )

  @Test
  fun freshV6Database_containsDeviceIdColumnAndIndex() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val sdb = db.openHelper.writableDatabase
      val cols = mutableMapOf<String, Pair<Int, String?>>()
      sdb.query("PRAGMA table_info(`sales`)").use { c ->
        while (c.moveToNext()) {
          cols[c.getString(1)] = c.getInt(3) to c.getString(4) // notnull, dflt_value
        }
      }
      assertTrue("sales.deviceId column missing", cols.containsKey("deviceId"))
      assertEquals("sales.deviceId must be nullable (notnull=0)", 0, cols["deviceId"]?.first)

      val indexes = mutableSetOf<String>()
      sdb.query("PRAGMA index_list(`sales`)").use { c ->
        while (c.moveToNext()) indexes.add(c.getString(1))
      }
      assertTrue(
        "Composite index missing",
        indexes.contains("index_sales_businessId_deviceId"),
      )
    } finally {
      db.close()
    }
  }

  @Test
  fun migration5To6_preservesPreExistingSalesWithNullDeviceId() {
    val dbFile = File.createTempFile("kj_mig_5_6_", ".db").apply { delete() }
    try {
      SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
        raw.execSQL(createV5SalesTableSql())
        raw.execSQL("CREATE UNIQUE INDEX `index_sales_idempotencyKey` ON `sales` (`idempotencyKey`)")
        raw.execSQL("CREATE UNIQUE INDEX `index_sales_localReference` ON `sales` (`localReference`)")
        raw.execSQL("CREATE INDEX `index_sales_businessId_createdAtEpochMs` ON `sales` (`businessId`, `createdAtEpochMs`)")
        raw.execSQL("CREATE INDEX `index_sales_businessId_syncStatus` ON `sales` (`businessId`, `syncStatus`)")
        seedV5Sale(raw)
        raw.version = 5
      }

      openSupportDb(dbFile, version = 5).use { helper ->
        val sdb = helper.writableDatabase
        sdb.beginTransaction()
        try {
          KurtJamboDatabase.MIGRATION_5_6.migrate(sdb)
          sdb.version = 6
          sdb.setTransactionSuccessful()
        } finally {
          sdb.endTransaction()
        }

        assertEquals(6, sdb.version)
        sdb.query("SELECT saleId, grandTotalMinor, deviceId FROM sales WHERE saleId = 'sale-v5-1'").use { c ->
          assertTrue(c.moveToFirst())
          assertEquals("sale-v5-1", c.getString(0))
          assertEquals(10_000L, c.getLong(1))
          assertTrue("Historical v5 row must retain NULL deviceId", c.isNull(2))
        }
      }
    } finally {
      dbFile.delete()
    }
  }

  @Test
  fun migration5To6_rollsBackCleanlyOnMidMigrationFailure() {
    val dbFile = File.createTempFile("kj_mig_5_6_fail_", ".db").apply { delete() }
    try {
      SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
        raw.execSQL(createV5SalesTableSql())
        seedV5Sale(raw)
        raw.version = 5
      }

      openSupportDb(dbFile, version = 5).use { helper ->
        val sdb = helper.writableDatabase
        sdb.beginTransaction()
        try {
          KurtJamboDatabase.MIGRATION_5_6.migrate(sdb)
          // Inject deterministic post-ALTER failure before commit to verify SQLite DDL rollback
          sdb.execSQL("CREATE INDEX `bad_idx` ON `sales` (`non_existent_column`)")
          sdb.setTransactionSuccessful()
          fail("Expected SQLiteException for forced migration failure")
        } catch (_: SQLiteException) {
          // Expected
        } finally {
          sdb.endTransaction()
        }

        assertEquals("Version must stay 5 after rollback", 5, sdb.version)
        val hasDeviceIdCol = sdb.query("PRAGMA table_info(`sales`)").use { c ->
          var found = false
          while (c.moveToNext()) if (c.getString(1) == "deviceId") found = true
          found
        }
        assertTrue("ALTER TABLE must roll back inside transaction", !hasDeviceIdCol)
        sdb.query("SELECT COUNT(*), SUM(grandTotalMinor) FROM sales").use { c ->
          assertTrue(c.moveToFirst())
          assertEquals(1, c.getInt(0))
          assertEquals(10_000L, c.getLong(1))
        }
      }
    } finally {
      dbFile.delete()
    }
  }

  @Test
  fun deviceIdentityStorage_persistsStableUuidAcrossInstances() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(SharedPrefsDeviceIdentityStorage.PREFS_NAME, Context.MODE_PRIVATE)
      .edit().clear().commit()

    val first = SharedPrefsDeviceIdentityStorage(context).getOrCreateDeviceId()
    val second = SharedPrefsDeviceIdentityStorage(context).getOrCreateDeviceId()

    assertNotNull(first)
    assertTrue(first.isNotBlank())
    assertEquals("deviceId must remain stable across restarts", first, second)
    assertNotEquals("Must not be placeholder", "unknown", first)
  }
}
```

---

## 4. Verification of Offline Sales, Reporting, Backup/Restore & Fail-Closed Permissions

Fresh command executed: `./gradlew :app:testDebugUnitTest --rerun --console=plain` (**BUILD SUCCESSFUL** in `1m 1s`).

### 4.1 Complete Fresh Test Breakdown (`167/167` Passed)

| Test Suite | Tests | Fail | Err | Skip | Duration |
|---|---:|---:|---:|---:|---:|
| `ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 8.459s |
| `ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001s |
| `KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 6.339s |
| `KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 2.566s |
| `KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 2.693s |
| `KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.317s |
| `KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.036s |
| `KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 1.869s |
| `KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 1.930s |
| `KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 1.769s |
| `KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 1.036s |
| `KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 0.979s |
| `KJBatch10FinalApplicationRegressionTest` | 7 | 0 | 0 | 0 | 2.254s |
| `KJFin002FinancialEdgeCaseAuditTest` | 7 | 0 | 0 | 0 | 0.285s |
| `KJFinalSafeBatchRegressionTest` | 7 | 0 | 0 | 0 | 0.315s |
| `KJJointOwnerCompatibilityTest` | 10 | 0 | 0 | 0 | 0.319s |
| `KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.463s |
| `KJPhaseAHardeningTest` | 10 | 0 | 0 | 0 | 0.335s |
| `KJReceiptTimeZoneTest` | 4 | 0 | 0 | 0 | 0.008s |
| `KJStep2AProductionConfigTest` | 4 | 0 | 0 | 0 | 0.012s |
| **TOTAL (20 suites)** | **167** | **0** | **0** | **0** | **PASS** |

*Minor compiler warning observed during test compilation:* `KJJointOwnerCompatibilityTest.kt:286:36 Cast is redundant.`

### 4.2 Verified Control Summary

- **Offline Sales (`RoomSaleRepository` + `FinancialEngine`):**
  - Pure `Long` minor-unit math (`0` `java.time.*` calls in release DEX; `0` Float/Double tender math).
  - Atomic single-transaction persistence (`sales`, `sale_items`, `payments`, `local_sale_records`, `sync_outbox`, active cart clear); cart is preserved if write fails.
  - Mutex + unique DB `idempotencyKey` prevents duplicate sales on retries.
  - Production builds reject debug preview sessions (`isDebugBuild = BuildConfig.DEBUG`); preview rows are isolated as `BLOCKED_DEBUG_PREVIEW`.
  - Exact fail-closed `PaymentMethod.fromCodeOrNull(...)` prevents silent coercion of unrecognized payment codes to `CASH`.
  - External tender methods (`CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`, `CREDIT`) remain disabled fail-closed pending contract approval.
- **Reporting & Receipts (`RoomReportingRepository` + `ReceiptModels.kt`):**
  - Runs off main thread (`Dispatchers.IO`), strictly scoped by `businessId` and primary currency (explicitly flags mixed currencies rather than summing dissimilar currencies).
  - Bounded trend/export scans (`DEFAULT_TREND_SCAN_LIMIT = 2_000`, `DEFAULT_EXPORT_LIMIT = 1_000`).
  - `ReceiptModels.kt` supports injectable `TimeZone` (defaulting to `TimeZone.getDefault()`).
  - *Known pre-split limitation:* `SaleDao.kt`, `ReportingDao.kt`, and `StaffShiftDao.kt` still filter on `p.method = 'CASH'` / `MIN(method)` per `saleId`; update before enabling multi-row `split` payments.
- **Backup / Restore (`AndroidManifest.xml`, `backup_rules.xml`, `data_extraction_rules.xml`):**
  - `allowBackup="true"` with **both** `android:fullBackupContent="@xml/backup_rules"` (Android 7–11) and `android:dataExtractionRules="@xml/data_extraction_rules"` (Android 12+ `<cloud-backup>` AND `<device-transfer>`).
  - Verified exclusions cover all 6 sensitive files: `kurt_jambo_cashier.db`, `kurt_jambo_cashier.db-wal`, `kurt_jambo_cashier.db-shm`, `kurt_jambo_cashier.db-journal`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`.
  - *Pending reminder:* Also exclude `kj_device_identity_prefs.xml` when `MIGRATION_5_6` is approved.
- **Fail-Closed Permissions & Boundaries (`MainActivity.kt`, `StaffAndAccessModels.kt`, `OwnerSyncEngine.kt`):**
  - `FailClosedPermissionPolicy` + `CashierAccessGuard` deny all privileged operations without an Owner policy contract (and reject missing/expired/`DEBUG_PREVIEW` sessions or exceptions).
  - `FailClosedOwnerAuthRepository`, `FailClosedOwnerPairingGateway`, `FailClosedExternalPaymentGateway`, `UnavailableOwnerSyncTransport`, and `UnconfiguredReceiptPrinter` are wired directly in `MainActivity.kt`.
  - Zero runtime dangerous permissions requested; zero `INTERNET` permission in merged release manifest.

---

## 5. R8, Resource Shrinking & Release Configuration Review

Fresh commands executed:
- `./gradlew :app:assembleDebug :app:compileReleaseKotlin :app:minifyReleaseWithR8 :app:processReleaseMainManifest --console=plain` (**BUILD SUCCESSFUL**, `3m 12s`)
- `./gradlew :app:lintDebug :app:lintRelease --console=plain` (**BUILD SUCCESSFUL**, `2m 55s`)

### 5.1 Actual Measured Artifact Sizes & SHA-256 Digests

| Artifact | Size (Bytes / MB) | SHA-256 | Notes |
|---|---:|---|---|
| `app/build/outputs/apk/debug/app-debug.apk` | `21,066,171 B` (`20.09 MB`) | `bfbc747424d7d76838dc9bf2ef61f833b3a0d272e336db2d39f910105ebaabdf` | Debug DEX: `64,745,832 B` raw (`19,532,265 B` comp); RES: `799,374 B` raw; LIB: `37,392 B`; `res/raw/`: `0 B`. |
| `app/build/intermediates/dex/release/minifyReleaseWithR8/classes.dex` | `3,053,564 B` (`2.91 MB`) | `e02e82b4dbd063a56865ea0bda5bc60406a8fd2caa82787feb16e653d3a74e00` | Deflate/gzip estimate: `~1,538,905 B` (`1.47 MB`). **95.3% reduction** vs debug DEX raw. |
| `app/build/intermediates/shrunk_resources_proto_format/release/minifyReleaseWithR8/shrunk-resources-proto-format-release.ap_` | `699,960 B` (`0.67 MB`) | `551550bd93349b31d52b69df806ac20f826f8888d3749f785616c5e1ef0a5cb4` | 27 entries; `876,304 B` raw / `694,892 B` entry-compressed; `res/raw/`: `[]`. |
| `app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt` | `42,559,480 B` (`40.59 MB`) | `e2bb7ec943f299d95666dd844ba792f21fbb2a31449b395eed09e30518963bcf` | **Archive per release** for Play Console / crash de-obfuscation. |
| `app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml` | `3,405 B` | `5ac57c455fe9d4ddc239cf9934ba6dc39c086221fa8c3be98cac3e94e3f78171` | `minSdk=24`, `targetSdk=37`, `versionCode=1`, `versionName="1.0"`, zero `INTERNET`. |
| `app/schemas/com.example.data.local.KurtJamboDatabase/4.json` | `41,003 B` | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` | Preserved intact. |
| `app/schemas/com.example.data.local.KurtJamboDatabase/5.json` | `41,241 B` | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` | Preserved intact. |

*(Note: A signed release APK/AAB cannot be assembled yet because `my-upload-key.jks` and signing env vars are absent.)*

### 5.2 Release DEX String Verification
- `FirebaseAppCheckDebugRegistrar`: **0 hits**
- `FirebaseInitProvider`: **0 hits**
- `Ljava/time/`: **0 hits** (Android 7.0+ / API 24 compatible with zero desugaring overhead)
- `OwnerPaymentMethod`: **0 hits** (stripped cleanly while unused by Room/live sync)
- `DEBUG_PREVIEW`: **22 hits** (expected — enum constants/rejection strings for `BLOCKED_DEBUG_PREVIEW` & fail-closed checks; not active debug sign-in)
- `kurt_jambo_cashier.db`: **1 hit**

### 5.3 Actionable Release Configuration Findings (NOT Modified Yet)

1. **Duplicate `374,570 B` fallback `.jpg` still bundled in shrunk release resources (`KJ-RES-001` remainder):**  
   `app/src/main/res/drawable/kj_launcher_icon_1797758161546.jpg` (`sha256: 2b0c83a3179923b870e3c716fd8b40620ade61774daac1180cc442782767625c`) is retained in `shrunk-resources-proto-format-release.ap_` (`374,570 B` raw / `354,717 B` compressed = **42.7% raw / 51.0% compressed** of total shrunk resources!) because `ic_launcher_foreground.xml` references `@drawable/kj_launcher_icon_1797758161546` and the densityless `.jpg` remains alongside the 5 WebP assets (`drawable-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}`, only `20,004 B` total). Removing that `.jpg` cuts shrunk release resources roughly in half and clears the sole release lint `IconLocation` warning.
2. **Release Lint `IconLauncherShape` (5 warnings):**  
   Legacy pre-API-26 `mipmap-{mdpi..xxxhdpi}/ic_launcher.png` fill the square bounds; acceptable for Android 7.x or polish later with transparent outer padding.
3. **`isCrunchPngs = false` (`app/build.gradle.kts:45`):**  
   Consider `true` (or converting legacy `mipmap-*/ic_launcher*.png` to WebP) if further APK savings are desired (~188 KB across mipmaps).
4. **`material-icons-extended` (`app/build.gradle.kts:101`):**  
   Still active in `implementation(...)`. R8 strips unused icons in release (`classes.dex` = `2.91 MB`), but removing it and keeping only used icons / `material-icons-core` would dramatically shrink debug APK builds and compile time.
5. **`proguard-rules.pro` watch item:**  
   All 10 Room/prefs persisted enums are protected. Add `OwnerPaymentMethod` only if it is later persisted or serialized by enum name.
6. **`google-services` plugin (`app/build.gradle.kts:8,82`):**  
   Still active with `MissingGoogleServicesStrategy.WARN` while `app/google-services.json` is absent. Remove if Firebase will remain unused, or add a real file matching the approved `applicationId`.
7. **Lint Summary:**  
   - **Debug:** `0` fatal/error, `66` warnings (`GradleDependency: 22`, `PluralsCandidate: 16`, `NewerVersionAvailable: 8`, `IconLauncherShape: 5`, `IconLocation: 5` [4 debug sample `.jpg`s + 1 main icon `.jpg`], `UnusedResources: 4` [debug sample `.jpg`s], `UseKtx: 4`, `AndroidGradlePluginVersion: 2`).  
   - **Release:** `0` fatal/error, `56` warnings (`GradleDependency: 19`, `PluralsCandidate: 16`, `NewerVersionAvailable: 9`, `IconLauncherShape: 5`, `UseKtx: 4`, `AndroidGradlePluginVersion: 2`, `IconLocation: 1` [main icon `.jpg`]).
8. **Lightweight & Legacy Android (`minSdk = 24`, ~2 GB RAM):**  
   Verified clean: no `java.time`, no Firebase SDK/init provider, no background polling services, no `INTERNET` permission, `37 KB` native libs (debug), `2.91 MB` raw / `~1.47 MB` compressed release DEX.

---

## 6. Commercial Release-Readiness Checklist

### 6.1 Missing Credentials & Signing Inputs (Exact List)
- [ ] **Release Upload Keystore:** `my-upload-key.jks` (currently **MISSING**; only `debug.keystore` [`2,650 B`] exists).
- [ ] **`KEYSTORE_PATH`** environment variable / secret (defaults to `${rootDir}/my-upload-key.jks`).
- [ ] **`STORE_PASSWORD`** environment variable / secret (currently unset).
- [ ] **`KEY_PASSWORD`** environment variable / secret (currently unset).
- [ ] **Key alias confirmation:** confirm alias matches hardcoded `keyAlias = "upload"` in `app/build.gradle.kts:32`.
- [ ] **Offline backup** of upload keystore & credentials in an encrypted company vault + Google Play App Signing enrollment.
- [ ] **Optional `app/google-services.json`:** currently **MISSING** — confirm either "remove `google-services` plugin" or supply config matching final `applicationId`.
- [ ] **`.env`:** currently **MISSING** (no API keys required today per `.env.example`; required only if future third-party APIs are added).
- [ ] **Archive `mapping.txt`** (`42.56 MB`) for the signed release build matching the shipped `versionCode`.

### 6.2 Pending Business, Contract & Legal Approvals
- [ ] **`KJ-REL-001`:** Business-approved reverse-domain `applicationId` (and clean-install vs cutover decision from `com.example`).
- [ ] **`KJ-RES-001` cleanup approval:** Delete `app/src/main/res/drawable/kj_launcher_icon_1797758161546.jpg` (`374,570 B`) and re-verify release launcher icon rendering.
- [ ] **`D-01–D-15`:** Signed Owner–Cashier contract decisions (transport, TTL, pairing, multi-branch, sync queue, money wire format, tax/discount/mixed-discount policy, catalog versioning/`isActive`, transaction DTO/`split`/`shiftId`, refunds/voids, `customerId`, receipt headers/TIN/VAT/TZ/fiscal numbering).
- [ ] **`D-16`:** Direct audit of Owner repository & Room `v12` schema (confirming Owner `300/300` tests in Owner workspace).
- [ ] **`MIGRATION_5_6` approval:** Decide whether to ship `deviceId` alone or bundled with `shiftId` / `ownerReference` / other approved fields.
- [ ] **`KJ-BLK-002`:** Physical ESC/POS printer model, interface (BT/USB/LAN), paper width (58mm/80mm), Ethiopic script support, and cash drawer policy.
- [ ] **Version bump policy:** Confirm initial commercial `versionCode` / `versionName` (currently `1` / `"1.0"`).

### 6.3 Required Physical-Device Qualification Matrix (`KJ-VIS-001` — NOT Yet Run)

Test the **signed R8 release APK/AAB** on **both**: (a) an **~2 GB RAM Android 7.0–9.0 device (API 24–28)** and (b) a **modern Android 12–15 device (API 31–35)**.

- [ ] Fresh signed release installation, launcher icon rendering (adaptive API 26+ & legacy API 24–25), and app label (`Kurt & Jambo Cashier`).
- [ ] Upgrade installation with data preservation (same `applicationId` & signing key, incremented `versionCode`).
- [ ] Full offline sale lifecycle: catalog browse, cart modifiers, integer cash tender, atomic finalization, restart/process-death persistence, duplicate-tap idempotency.
- [ ] Receipts: layout, timezone correctness (`Africa/Addis_Ababa` or approved IANA TZ), native share sheet, and physical ESC/POS printing (`KJ-BLK-002`).
- [ ] Transaction History & Reports: pagination, date boundaries, currency separation, CSV/text export latency on realistic dataset (500–2,000+ sales).
- [ ] Backup & device-transfer dry-run (`adb shell bmgr`): confirm `kurt_jambo_cashier.db` (`-wal`/`-shm`/`-journal`), `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`, and (post-v6) `kj_device_identity_prefs.xml` are **excluded**.
- [ ] Android Keystore TEE/StrongBox encryption/decryption & fail-closed recovery on corrupted prefs.
- [ ] Performance telemetry on ~2 GB RAM device: cold start time, PSS/heap RAM during catalog + checkout + reports, frame times / jank, APK install size, thermal/battery behavior.
- [ ] Accessibility & ergonomics: TalkBack focus/labels, 48 dp touch targets, system font scaling (`1.0x`–`1.5x+`), portrait/landscape rotation, compact screens (<= 360 dp wide).
- [ ] Confirm **zero** unexpected network traffic and clean fail-closed UX on unconfigured Owner Sync / external payments / privileged operations.

---

## 7. Remaining Commercial Blockers (Summary)

1. **`KJ-REL-001` (OPEN):** Unapproved production reverse-domain `applicationId` (currently `"com.example"`).
2. **`KJ-CFG-004` (OPEN):** Missing release signing keystore (`my-upload-key.jks`) and `STORE_PASSWORD` / `KEY_PASSWORD` secrets.
3. **`KJ-VIS-001` (OPEN):** No physical-device qualification (~2 GB RAM Android 7.0+ and modern Android 12+ devices, backup dry-run, performance telemetry).
4. **`KJ-BLK-002` (OPEN):** Unspecified physical ESC/POS printer hardware / Ethiopic script spec.
5. **`D-01–D-16` (PENDING):** Unsigned Owner–Cashier contract & business policies (tax, discounts, payments/`split`, receipts/TIN/VAT, refunds, `MIGRATION_5_6` scope, and direct Owner repo verification).
6. **`KJ-RES-001` Remainder (MINOR — HIGH ROI):** `374,570 B` fallback `.jpg` still retained in shrunk release resources alongside the `20 KB` WebP icon set.

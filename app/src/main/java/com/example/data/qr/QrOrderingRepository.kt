package com.example.data.qr

import androidx.room.withTransaction
import com.example.data.local.CatalogDao
import com.example.data.local.InventoryMovementDao
import com.example.data.local.InventoryMovementEntity
import com.example.data.local.InventoryMovementType
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.SaleDao
import com.example.data.local.SecurityAuditLogger
import com.example.data.payment.SaleFinalizerRepository
import com.example.data.security.FinancialConfigStorage
import com.example.data.security.PinHashVerifier
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.qr.BeaconInfo
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.CustomerOrderItem
import com.example.domain.qr.DiningTable
import com.example.domain.qr.LocalStaffAccount
import com.example.domain.qr.OrderSubmissionItemInput
import com.example.domain.qr.PublicMenuItemDto
import com.example.domain.qr.QrAccessResult
import com.example.domain.qr.QrApiErrorCodes
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderAuditEvent
import com.example.domain.qr.QrOrderStateMachine
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderSubmitRequest
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrOrderingOperation
import com.example.domain.qr.QrPaymentStatus
import com.example.domain.qr.QrRoleAccessPolicy
import com.example.domain.qr.QrSessionHandshakeRequest
import com.example.domain.qr.QrSessionHandshakeResponse
import com.example.domain.qr.StaffRole
import com.example.domain.sync.SyncedDiningTable
import com.example.domain.qr.PublicMenuBundle
import com.example.domain.qr.PublicMenuCategoryDto
import com.example.domain.qr.QrMenuBanner
import com.example.domain.qr.QrMenuCmsSnapshot
import com.example.data.local.PhoneNormalizer
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialLineInput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

sealed class QrRepoResult<out T> {
  data class Success<T>(val value: T, val httpStatus: Int = 200) : QrRepoResult<T>()
  data class Error(val httpStatus: Int, val code: String, val message: String) : QrRepoResult<Nothing>()
}

data class AuthenticatedStaffContext(
  val staffId: String,
  val businessId: String,
  val displayName: String,
  val role: StaffRole,
  val deviceId: String,
  val assignedTableIds: Set<String> = emptySet(),
)

data class QrSettlementResult(
  val order: CustomerOrder,
  val saleResult: SaleFinalizationResult.Success,
  val wasAlreadySettled: Boolean,
  val inventoryDeductedNow: Boolean,
)

data class OwnerTableSyncResult(
  val acceptedCount: Int,
  val updatedCount: Int,
  val unchangedCount: Int,
  val rejectedReasons: Map<String, String> = emptyMap(),
)

/**
 * Core business logic for KJ SMART BUSINESS 3Y Customer QR Ordering & Waiter role.
 *
 * Security & financial invariants enforced on every call:
 * 1. Constant-time table HMAC-SHA256 verification scoped to exact `businessId`, `tableId`, `qrVersion`.
 * 2. Customer `sessionToken` is opaque CSPRNG 256-bit; ONLY its SHA-256 hash is stored in SQLite.
 * 3. Server-side catalog pricing is strictly authoritative: client prices/totals/paymentStatus never exist.
 * 4. Every submitted customer order starts as `status = PENDING` and `paymentStatus = UNPAID`.
 * 5. Idempotent order submission (`businessId` + `idempotencyKey` unique index).
 * 6. Waiter accounts can NEVER settle payments, mark `PAID`, or call `SaleFinalizerRepository`.
 * 7. Payment settlement links to `SaleTransaction` via `qro-sale:<biz>:<orderId>` and deducts
 *    tracked inventory EXACTLY ONCE via atomic compare-and-swap (`claimInventoryDeduction`).
 * 8. All staff PINs are hashed with PBKDF2-HMAC-SHA256 (120,000 iterations) and wiped in `finally`.
 */
class QrOrderingRepository(
  private val qrDao: QrOrderingDao,
  private val catalogDao: CatalogDao,
  private val saleDao: SaleDao,
  private val saleFinalizer: SaleFinalizerRepository,
  private val tokenStorage: QrTokenStorage,
  private val financialConfigStorage: FinancialConfigStorage? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val onSaleSettled: (() -> Unit)? = null,
  private val menuCmsStore: QrMenuCmsStore? = null,
  private val inventoryMovementDao: InventoryMovementDao? = null,
  private val auditLogger: SecurityAuditLogger? = null,
  private val database: KurtJamboDatabase? = null,
) {
  private val settlementMutex = Mutex()

  private class DuplicateInventoryMovementRollback : RuntimeException()

  private data class InventoryDeductionResult(
    val allSatisfied: Boolean,
    val deductedNow: Boolean,
  )

  // --- Reactive Observers ---

  fun observeTables(businessId: String): Flow<List<DiningTable>> =
    qrDao.observeTables(businessId.trim()).map { list -> list.map { it.toDomain() } }

  fun observeOrders(businessId: String, limit: Int = 200): Flow<List<CustomerOrder>> =
    qrDao.observeOrders(businessId.trim(), limit).map { entities ->
      if (entities.isEmpty()) emptyList()
      else {
        val itemsByOrder = withContext(ioDispatcher) {
          entities.map { it.orderId }.chunked(500)
            .flatMap { qrDao.getOrderItemsByOrderIds(businessId.trim(), it) }
            .groupBy { it.orderId }
        }
        entities.map { it.toDomain(itemsByOrder[it.orderId].orEmpty()) }
      }
    }

  fun observePendingOrderCount(businessId: String): Flow<Int> =
    qrDao.observePendingOrderCount(businessId.trim())

  fun observeStaffAccounts(businessId: String): Flow<List<LocalStaffAccount>> =
    qrDao.observeStaffAccounts(businessId.trim()).map { list -> list.map { it.toDomain() } }

  // --- Business Identity & Staff Token ---

  fun getOrCreateStaffToken(businessId: String): String {
    val cleanBiz = businessId.trim()
    require(cleanBiz.isNotEmpty()) { "businessId is required" }
    return tokenStorage.getOrCreateStaffToken(cleanBiz)
  }

  fun rotateStaffToken(businessId: String): String =
    tokenStorage.rotateStaffToken(businessId.trim())

  fun verifyStaffToken(businessId: String, providedToken: String?): Boolean {
    if (providedToken.isNullOrBlank()) return false
    val expected = tokenStorage.getStaffToken(businessId.trim()) ?: return false
    return QrCryptoHelper.constantTimeEquals(expected, providedToken.trim())
  }

  internal fun getStaffTokenForBusiness(businessId: String): String? =
    tokenStorage.getStaffToken(businessId.trim())

  suspend fun buildBeacon(
    businessId: String,
    port: Int = QrOrderingContract.QR_ORDERING_DEFAULT_PORT,
    defaultBusinessName: String = "Kurt & Jambo Restaurant",
  ): BeaconInfo = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val settings = qrDao.getServerSettings(cleanBiz)
    val cms = menuCmsStore?.load(cleanBiz)
    val nameEn = cms?.businessNameEnglish?.takeIf { it.isNotBlank() }
      ?: settings?.businessNameEnglish?.takeIf { it.isNotBlank() }
      ?: defaultBusinessName
    val nameAm = cms?.businessNameAmharic?.takeIf { it.isNotBlank() }
      ?: settings?.businessNameAmharic?.takeIf { it.isNotBlank() }
      ?: "ኩርት እና ጃምቦ"
    BeaconInfo(
      contractVersion = QrOrderingContract.QR_CONTRACT_VERSION,
      service = QrOrderingContract.BEACON_SERVICE_ID,
      businessId = cleanBiz,
      businessNameEnglish = nameEn,
      businessNameAmharic = nameAm,
      port = port,
      serverTimeEpochMs = clockMs(),
      nsdServiceType = QrOrderingContract.NSD_SERVICE_TYPE,
      hostRole = "CASHIER_LOCAL_HOST",
    )
  }

  suspend fun saveBusinessNames(
    businessId: String,
    englishName: String,
    amharicName: String,
  ) = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val token = tokenStorage.getOrCreateStaffToken(cleanBiz)
    val existing = qrDao.getServerSettings(cleanBiz)
    qrDao.upsertServerSettings(
      QrServerSettingsEntity(
        businessId = cleanBiz,
        staffTokenHashSha256 = QrCryptoHelper.sha256Hex(token),
        hostEnabled = existing?.hostEnabled ?: true,
        preferredPort = existing?.preferredPort ?: QrOrderingContract.QR_ORDERING_DEFAULT_PORT,
        businessNameEnglish = englishName.trim().ifBlank { "Kurt & Jambo" },
        businessNameAmharic = amharicName.trim().ifBlank { "ኩርት እና ጃምቦ" },
        updatedAtEpochMs = clockMs(),
      ),
    )
  }

  // --- Dining Tables & QR Secret Management ---

  suspend fun createDiningTable(
    session: CashierSession?,
    businessId: String,
    displayName: String,
    zoneLabel: String = "",
    assignedWaiterId: String? = null,
  ): QrRepoResult<DiningTable> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkSession(session, QrOrderingOperation.MANAGE_TABLES_AND_QR, businessId, clockMs())
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    val cleanName = QrCryptoHelper.sanitizeCustomerText(displayName, 40)
    if (cleanName.isBlank()) {
      return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Table name is required.")
    }
    val now = clockMs()
    val cleanBiz = businessId.trim()
    val tableId = "tbl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
    val rawSecret = QrCryptoHelper.generateTableSecret()
    if (!tokenStorage.storeTableSecret(cleanBiz, tableId, rawSecret)) {
      return@withContext QrRepoResult.Error(
        500,
        QrApiErrorCodes.INTERNAL_ERROR,
        "Unable to encrypt table QR secret safely on this device.",
      )
    }
    val entity = QrDiningTableEntity(
      tableId = tableId,
      businessId = cleanBiz,
      displayName = cleanName,
      zoneLabel = QrCryptoHelper.sanitizeCustomerText(zoneLabel, 32),
      qrTokenSecret = KEYSTORE_SECRET_SENTINEL,
      qrVersion = QrOrderingContract.DEFAULT_TABLE_QR_VERSION,
      isActive = true,
      assignedWaiterId = assignedWaiterId?.trim()?.takeIf { it.isNotEmpty() },
      createdAtEpochMs = now,
      updatedAtEpochMs = now,
    )
    qrDao.upsertTable(entity)
    QrRepoResult.Success(entity.toDomain(resolvedSecret = rawSecret), 201)
  }

  suspend fun rotateTableQrSecret(
    session: CashierSession?,
    businessId: String,
    tableId: String,
  ): QrRepoResult<DiningTable> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkSession(session, QrOrderingOperation.MANAGE_TABLES_AND_QR, businessId, clockMs())
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (tokenStorage.isOwnerManagedTable(cleanBiz, cleanTid)) {
      return@withContext QrRepoResult.Error(
        403,
        QrApiErrorCodes.FORBIDDEN,
        "Owner-managed table QR codes cannot be rotated on Cashier. Update this table in Kurt & Jambo Owner and sync.",
      )
    }
    val existing = qrDao.getTable(cleanBiz, cleanTid)
      ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.INVALID_TABLE_QR, "Table not found.")
    val newVersion = existing.qrVersion + 1
    val newSecret = QrCryptoHelper.generateTableSecret()
    if (!tokenStorage.storeTableSecret(existing.businessId, existing.tableId, newSecret)) {
      return@withContext QrRepoResult.Error(
        500,
        QrApiErrorCodes.INTERNAL_ERROR,
        "Unable to encrypt rotated table QR secret safely on this device.",
      )
    }
    val now = clockMs()
    qrDao.rotateTableSecret(existing.businessId, existing.tableId, KEYSTORE_SECRET_SENTINEL, newVersion, now)
    val updated = qrDao.getTable(existing.businessId, existing.tableId)
      ?: return@withContext QrRepoResult.Error(500, QrApiErrorCodes.INTERNAL_ERROR, "Unable to reload rotated table.")
    QrRepoResult.Success(updated.toDomain(resolvedSecret = newSecret))
  }

  /**
   * Persists authoritative dining tables received from Owner over authenticated encrypted LAN v2.
   *
   * Strict Owner-authority guarantees:
   * - Never generates replacement QR secrets.
   * - Rejects cross-business `tableId` collisions and mismatched `businessId` records.
   * - Rejects QR version downgrades and same-version secret conflicts (never invalidates stickers).
   * - Stores secrets exclusively via [QrTokenStorage] AES-256-GCM storage; SQLite stores only sentinel.
   * - Safe and idempotent on repeated synchronization.
   */
  suspend fun syncOwnerTables(
    businessId: String,
    tables: List<SyncedDiningTable>,
    syncedAtEpochMs: Long = clockMs(),
  ): OwnerTableSyncResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) {
      return@withContext OwnerTableSyncResult(
        acceptedCount = 0,
        updatedCount = 0,
        unchangedCount = 0,
        rejectedReasons = mapOf("*" to "EMPTY_BUSINESS_ID"),
      )
    }
    if (tables.isEmpty()) {
      return@withContext OwnerTableSyncResult(acceptedCount = 0, updatedCount = 0, unchangedCount = 0)
    }

    val toUpsert = ArrayList<QrDiningTableEntity>(tables.size)
    val rejected = LinkedHashMap<String, String>()
    var accepted = 0
    var updated = 0
    var unchanged = 0

    for (incoming in tables) {
      val cleanTid = incoming.tableId.trim()
      if (cleanTid.isEmpty()) {
        rejected["<blank>"] = "EMPTY_TABLE_ID"
        continue
      }
      val incomingBiz = incoming.businessId.trim()
      if (incomingBiz.isNotEmpty() && !QrCryptoHelper.constantTimeEquals(cleanBiz, incomingBiz)) {
        rejected[cleanTid] = "BUSINESS_MISMATCH"
        continue
      }
      val cleanName = QrCryptoHelper.sanitizeCustomerText(incoming.displayName, 40)
      if (cleanName.isBlank()) {
        rejected[cleanTid] = "INVALID_DISPLAY_NAME"
        continue
      }
      if (incoming.qrVersion < 1) {
        rejected[cleanTid] = "INVALID_QR_VERSION"
        continue
      }
      val incomingSecret = incoming.qrTokenSecret?.trim()?.takeIf { it.isNotEmpty() }
      if (incomingSecret != null) {
        val decoded = QrCryptoHelper.base64UrlDecode(incomingSecret)
        if (decoded == null || decoded.size < MIN_TABLE_SECRET_BYTES) {
          rejected[cleanTid] = "INVALID_QR_SECRET"
          continue
        }
      }

      val existingAny = qrDao.getTableByIdAnyBusiness(cleanTid)
      if (existingAny != null && !QrCryptoHelper.constantTimeEquals(cleanBiz, existingAny.businessId)) {
        rejected[cleanTid] = "CROSS_BUSINESS_TABLE_ID_COLLISION"
        continue
      }
      val existing = existingAny
      val cleanZone = QrCryptoHelper.sanitizeCustomerText(incoming.zoneLabel, 32)
      val cleanWaiter = incoming.assignedWaiterId?.trim()?.takeIf { it.isNotEmpty() }
      val createdAt = if (incoming.createdAtEpochMs > 0L) incoming.createdAtEpochMs else (existing?.createdAtEpochMs ?: syncedAtEpochMs)
      val updatedAt = if (incoming.updatedAtEpochMs > 0L) incoming.updatedAtEpochMs else syncedAtEpochMs

      if (existing == null) {
        if (incomingSecret == null) {
          rejected[cleanTid] = "MISSING_QR_SECRET"
          continue
        }
        if (!tokenStorage.storeTableSecret(cleanBiz, cleanTid, incomingSecret)) {
          rejected[cleanTid] = "SECRET_STORAGE_UNAVAILABLE"
          continue
        }
        tokenStorage.markOwnerManagedTable(cleanBiz, cleanTid)
        toUpsert.add(
          QrDiningTableEntity(
            tableId = cleanTid,
            businessId = cleanBiz,
            displayName = cleanName,
            zoneLabel = cleanZone,
            qrTokenSecret = KEYSTORE_SECRET_SENTINEL,
            qrVersion = incoming.qrVersion,
            isActive = incoming.isActive,
            assignedWaiterId = cleanWaiter,
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = updatedAt,
          ),
        )
        accepted++
      } else {
        val existingSecret = resolveTableSecret(existing)
        when {
          incoming.qrVersion < existing.qrVersion -> {
            rejected[cleanTid] = "VERSION_DOWNGRADE_REJECTED"
          }
          incoming.qrVersion == existing.qrVersion -> {
            if (incomingSecret != null && existingSecret.isNotBlank() &&
              !QrCryptoHelper.constantTimeEquals(incomingSecret, existingSecret)
            ) {
              rejected[cleanTid] = "SECRET_MISMATCH_SAME_VERSION"
              continue
            }
            val effectiveSecret = incomingSecret ?: existingSecret
            if (effectiveSecret.isBlank()) {
              rejected[cleanTid] = "MISSING_QR_SECRET"
              continue
            }
            var dbSecretColumn = existing.qrTokenSecret
            if (dbSecretColumn != KEYSTORE_SECRET_SENTINEL) {
              if (tokenStorage.storeTableSecret(cleanBiz, cleanTid, effectiveSecret)) {
                dbSecretColumn = KEYSTORE_SECRET_SENTINEL
              }
            } else if (tokenStorage.loadTableSecret(cleanBiz, cleanTid).isNullOrBlank()) {
              if (!tokenStorage.storeTableSecret(cleanBiz, cleanTid, effectiveSecret)) {
                rejected[cleanTid] = "SECRET_STORAGE_UNAVAILABLE"
                continue
              }
            }
            tokenStorage.markOwnerManagedTable(cleanBiz, cleanTid)
            val changed = existing.displayName != cleanName ||
              existing.zoneLabel != cleanZone ||
              existing.isActive != incoming.isActive ||
              existing.assignedWaiterId != cleanWaiter ||
              existing.qrTokenSecret != dbSecretColumn
            if (changed) {
              toUpsert.add(
                existing.copy(
                  displayName = cleanName,
                  zoneLabel = cleanZone,
                  qrTokenSecret = dbSecretColumn,
                  isActive = incoming.isActive,
                  assignedWaiterId = cleanWaiter,
                  updatedAtEpochMs = updatedAt,
                ),
              )
              updated++
            } else {
              unchanged++
            }
          }
          else -> {
            if (incomingSecret == null) {
              rejected[cleanTid] = "MISSING_QR_SECRET"
              continue
            }
            if (!tokenStorage.storeTableSecret(cleanBiz, cleanTid, incomingSecret)) {
              rejected[cleanTid] = "SECRET_STORAGE_UNAVAILABLE"
              continue
            }
            tokenStorage.markOwnerManagedTable(cleanBiz, cleanTid)
            toUpsert.add(
              QrDiningTableEntity(
                tableId = cleanTid,
                businessId = cleanBiz,
                displayName = cleanName,
                zoneLabel = cleanZone,
                qrTokenSecret = KEYSTORE_SECRET_SENTINEL,
                qrVersion = incoming.qrVersion,
                isActive = incoming.isActive,
                assignedWaiterId = cleanWaiter,
                createdAtEpochMs = createdAt,
                updatedAtEpochMs = updatedAt,
              ),
            )
            updated++
          }
        }
      }
    }

    if (toUpsert.isNotEmpty()) {
      qrDao.upsertTablesAtomically(toUpsert)
    }
    OwnerTableSyncResult(
      acceptedCount = accepted,
      updatedCount = updated,
      unchangedCount = unchanged,
      rejectedReasons = rejected,
    )
  }

  suspend fun getTableCount(businessId: String): Int = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) 0 else qrDao.getTableCount(cleanBiz)
  }

  /**
   * Returns synchronized table identities with QR secrets stripped for Waiter/staff APIs.
   */
  suspend fun listTablesForStaff(businessId: String): List<DiningTable> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext emptyList()
    qrDao.getTables(cleanBiz).map { it.toDomain(resolveSecret = false) }
  }

  suspend fun setTableActive(
    session: CashierSession?,
    businessId: String,
    tableId: String,
    isActive: Boolean,
  ): QrRepoResult<Unit> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkSession(session, QrOrderingOperation.MANAGE_TABLES_AND_QR, businessId, clockMs())
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    qrDao.setTableActive(businessId.trim(), tableId.trim(), isActive, clockMs())
    QrRepoResult.Success(Unit)
  }

  suspend fun assignWaiterToTable(
    session: CashierSession?,
    businessId: String,
    tableId: String,
    waiterId: String?,
  ): QrRepoResult<Unit> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkSession(session, QrOrderingOperation.MANAGE_TABLES_AND_QR, businessId, clockMs())
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    qrDao.assignWaiterToTable(
      businessId = businessId.trim(),
      tableId = tableId.trim(),
      waiterId = waiterId?.trim()?.takeIf { it.isNotEmpty() },
      updatedAtEpochMs = clockMs(),
    )
    QrRepoResult.Success(Unit)
  }

  suspend fun getTable(businessId: String, tableId: String): DiningTable? = withContext(ioDispatcher) {
    qrDao.getTable(businessId.trim(), tableId.trim())?.toDomain()
  }

  suspend fun verifyTableQr(
    businessId: String,
    tableId: String,
    qrVersion: Int,
    sig: String,
  ): QrRepoResult<DiningTable> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty() || qrVersion < 1 || sig.isBlank()) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "Invalid table QR parameters.")
    }
    val table = qrDao.getTable(cleanBiz, cleanTid)
      ?: return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "Table QR code is not recognized for this business.")
    if (!table.isActive) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "This dining table is currently inactive.")
    }
    if (table.qrVersion != qrVersion) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "This QR code has been replaced. Please scan the latest sticker on your table.")
    }
    val resolvedSecret = resolveTableSecret(table)
    if (resolvedSecret.isBlank()) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "Table QR secret is unavailable on this Cashier device.")
    }
    val valid = QrCryptoHelper.verifyTableSignature(
      qrTokenSecret = resolvedSecret,
      businessId = cleanBiz,
      tableId = cleanTid,
      qrVersion = qrVersion,
      providedSig = sig,
    )
    if (!valid) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.INVALID_TABLE_QR, "Table QR signature verification failed.")
    }
    QrRepoResult.Success(table.toDomain(resolvedSecret = resolvedSecret))
  }

  // --- Staff Accounts (Cashier + Waiter RBAC) ---

  suspend fun createOrUpdateStaffAccount(
    actorSession: CashierSession?,
    businessId: String,
    staffId: String,
    displayName: String,
    role: StaffRole,
    pin: CharArray,
    assignedTableIds: Set<String> = emptySet(),
  ): QrRepoResult<LocalStaffAccount> = try {
    withContext(ioDispatcher) {
      val access = QrRoleAccessPolicy.checkSession(actorSession, QrOrderingOperation.MANAGE_STAFF_ACCOUNTS, businessId, clockMs())
      if (access is QrAccessResult.Denied) {
        return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
      }
      if (role == StaffRole.UNKNOWN) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Role must be CASHIER or WAITER.")
      }
      val cleanId = staffId.trim()
      if (!STAFF_ID_REGEX.matches(cleanId)) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Staff ID must be 2–24 letters, numbers, dashes, or underscores.")
      }
      if (pin.size !in 4..8 || !pin.all { it.isDigit() }) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "PIN must be 4–8 numeric digits.")
      }
      val cleanName = QrCryptoHelper.sanitizeCustomerText(displayName, 48).ifBlank { cleanId }
      val hashed = PinHashVerifier.hashPin(pin.copyOf())
      val now = clockMs()
      val existing = qrDao.getStaffAccount(businessId.trim(), cleanId)
      val entity = LocalStaffAccountEntity(
        staffId = cleanId,
        businessId = businessId.trim(),
        displayName = cleanName,
        role = role.wireName,
        pinAlgorithm = hashed.algorithm,
        pinIterations = hashed.iterations,
        pinSaltHex = hashed.saltHex,
        pinHashHex = hashed.hashHex,
        assignedTableIdsCsv = assignedTableIds.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(","),
        isActive = true,
        createdAtEpochMs = existing?.createdAtEpochMs ?: now,
        updatedAtEpochMs = now,
      )
      qrDao.upsertStaffAccount(entity)
      QrRepoResult.Success(entity.toDomain(), if (existing == null) 201 else 200)
    }
  } finally {
    pin.fill('\u0000')
  }

  suspend fun deactivateStaffAccount(
    actorSession: CashierSession?,
    businessId: String,
    staffId: String,
  ): QrRepoResult<Unit> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkSession(actorSession, QrOrderingOperation.MANAGE_STAFF_ACCOUNTS, businessId, clockMs())
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    qrDao.setStaffAccountActive(businessId.trim(), staffId.trim(), isActive = false, updatedAtEpochMs = clockMs())
    qrDao.revokeStaffSessions(businessId.trim(), staffId.trim())
    QrRepoResult.Success(Unit)
  }

  suspend fun authenticateLocalStaff(
    businessId: String,
    staffId: String,
    pin: CharArray,
    deviceId: String = "LOCAL-DEVICE",
  ): QrRepoResult<Pair<CashierSession, String>> = try {
    withContext(ioDispatcher) {
      val cleanBiz = businessId.trim()
      val cleanId = staffId.trim()
      if (cleanBiz.isEmpty() || cleanId.isEmpty() || pin.isEmpty()) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Staff ID and PIN are required.")
      }
      val account = qrDao.getStaffAccount(cleanBiz, cleanId)
        ?: return@withContext QrRepoResult.Error(401, QrApiErrorCodes.UNAUTHORIZED, "Invalid Staff ID or PIN.")
      if (!account.isActive) {
        return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, "This staff account is inactive.")
      }
      val role = StaffRole.fromWireExact(account.role)
        ?: return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, "Invalid staff role.")
      val expected = PinHashVerifier.HashedPin(
        algorithm = account.pinAlgorithm,
        iterations = account.pinIterations,
        saltHex = account.pinSaltHex,
        hashHex = account.pinHashHex,
      )
      if (!PinHashVerifier.verifyPin(pin.copyOf(), expected)) {
        return@withContext QrRepoResult.Error(401, QrApiErrorCodes.UNAUTHORIZED, "Invalid Staff ID or PIN.")
      }
      val now = clockMs()
      val expiresAt = now + QrOrderingContract.STAFF_SESSION_TTL_MS
      val rawSessionToken = QrCryptoHelper.generateStaffSessionToken()
      val sessionId = "stfsess_${UUID.randomUUID().toString().replace("-", "").take(16)}"
      qrDao.deleteExpiredStaffSessions(now)
      qrDao.upsertStaffSession(
        LocalStaffSessionEntity(
          sessionId = sessionId,
          businessId = cleanBiz,
          staffId = account.staffId,
          displayName = account.displayName,
          role = role.wireName,
          tokenHashSha256 = QrCryptoHelper.sha256Hex(rawSessionToken),
          deviceId = deviceId.take(48),
          createdAtEpochMs = now,
          expiresAtEpochMs = expiresAt,
        ),
      )
      val cashierSession = CashierSession(
        sessionId = sessionId,
        cashierId = account.staffId,
        displayName = account.displayName,
        businessId = cleanBiz,
        role = role.wireName,
        source = SessionSource.LOCAL_STAFF_AUTHENTICATED,
        authenticatedAtEpochMs = now,
        expiresAtEpochMs = expiresAt,
        verifiedAtMs = now,
      )
      QrRepoResult.Success(cashierSession to rawSessionToken)
    }
  } finally {
    pin.fill('\u0000')
  }

  suspend fun resolveStaffSessionToken(
    businessId: String,
    rawToken: String?,
  ): AuthenticatedStaffContext? = withContext(ioDispatcher) {
    if (rawToken.isNullOrBlank()) return@withContext null
    val tokenHash = QrCryptoHelper.sha256Hex(rawToken.trim())
    val session = qrDao.findStaffSessionByTokenHash(tokenHash) ?: return@withContext null
    val now = clockMs()
    if (session.expiresAtEpochMs <= now) return@withContext null
    if (!QrCryptoHelper.constantTimeEquals(session.businessId, businessId.trim())) return@withContext null
    val account = qrDao.getStaffAccount(session.businessId, session.staffId) ?: return@withContext null
    if (!account.isActive) return@withContext null
    val role = StaffRole.fromWireExact(account.role) ?: return@withContext null
    AuthenticatedStaffContext(
      staffId = account.staffId,
      businessId = session.businessId,
      displayName = account.displayName,
      role = role,
      deviceId = session.deviceId,
      assignedTableIds = parseCsvSet(account.assignedTableIdsCsv),
    )
  }

  // --- Customer Public Menu ---

  suspend fun getPublicMenu(
    businessId: String,
    tableId: String,
    qrVersion: Int,
    sig: String,
    currencyCode: String = "ETB",
  ): QrRepoResult<List<PublicMenuItemDto>> = when (
    val res = getPublicMenuWithTable(businessId, tableId, qrVersion, sig, currencyCode)
  ) {
    is QrRepoResult.Error -> res
    is QrRepoResult.Success -> QrRepoResult.Success(res.value.second, res.httpStatus)
  }

  suspend fun getPublicMenuWithTable(
    businessId: String,
    tableId: String,
    qrVersion: Int,
    sig: String,
    currencyCode: String = "ETB",
  ): QrRepoResult<Pair<DiningTable, List<PublicMenuItemDto>>> = when (
    val res = getPublicMenuBundle(businessId, tableId, qrVersion, sig, currencyCode)
  ) {
    is QrRepoResult.Error -> res
    is QrRepoResult.Success -> QrRepoResult.Success(res.value.table to res.value.items, res.httpStatus)
  }

  /**
   * Returns the complete customer-menu bundle merging:
   * - Authoritative `CatalogDao` active products, prices, stock, and local image existence
   * - Cached Owner-synced `QrMenuCmsStore` bilingual names, descriptions, categories, badges,
   *   nutrition/ingredients, currency symbol, default language, and optional banners.
   *
   * Zero `costPrice`, margins, QR secrets, or private file paths are ever exposed.
   */
  suspend fun getPublicMenuBundle(
    businessId: String,
    tableId: String,
    qrVersion: Int,
    sig: String,
    currencyCode: String = "ETB",
    fallbackBusinessNameEnglish: String = "Kurt & Jambo",
    fallbackBusinessNameAmharic: String = "ኩርት እና ጃምቦ",
  ): QrRepoResult<PublicMenuBundle> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val verifiedTable = when (val tableRes = verifyTableQr(cleanBiz, tableId, qrVersion, sig)) {
      is QrRepoResult.Error -> return@withContext tableRes
      is QrRepoResult.Success -> tableRes.value
    }
    val settings = qrDao.getServerSettings(cleanBiz)
    val roomCms = menuCmsStore as? RoomQrMenuCmsStore
    val roomConfig = if (roomCms != null) runCatching { roomCms.getConfig(cleanBiz) }.getOrNull() else null
    val roomBanners = if (roomCms != null) runCatching { roomCms.getBanners(cleanBiz) }.getOrDefault(emptyList()) else emptyList()
    val roomCategories = if (roomCms != null) runCatching { roomCms.getCategories(cleanBiz) }.getOrDefault(emptyList()) else emptyList()
    val roomItemDetails = if (roomCms != null) runCatching { roomCms.getItemDetails(cleanBiz) }.getOrDefault(emptyList()) else emptyList()
    val roomAssetsByKey = if (roomCms != null) {
      runCatching { roomCms.getAllAssetMetadata(cleanBiz) }.getOrDefault(emptyList()).associateBy { it.assetKey }
    } else {
      emptyMap()
    }
    val cms = if (roomCms == null) menuCmsStore?.load(cleanBiz) else null

    val dbCategories = runCatching { catalogDao.observeCategories(cleanBiz).first() }.getOrDefault(emptyList())
    val products = catalogDao.getAllActiveProductsBatched(cleanBiz)
    val effectiveCurrency = resolveCurrencyConfig(cleanBiz)
    val fractionDigits = effectiveCurrency.fractionDigits
    val divisor = pow10(fractionDigits).toDouble()
    val resolvedCurrencyCode = cms?.currencyCode?.takeIf { it.isNotBlank() }
      ?: effectiveCurrency.code.ifBlank { currencyCode }
    val resolvedCurrencySymbol = roomConfig?.currencySymbol?.takeIf { it.isNotBlank() }
      ?: cms?.currencySymbol?.takeIf { it.isNotBlank() }
      ?: if (resolvedCurrencyCode.equals("ETB", ignoreCase = true)) "ብር" else resolvedCurrencyCode

    val roomCatById = roomCategories.associateBy { it.categoryId }
    val catMetaById = cms?.categories.orEmpty()
    val categoryMap = LinkedHashMap<String, PublicMenuCategoryDto>()
    for (dbCat in dbCategories) {
      val rc = roomCatById[dbCat.id]
      val meta = catMetaById[dbCat.id]
      if (rc != null && !rc.isVisible) continue
      if (rc == null && meta != null && !meta.isActive) continue
      categoryMap[dbCat.id] = PublicMenuCategoryDto(
        categoryId = dbCat.id,
        nameEnglish = rc?.nameEnglish?.takeIf { it.isNotBlank() }
          ?: meta?.nameEnglish?.takeIf { it.isNotBlank() }
          ?: dbCat.name,
        nameAmharic = rc?.nameAmharic?.takeIf { it.isNotBlank() }
          ?: meta?.nameAmharic?.takeIf { it.isNotBlank() }
          ?: dbCat.name,
        emojiIcon = rc?.iconEmoji?.takeIf { it.isNotBlank() } ?: meta?.emojiIcon.orEmpty(),
        displayOrder = rc?.displayOrder ?: meta?.displayOrder ?: dbCat.sortOrder,
      )
    }
    for (rc in roomCategories) {
      if (!rc.isVisible || categoryMap.containsKey(rc.categoryId)) continue
      categoryMap[rc.categoryId] = PublicMenuCategoryDto(
        categoryId = rc.categoryId,
        nameEnglish = rc.nameEnglish.ifBlank { rc.nameAmharic }.ifBlank { rc.categoryId },
        nameAmharic = rc.nameAmharic.ifBlank { rc.nameEnglish }.ifBlank { rc.categoryId },
        emojiIcon = rc.iconEmoji,
        displayOrder = rc.displayOrder,
      )
    }
    for ((catId, meta) in catMetaById) {
      if (!meta.isActive || categoryMap.containsKey(catId)) continue
      categoryMap[catId] = PublicMenuCategoryDto(
        categoryId = catId,
        nameEnglish = meta.nameEnglish.ifBlank { meta.nameAmharic }.ifBlank { catId },
        nameAmharic = meta.nameAmharic.ifBlank { meta.nameEnglish }.ifBlank { catId },
        emojiIcon = meta.emojiIcon,
        displayOrder = meta.displayOrder,
      )
    }

    val roomDetailByProduct = roomItemDetails.associateBy { it.productId }
    val productMetaById = cms?.products.orEmpty()
    val items = products.mapIndexedNotNull { idx, p ->
      val rd = roomDetailByProduct[p.id]
      if (rd != null && (!rd.isAvailableOnDigitalMenu ||
          rd.status.equals("HIDDEN", ignoreCase = true) ||
          rd.status.equals("ARCHIVED", ignoreCase = true))
      ) {
        return@mapIndexedNotNull null
      }
      val meta = productMetaById[p.id]
      val effectiveCatId = rd?.customCategoryId?.trim()?.takeIf { it.isNotEmpty() } ?: p.categoryId
      val catDto = categoryMap[effectiveCatId]
      val inStock = p.isAvailable && (!p.trackStock || p.stockQuantity == null || p.stockQuantity > 0)
      val nameEn = meta?.nameEnglish?.takeIf { it.isNotBlank() } ?: p.name
      val nameAm = meta?.nameAmharic?.takeIf { it.isNotBlank() } ?: nameEn
      val descEn = rd?.descriptionEnglish?.takeIf { it.isNotBlank() }
        ?: meta?.descriptionEnglish?.takeIf { it.isNotBlank() }
        ?: p.description.orEmpty()
      val descAm = rd?.descriptionAmharic?.takeIf { it.isNotBlank() }
        ?: meta?.descriptionAmharic.orEmpty()
      val catNameEn = catDto?.nameEnglish?.takeIf { it.isNotBlank() } ?: p.categoryName
      val catNameAm = catDto?.nameAmharic?.takeIf { it.isNotBlank() } ?: catNameEn
      if (effectiveCatId.isNotBlank() && !categoryMap.containsKey(effectiveCatId)) {
        categoryMap[effectiveCatId] = PublicMenuCategoryDto(
          categoryId = effectiveCatId,
          nameEnglish = catNameEn,
          nameAmharic = catNameAm,
          displayOrder = categoryMap.size,
        )
      }
      val effectiveBadge = meta?.badge ?: if (rd?.isPopular == true) "Popular" else null
      PublicMenuItemDto(
        productId = p.id,
        nameEnglish = nameEn,
        nameAmharic = nameAm,
        categoryId = effectiveCatId,
        categoryName = catNameEn,
        categoryNameAmharic = catNameAm,
        sellingPriceEtb = p.unitPriceMinor.toDouble() / divisor,
        unitPriceMinor = p.unitPriceMinor,
        currencyCode = rd?.currencyOverride?.trim()?.takeIf { it.isNotEmpty() }
          ?: p.currencyCode.ifBlank { resolvedCurrencyCode },
        unitLabelEnglish = meta?.unitLabelEnglish?.takeIf { it.isNotBlank() } ?: "item",
        unitLabelAmharic = meta?.unitLabelAmharic?.takeIf { it.isNotBlank() } ?: "ፍሬ",
        isWeightBased = meta?.isWeightBased ?: false,
        inStock = inStock,
        stockQuantity = if (p.trackStock) p.stockQuantity else null,
        status = if (inStock) "AVAILABLE" else "OUT_OF_STOCK",
        descriptionEnglish = descEn,
        descriptionAmharic = descAm,
        ingredients = rd?.ingredients?.takeIf { it.isNotBlank() } ?: meta?.ingredients.orEmpty(),
        allergens = rd?.allergens?.takeIf { it.isNotBlank() } ?: meta?.allergens.orEmpty(),
        caloriesKcal = rd?.caloriesKcal ?: meta?.caloriesKcal,
        proteinGrams = rd?.proteinGrams ?: meta?.proteinGrams,
        carbsGrams = rd?.carbsGrams ?: meta?.carbsGrams,
        fatGrams = rd?.fatGrams ?: meta?.fatGrams,
        nutritionNotes = rd?.nutritionNotes?.takeIf { it.isNotBlank() } ?: meta?.nutritionNotes.orEmpty(),
        prepTimeMinutes = rd?.prepTimeMinutes?.takeIf { it > 0 } ?: meta?.prepTimeMinutes,
        servingSizeLabel = rd?.servingSizeLabel?.takeIf { it.isNotBlank() } ?: meta?.servingSizeLabel.orEmpty(),
        isFeatured = rd?.isFeatured ?: meta?.isFeatured ?: false,
        displayOrder = rd?.displayOrder ?: meta?.displayOrder ?: idx,
        // ONE FOOD, ONE PHOTO, EVERYWHERE: strictly productId-keyed; NEVER fallback to logo.
        imageUrl = if (!p.imageLocalPath.isNullOrBlank()) {
          "/api/qr/v1/menu/image/${QrCryptoHelper.urlEncode(p.id)}?biz=${QrCryptoHelper.urlEncode(cleanBiz)}"
        } else {
          null
        },
        emojiIcon = meta?.emojiIcon.orEmpty(),
        badge = effectiveBadge,
        rating = rd?.ratingScore ?: meta?.rating,
        isPopular = rd?.isPopular ?: false,
        isAvailableOnDigitalMenu = rd?.isAvailableOnDigitalMenu ?: true,
        prepNotes = rd?.prepNotes.orEmpty(),
        currencyOverride = rd?.currencyOverride.orEmpty(),
      )
    }.sortedWith(compareBy<PublicMenuItemDto> { it.displayOrder }.thenBy { it.nameEnglish.lowercase() })

    val sortedCategories = categoryMap.values
      .sortedWith(compareBy<PublicMenuCategoryDto> { it.displayOrder }.thenBy { it.nameEnglish.lowercase() })

    fun buildCmsAssetUrlOrNull(assetKey: String?): String? {
      val cleanKey = assetKey?.trim().orEmpty()
      if (cleanKey.isEmpty() || !com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(cleanBiz, cleanKey)) {
        return null
      }
      val meta = roomAssetsByKey[cleanKey] ?: return null
      if (meta.localPath.isBlank()) return null
      return "/api/qr/v1/menu/asset/${QrCryptoHelper.urlEncode(cleanKey)}?biz=${QrCryptoHelper.urlEncode(cleanBiz)}"
    }

    val resolvedBanners: List<QrMenuBanner> = if (roomCms != null) {
      roomBanners
        .filter { it.isEnabled }
        .sortedBy { it.displayOrder }
        .map { b ->
          val key = b.assetKey.trim().ifBlank {
            com.example.domain.qr.CmsAssetKeys.cmsBannerAssetKey(cleanBiz, b.bannerId)
          }
          QrMenuBanner(
            bannerId = b.bannerId,
            titleAmharic = b.headlineAmharic,
            titleEnglish = b.headlineEnglish,
            subtitleAmharic = b.subtitleAmharic,
            subtitleEnglish = b.subtitleEnglish,
            ctaLabelAmharic = b.buttonTextAmharic,
            ctaLabelEnglish = b.buttonTextEnglish,
            imageUrl = if (b.imageId.isNotBlank()) buildCmsAssetUrlOrNull(key) else null,
            targetCategoryId = b.targetCategoryId.takeIf { it.isNotBlank() },
            displayOrder = b.displayOrder,
            isActive = b.isEnabled,
          )
        }
    } else {
      cms?.banners
        ?.filter { it.isActive }
        ?.sortedBy { it.displayOrder }
        ?.map { b ->
          val safeImageUrl = when {
            !b.imageUrl.isNullOrBlank() -> FileQrMenuCmsStore.sanitizeRelativeImageUrl(b.imageUrl)
            !b.imageProductId.isNullOrBlank() -> items.firstOrNull { it.productId == b.imageProductId }?.imageUrl
            else -> null
          }
          b.copy(imageUrl = safeImageUrl)
        }
        .orEmpty()
    }

    val bizNameEn = roomConfig?.restaurantNameEnglish?.takeIf { it.isNotBlank() }
      ?: cms?.businessNameEnglish?.takeIf { it.isNotBlank() }
      ?: settings?.businessNameEnglish?.takeIf { it.isNotBlank() }
      ?: fallbackBusinessNameEnglish
    val bizNameAm = roomConfig?.restaurantNameAmharic?.takeIf { it.isNotBlank() }
      ?: cms?.businessNameAmharic?.takeIf { it.isNotBlank() }
      ?: settings?.businessNameAmharic?.takeIf { it.isNotBlank() }
      ?: fallbackBusinessNameAmharic
    val defaultLang = roomConfig?.defaultLanguage?.let { QrMenuCmsSnapshot.normalizeLanguage(it) }
      ?: cms?.defaultLanguage
      ?: QrMenuCmsSnapshot.DEFAULT_LANGUAGE_AMHARIC

    val publicConfig = roomConfig?.let { rc ->
      val logoKey = rc.logoAssetKey.trim().ifBlank { com.example.domain.qr.CmsAssetKeys.cmsLogoAssetKey(cleanBiz) }
      val coverKey = rc.coverAssetKey.trim().ifBlank { com.example.domain.qr.CmsAssetKeys.cmsCoverAssetKey(cleanBiz) }
      com.example.domain.qr.PublicMenuConfigDto(
        restaurantNameEnglish = rc.restaurantNameEnglish,
        restaurantNameAmharic = rc.restaurantNameAmharic,
        restaurantSubtitleEnglish = rc.restaurantSubtitleEnglish,
        restaurantSubtitleAmharic = rc.restaurantSubtitleAmharic,
        welcomeHeadlineAmharic = rc.welcomeHeadlineAmharic,
        welcomeHeadlineEnglish = rc.welcomeHeadlineEnglish,
        welcomeDescriptionAmharic = rc.welcomeDescriptionAmharic,
        welcomeDescriptionEnglish = rc.welcomeDescriptionEnglish,
        contactPhone = rc.contactPhone,
        contactAddress = rc.contactAddress,
        contactHours = rc.contactHours,
        contactEmail = rc.contactEmail,
        contactSocial = rc.contactSocial,
        logoImageUrl = if (rc.logoImageId.isNotBlank()) buildCmsAssetUrlOrNull(logoKey) else null,
        coverImageUrl = if (rc.coverImageId.isNotBlank()) buildCmsAssetUrlOrNull(coverKey) else null,
        defaultLanguage = QrMenuCmsSnapshot.normalizeLanguage(rc.defaultLanguage),
        secondaryLanguage = QrMenuCmsSnapshot.normalizeLanguage(rc.secondaryLanguage),
        showBanners = rc.showBanners,
        showPrices = rc.showPrices,
        showIngredients = rc.showIngredients,
        showAllergens = rc.showAllergens,
        showPrepTime = rc.showPrepTime,
        showCalories = rc.showCalories,
        showFeaturedSection = rc.showFeaturedSection,
        orderingInstructionsAmharic = rc.orderingInstructionsAmharic,
        orderingInstructionsEnglish = rc.orderingInstructionsEnglish,
        currencySymbol = rc.currencySymbol.ifBlank { resolvedCurrencySymbol },
      )
    }

    val updatedTs = maxOf(
      roomConfig?.updatedAtMs ?: 0L,
      roomBanners.maxOfOrNull { it.updatedAtMs } ?: 0L,
      roomCategories.maxOfOrNull { it.updatedAtMs } ?: 0L,
      roomItemDetails.maxOfOrNull { it.updatedAtMs } ?: 0L,
      cms?.updatedAtEpochMs ?: 0L,
    )

    QrRepoResult.Success(
      PublicMenuBundle(
        table = verifiedTable,
        businessId = cleanBiz,
        businessNameEnglish = bizNameEn,
        businessNameAmharic = bizNameAm,
        currencyCode = resolvedCurrencyCode,
        currencySymbol = resolvedCurrencySymbol,
        defaultLanguage = defaultLang,
        cmsUpdatedAtEpochMs = updatedTs,
        catalogVersion = cms?.catalogVersion ?: 0L,
        imagesVersion = cms?.imagesVersion ?: 0L,
        categories = sortedCategories,
        banners = resolvedBanners,
        items = items,
        config = publicConfig,
      ),
    )
  }

  fun loadCachedBusinessNames(businessId: String): Pair<String, String>? {
    val cms = menuCmsStore?.load(businessId.trim()) ?: return null
    val en = cms.businessNameEnglish.trim()
    val am = cms.businessNameAmharic.trim()
    if (en.isEmpty() && am.isEmpty()) return null
    return en to am
  }

  fun loadCachedCmsSnapshot(businessId: String): QrMenuCmsSnapshot? =
    menuCmsStore?.load(businessId.trim())

  suspend fun findProductImagePath(businessId: String, productId: String): String? =
    withContext(ioDispatcher) {
      val cleanBiz = businessId.trim()
      val cleanProd = productId.trim()
      if (!com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(cleanProd)) return@withContext null
      val product = catalogDao.getProductById(cleanBiz, cleanProd) ?: return@withContext null
      if (!product.isActive) return@withContext null
      product.imageLocalPath?.takeIf { it.isNotBlank() }
    }

  suspend fun findCmsAssetPath(businessId: String, assetKey: String): String? =
    withContext(ioDispatcher) {
      val cleanBiz = businessId.trim()
      val cleanKey = assetKey.trim()
      if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(cleanBiz, cleanKey)) return@withContext null
      val roomCms = menuCmsStore as? RoomQrMenuCmsStore ?: return@withContext null
      roomCms.getAssetMetadata(cleanBiz, cleanKey)?.localPath?.takeIf { it.isNotBlank() }
    }

  // --- Customer Session Handshake ---

  suspend fun handshakeCustomerSession(
    req: QrSessionHandshakeRequest,
  ): QrRepoResult<QrSessionHandshakeResponse> = withContext(ioDispatcher) {
    val tableCheck = verifyTableQr(req.businessId, req.tableId, req.qrVersion, req.sig)
    if (tableCheck is QrRepoResult.Error) return@withContext tableCheck
    val cleanBiz = req.businessId.trim()
    val now = clockMs()
    val cleanName = QrCryptoHelper.sanitizeCustomerText(req.customerName, 60)
    val cleanPhone = QrCryptoHelper.sanitizePhone(req.customerPhone)
    val normalizedPhone = PhoneNormalizer.normalize(cleanPhone)

    // Attempt returning session by opaque token hash first
    val existingToken = req.existingSessionToken?.trim().orEmpty()
    if (existingToken.isNotEmpty()) {
      val tokenHash = QrCryptoHelper.sha256Hex(existingToken)
      val existing = qrDao.findCustomerSessionByTokenHash(cleanBiz, tokenHash)
      if (existing != null && existing.expiresAtEpochMs > now) {
        val count = qrDao.countOrdersByCustomer(cleanBiz, existing.customerId)
        val refreshedName = cleanName.ifBlank { existing.customerName }
        val refreshedPhone = cleanPhone.ifBlank { existing.customerPhone }
        val refreshedNormalized = PhoneNormalizer.normalize(refreshedPhone)
        val newExpires = now + QrOrderingContract.CUSTOMER_SESSION_TTL_MS
        qrDao.upsertCustomerSession(
          existing.copy(
            customerName = refreshedName,
            customerPhone = refreshedPhone,
            customerPhoneNormalized = refreshedNormalized,
            lastTableId = req.tableId.trim(),
            previousOrderCount = count,
            expiresAtEpochMs = newExpires,
            lastActiveAtEpochMs = now,
          ),
        )
        return@withContext QrRepoResult.Success(
          QrSessionHandshakeResponse(
            sessionId = existing.sessionId,
            sessionToken = existingToken,
            isReturningCustomer = true,
            customerId = existing.customerId,
            customerName = refreshedName,
            customerPhone = refreshedPhone,
            previousOrderCount = count,
            expiresAtMs = newExpires,
          ),
        )
      }
    }

    // Check returning customer by normalized phone number (scoped strictly to this business)
    val byPhone = if (normalizedPhone.length >= 7) {
      qrDao.findLatestCustomerSessionByNormalizedPhone(cleanBiz, normalizedPhone)
        ?: qrDao.findLatestCustomerSessionByPhone(cleanBiz, cleanPhone)
    } else if (cleanPhone.length >= 7) {
      qrDao.findLatestCustomerSessionByPhone(cleanBiz, cleanPhone)
    } else {
      null
    }
    val customerId = byPhone?.customerId ?: "cust_${UUID.randomUUID().toString().replace("-", "").take(12)}"
    val prevOrders = if (byPhone != null) qrDao.countOrdersByCustomer(cleanBiz, customerId) else 0
    val rawNewToken = QrCryptoHelper.generateSessionToken()
    val tokenHash = QrCryptoHelper.sha256Hex(rawNewToken)
    val sessionId = "sess_${UUID.randomUUID().toString().replace("-", "").take(14)}"
    val expiresAt = now + QrOrderingContract.CUSTOMER_SESSION_TTL_MS

    val entity = QrCustomerSessionEntity(
      sessionId = sessionId,
      businessId = cleanBiz,
      tokenHashSha256 = tokenHash,
      customerId = customerId,
      customerName = cleanName.ifBlank { byPhone?.customerName.orEmpty() },
      customerPhone = cleanPhone,
      lastTableId = req.tableId.trim(),
      previousOrderCount = prevOrders,
      createdAtEpochMs = now,
      expiresAtEpochMs = expiresAt,
      lastActiveAtEpochMs = now,
      customerPhoneNormalized = normalizedPhone,
    )
    qrDao.upsertCustomerSession(entity)
    QrRepoResult.Success(
      QrSessionHandshakeResponse(
        sessionId = sessionId,
        sessionToken = rawNewToken,
        isReturningCustomer = byPhone != null,
        customerId = customerId,
        customerName = entity.customerName,
        customerPhone = entity.customerPhone,
        previousOrderCount = prevOrders,
        expiresAtMs = expiresAt,
      ),
    )
  }

  // --- Customer Order Submission (Idempotent, Server-Authoritative Pricing) ---

  suspend fun submitCustomerOrder(req: QrOrderSubmitRequest): QrRepoResult<CustomerOrder> =
    withContext(ioDispatcher) {
      val cleanBiz = req.businessId.trim()
      val tableRes = verifyTableQr(cleanBiz, req.tableId, req.qrVersion, req.sig)
      if (tableRes is QrRepoResult.Error) return@withContext tableRes
      val table = (tableRes as QrRepoResult.Success).value

      // Validate idempotency key length per contract (8..100 chars)
      val idempKey = req.idempotencyKey.trim()
      if (idempKey.length !in QrOrderingContract.MIN_IDEMPOTENCY_KEY_LEN..QrOrderingContract.MAX_IDEMPOTENCY_KEY_LEN) {
        return@withContext QrRepoResult.Error(
          400,
          QrApiErrorCodes.INVALID_REQUEST,
          "idempotencyKey must be between 8 and 100 characters.",
        )
      }

      // Validate customer session token (hash-only lookup)
      val rawSess = req.sessionToken.trim()
      if (rawSess.isEmpty()) {
        return@withContext QrRepoResult.Error(401, QrApiErrorCodes.INVALID_SESSION, "Valid customer sessionToken is required.")
      }
      val sessEntity = qrDao.findCustomerSessionByTokenHash(cleanBiz, QrCryptoHelper.sha256Hex(rawSess))
        ?: return@withContext QrRepoResult.Error(401, QrApiErrorCodes.INVALID_SESSION, "Customer session is invalid or expired.")
      val now = clockMs()
      if (sessEntity.expiresAtEpochMs <= now) {
        return@withContext QrRepoResult.Error(401, QrApiErrorCodes.INVALID_SESSION, "Customer session has expired. Please rescan the table QR.")
      }

      // Idempotent replay check: return 200 OK with existing order without re-creating
      val existingOrder = qrDao.findOrderByIdempotencyKey(cleanBiz, idempKey)
      if (existingOrder != null) {
        val items = qrDao.getOrderItems(cleanBiz, existingOrder.orderId)
        return@withContext QrRepoResult.Success(existingOrder.toDomain(items), 200)
      }

      if (req.items.isEmpty() || req.items.size > MAX_ORDER_ITEMS) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Order must contain 1 to $MAX_ORDER_ITEMS items.")
      }

      // Build authoritative line snapshots strictly from local CatalogDao (NEVER trust client prices!)
      val storedFin = financialConfigStorage?.load(cleanBiz)
      val currencyCfg = storedFin?.currencyConfig ?: CurrencyConfig.ETB
      val taxCfg = storedFin?.toTaxConfiguration() ?: TaxConfiguration.ZeroTax
      val rounding = storedFin?.roundingMode ?: FinancialRoundingMode.HALF_UP

      val orderId = "qro_${UUID.randomUUID().toString().replace("-", "").take(14)}"
      val itemEntities = ArrayList<QrCustomerOrderItemEntity>(req.items.size)
      val finLines = ArrayList<FinancialLineInput>(req.items.size)
      var currencyCode = currencyCfg.code

      for ((idx, line) in req.items.withIndex()) {
        val prodId = line.productId.trim()
        if (prodId.isEmpty() || line.quantity !in 1..MAX_LINE_QTY) {
          return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Invalid productId or quantity.")
        }
        val product = catalogDao.getProductById(cleanBiz, prodId)
          ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.PRODUCT_NOT_FOUND, "Menu item not found.")
        if (!product.isActive || !product.isAvailable) {
          return@withContext QrRepoResult.Error(409, QrApiErrorCodes.ITEM_UNAVAILABLE, "${product.name} is currently unavailable.")
        }
        if (product.trackStock && product.stockQuantity != null && product.stockQuantity < line.quantity) {
          return@withContext QrRepoResult.Error(
            409,
            QrApiErrorCodes.OUT_OF_STOCK,
            "Only ${product.stockQuantity} of ${product.name} remaining in stock.",
          )
        }
        if (idx == 0) currencyCode = product.currencyCode.ifBlank { currencyCfg.code }
        val unitMinor = product.unitPriceMinor.coerceAtLeast(0L)
        if (!line.weightKg.isFinite() || line.weightKg < 0.0 || line.weightKg > 1000.0) {
          return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Invalid item weight for ${product.name}.")
        }
        val isWeighted = line.weightKg > 0.0
        val exactWeightGrams: Long? = if (isWeighted) {
          BigDecimal.valueOf(line.weightKg)
            .movePointRight(3)
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()
            .also { g ->
              if (g <= 0L || g > FinancialEngine.MAX_WEIGHT_GRAMS) {
                return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Item weight out of range for ${product.name}.")
              }
            }
        } else null

        val lineId = "$orderId-${idx.toString().padStart(3, '0')}"
        val lineTotalMinor = if (isWeighted && exactWeightGrams != null) {
          FinancialEngine.calculateWeightedLineSubtotal(unitMinor, line.quantity, exactWeightGrams, rounding)
            .getOrElse {
              return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, it.message ?: "Invalid weighted line total.")
            }
        } else {
          FinancialEngine.calculateLineSubtotal(unitMinor, line.quantity)
            .getOrElse {
              return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, it.message ?: "Invalid line total.")
            }
        }
        finLines.add(
          FinancialLineInput(
            lineId = lineId,
            unitPriceMinor = unitMinor,
            quantity = line.quantity,
            currencyCode = currencyCode,
            isTaxable = product.isTaxable,
            isWeightBased = isWeighted,
            weightGrams = exactWeightGrams,
          ),
        )
        itemEntities.add(
          QrCustomerOrderItemEntity(
            itemId = lineId,
            orderId = orderId,
            businessId = cleanBiz,
            productId = product.id,
            productNameSnapshot = product.name,
            categoryIdSnapshot = product.categoryId,
            unitLabelSnapshot = if (isWeighted) "kg" else "item",
            isWeightBased = isWeighted,
            quantity = line.quantity,
            weightKg = if (isWeighted && exactWeightGrams != null) exactWeightGrams / 1000.0 else 0.0,
            unitPriceSnapshotMinor = unitMinor,
            lineTotalMinor = lineTotalMinor,
            cookingStyle = QrCryptoHelper.sanitizeCustomerText(line.cookingStyle, 80),
            specialNotes = QrCryptoHelper.sanitizeCustomerText(line.specialNotes, 140),
            isTaxable = product.isTaxable,
            weightGrams = exactWeightGrams,
          ),
        )
      }

      // Compute authoritative subtotal + tax preview through FinancialEngine (zero Double math, no double-tax on settlement)
      val orderCurrencyCfg = if (currencyCode == currencyCfg.code) currencyCfg else currencyCfg.copy(code = currencyCode)
      val calc = FinancialEngine.calculateOrder(
        lines = finLines,
        currencyConfig = orderCurrencyCfg,
        taxConfiguration = taxCfg,
        defaultRoundingMode = rounding,
      )
      val breakdown = when (calc) {
        is FinancialCalculationResult.Success -> calc.breakdown
        is FinancialCalculationResult.Failure ->
          return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, calc.message)
      }
      val (taxModeName, taxRateBps, taxLabelVal) = when (val t = breakdown.taxConfiguration) {
        is TaxConfiguration.Configured -> Triple(t.mode.name, t.rateBasisPoints, t.label)
        TaxConfiguration.ZeroTax -> Triple(null, 0, "Tax")
        TaxConfiguration.Unconfigured -> Triple(null, 0, null)
      }

      // Server ALWAYS forces status = PENDING and paymentStatus = UNPAID
      val orderEntity = QrCustomerOrderEntity(
        orderId = orderId,
        businessId = cleanBiz,
        tableId = table.tableId,
        tableNameSnapshot = table.displayName,
        qrVersion = table.qrVersion,
        sessionId = sessEntity.sessionId,
        customerId = sessEntity.customerId,
        customerName = QrCryptoHelper.sanitizeCustomerText(req.customerName, 60).ifBlank { sessEntity.customerName },
        customerPhone = QrCryptoHelper.sanitizePhone(req.customerPhone).ifBlank { sessEntity.customerPhone },
        idempotencyKey = idempKey,
        status = QrOrderStatus.PENDING.name,
        paymentStatus = QrPaymentStatus.UNPAID.name,
        currencyCode = currencyCode,
        subtotalMinor = breakdown.subtotalMinor,
        totalMinor = breakdown.grandTotalMinor,
        notes = QrCryptoHelper.sanitizeCustomerText(req.notes, 200),
        assignedWaiterId = table.assignedWaiterId,
        paymentReportedByWaiter = false,
        reportedPaymentMethod = null,
        reportedAmountMinor = null,
        reportedPaymentNote = null,
        reportedByStaffId = null,
        reportedByStaffName = null,
        reportedAtEpochMs = null,
        linkedSaleId = null,
        linkedLocalReference = null,
        inventoryDeducted = false,
        lastUpdatedByStaffName = null,
        lastUpdatedByDeviceId = null,
        createdAtEpochMs = now,
        updatedAtEpochMs = now,
        taxAmountMinor = breakdown.taxAmountMinor ?: 0L,
        taxMode = taxModeName,
        taxRateBasisPoints = taxRateBps,
        taxLabel = taxLabelVal,
      )
      val audit = QrOrderAuditEventEntity(
        eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
        orderId = orderId,
        businessId = cleanBiz,
        fromStatus = "NONE",
        toStatus = QrOrderStatus.PENDING.name,
        actorRole = "CUSTOMER",
        actorStaffId = sessEntity.customerId,
        actorName = orderEntity.customerName.ifBlank { "Customer" },
        deviceId = "QR-BROWSER",
        note = "Order submitted from ${table.displayName}",
        createdAtEpochMs = now,
      )
      try {
        qrDao.createOrderAtomically(orderEntity, itemEntities, audit)
      } catch (_: android.database.sqlite.SQLiteConstraintException) {
        // Race-condition duplicate: reload and return idempotent 200 OK
        val dup = qrDao.findOrderByIdempotencyKey(cleanBiz, idempKey)
          ?: return@withContext QrRepoResult.Error(409, QrApiErrorCodes.INVALID_REQUEST, "Duplicate order conflict.")
        return@withContext QrRepoResult.Success(dup.toDomain(qrDao.getOrderItems(cleanBiz, dup.orderId)), 200)
      }
      QrRepoResult.Success(orderEntity.toDomain(itemEntities), 201)
    }

  // --- Customer Order Status (Session-Scoped) ---

  suspend fun getCustomerOrderStatus(
    businessId: String,
    orderId: String,
    sessionToken: String,
  ): QrRepoResult<CustomerOrder> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val rawSess = sessionToken.trim()
    if (cleanBiz.isEmpty() || orderId.isBlank() || rawSess.isEmpty()) {
      return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "businessId, orderId, and sessionToken are required.")
    }
    val sess = qrDao.findCustomerSessionByTokenHash(cleanBiz, QrCryptoHelper.sha256Hex(rawSess))
      ?: return@withContext QrRepoResult.Error(401, QrApiErrorCodes.INVALID_SESSION, "Invalid customer session token.")
    if (sess.expiresAtEpochMs <= clockMs()) {
      return@withContext QrRepoResult.Error(401, QrApiErrorCodes.INVALID_SESSION, "Customer session has expired. Please scan the table QR again.")
    }
    val order = qrDao.getOrder(cleanBiz, orderId.trim())
      ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.ORDER_NOT_FOUND, "Order not found.")
    if (order.sessionId != sess.sessionId && order.customerId != sess.customerId) {
      return@withContext QrRepoResult.Error(401, QrApiErrorCodes.UNAUTHORIZED, "You cannot view another customer's order.")
    }
    val items = qrDao.getOrderItems(cleanBiz, order.orderId)
    QrRepoResult.Success(order.toDomain(items))
  }

  // --- Staff Order Queue & Lifecycle ---

  suspend fun listOrdersForStaff(
    businessId: String,
    statusFilter: Set<QrOrderStatus> = emptySet(),
    waiterFilterId: String? = null,
    limit: Int = 200,
  ): List<CustomerOrder> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val statusNames = statusFilter.map { it.name }
    val entities = qrDao.getOrdersFiltered(
      businessId = cleanBiz,
      filterByStatus = statusNames.isNotEmpty(),
      statuses = if (statusNames.isEmpty()) listOf("__NONE__") else statusNames,
      waiterFilterId = waiterFilterId?.trim()?.takeIf { it.isNotEmpty() },
      limit = limit.coerceIn(1, 500),
    )
    if (entities.isEmpty()) return@withContext emptyList()
    val itemsByOrder = entities.map { it.orderId }.chunked(500)
      .flatMap { qrDao.getOrderItemsByOrderIds(cleanBiz, it) }
      .groupBy { it.orderId }
    entities.map { it.toDomain(itemsByOrder[it.orderId].orEmpty()) }
  }

  suspend fun getOrderAuditTrail(businessId: String, orderId: String): List<QrOrderAuditEvent> =
    withContext(ioDispatcher) {
      qrDao.getAuditEvents(businessId.trim(), orderId.trim()).map {
        QrOrderAuditEvent(
          eventId = it.eventId,
          orderId = it.orderId,
          businessId = it.businessId,
          fromStatus = it.fromStatus,
          toStatus = it.toStatus,
          actorRole = it.actorRole,
          actorStaffId = it.actorStaffId,
          actorName = it.actorName,
          deviceId = it.deviceId,
          note = it.note,
          createdAtEpochMs = it.createdAtEpochMs,
        )
      }
    }

  suspend fun advanceOrderStatus(
    businessId: String,
    orderId: String,
    newStatus: QrOrderStatus,
    actorRole: StaffRole,
    actorStaffId: String,
    actorName: String,
    deviceId: String,
    note: String = "",
  ): QrRepoResult<CustomerOrder> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val existing = qrDao.getOrder(cleanBiz, orderId.trim())
      ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.ORDER_NOT_FOUND, "Order not found.")
    val currentStatus = QrOrderStatus.fromWireOrNull(existing.status)
      ?: return@withContext QrRepoResult.Error(409, QrApiErrorCodes.INVALID_TRANSITION, "Corrupted order status.")

    if (!QrOrderStateMachine.canTransition(currentStatus, newStatus)) {
      return@withContext QrRepoResult.Error(
        409,
        QrApiErrorCodes.INVALID_TRANSITION,
        "Cannot transition order from ${currentStatus.name} to ${newStatus.name}.",
      )
    }
    if (!QrOrderStateMachine.canRolePerformTransition(actorRole, currentStatus, newStatus)) {
      return@withContext QrRepoResult.Error(
        403,
        QrApiErrorCodes.FORBIDDEN,
        "Role ${actorRole.displayLabel} cannot move order to ${newStatus.displayLabel}.",
      )
    }
    val now = clockMs()
    val audit = QrOrderAuditEventEntity(
      eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
      orderId = existing.orderId,
      businessId = cleanBiz,
      fromStatus = currentStatus.name,
      toStatus = newStatus.name,
      actorRole = actorRole.wireName,
      actorStaffId = actorStaffId.trim().ifBlank { "STAFF" },
      actorName = QrCryptoHelper.sanitizeCustomerText(actorName, 60).ifBlank { actorRole.displayLabel },
      deviceId = QrCryptoHelper.sanitizeCustomerText(deviceId, 48).ifBlank { "LOCAL" },
      note = QrCryptoHelper.sanitizeCustomerText(note, 160),
      createdAtEpochMs = now,
    )
    val ok = qrDao.advanceOrderStatusAtomically(
      businessId = cleanBiz,
      orderId = existing.orderId,
      expectedCurrentStatus = currentStatus.name,
      newStatus = newStatus.name,
      auditEvent = audit,
      staffName = audit.actorName,
      deviceId = audit.deviceId,
      updatedAtEpochMs = now,
    )
    if (!ok) {
      return@withContext QrRepoResult.Error(
        409,
        QrApiErrorCodes.INVALID_TRANSITION,
        "Order status changed concurrently. Please refresh and try again.",
      )
    }
    val updated = qrDao.getOrder(cleanBiz, existing.orderId) ?: existing
    QrRepoResult.Success(updated.toDomain(qrDao.getOrderItems(cleanBiz, existing.orderId)))
  }

  /**
   * Waiter reports that payment was collected from customer.
   * Strictly DOES NOT mark `paymentStatus = PAID`, DOES NOT mark `COMPLETED`,
   * and DOES NOT modify POS financial ledgers!
   */
  suspend fun reportCollectedPayment(
    businessId: String,
    orderId: String,
    methodLabel: String,
    amountMinor: Long,
    note: String,
    staffId: String,
    staffName: String,
    actorRole: StaffRole,
  ): QrRepoResult<CustomerOrder> = withContext(ioDispatcher) {
    val access = QrRoleAccessPolicy.checkRole(actorRole, QrOrderingOperation.REPORT_PAYMENT_TO_CASHIER)
    if (access is QrAccessResult.Denied) {
      return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
    }
    val cleanBiz = businessId.trim()
    val existing = qrDao.getOrder(cleanBiz, orderId.trim())
      ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.ORDER_NOT_FOUND, "Order not found.")
    if (existing.paymentStatus == QrPaymentStatus.PAID.name) {
      return@withContext QrRepoResult.Error(409, QrApiErrorCodes.ALREADY_PAID, "This order is already paid.")
    }
    if (existing.status == QrOrderStatus.CANCELLED.name) {
      return@withContext QrRepoResult.Error(409, QrApiErrorCodes.INVALID_TRANSITION, "Cannot report payment on a cancelled order.")
    }
    if (amountMinor <= 0L) {
      return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Reported amount must be greater than zero.")
    }
    val now = clockMs()
    val cleanMethod = QrCryptoHelper.sanitizeCustomerText(methodLabel, 32).ifBlank { "CASH" }
    val cleanNote = QrCryptoHelper.sanitizeCustomerText(note, 160)
    val cleanName = QrCryptoHelper.sanitizeCustomerText(staffName, 60).ifBlank { "Waiter" }
    qrDao.recordWaiterPaymentReport(
      businessId = cleanBiz,
      orderId = existing.orderId,
      method = cleanMethod,
      amountMinor = amountMinor,
      note = cleanNote,
      staffId = staffId.trim(),
      staffName = cleanName,
      reportedAtEpochMs = now,
    )
    qrDao.insertAuditEvent(
      QrOrderAuditEventEntity(
        eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
        orderId = existing.orderId,
        businessId = cleanBiz,
        fromStatus = existing.status,
        toStatus = existing.status,
        actorRole = actorRole.wireName,
        actorStaffId = staffId.trim(),
        actorName = cleanName,
        deviceId = "WAITER-REPORT",
        note = "Payment reported to Cashier: $cleanMethod ($amountMinor minor). Awaiting Cashier approval.",
        createdAtEpochMs = now,
      ),
    )
    val updated = qrDao.getOrder(cleanBiz, existing.orderId) ?: existing
    QrRepoResult.Success(updated.toDomain(qrDao.getOrderItems(cleanBiz, existing.orderId)))
  }

  /**
   * Authoritative Cashier-only payment settlement.
   *
   * Guarantees:
   * - Waiters and unauthorized roles are HARD-BLOCKED (`403 FORBIDDEN`).
   * - Uses deterministic sale idempotency key `qro-sale:<businessId>:<orderId>` to prevent double charging.
   * - Runs through existing `RoomSaleRepository.finalizeCashSale(...)` so receipts, financial math,
   *   and Owner LAN v2 sync outbox work identically to normal POS sales.
   * - Deducts tracked inventory EXACTLY ONCE via atomic `claimInventoryDeduction`.
   */
  suspend fun settleOrderAsCashSale(
    session: CashierSession?,
    businessId: String,
    orderId: String,
    cashReceivedMinor: Long,
    deviceId: String = "CASHIER-POS",
    overrideCurrencyConfig: CurrencyConfig? = null,
    overrideTaxConfig: TaxConfiguration? = null,
    overrideRoundingMode: FinancialRoundingMode? = null,
  ): QrRepoResult<QrSettlementResult> = settlementMutex.withLock {
    withContext(ioDispatcher) {
      val cleanBiz = businessId.trim()
      val access = QrRoleAccessPolicy.checkSession(
        session = session,
        operation = QrOrderingOperation.APPROVE_AND_PROCESS_PAYMENT,
        expectedBusinessId = cleanBiz,
        nowEpochMs = clockMs(),
      )
      if (access is QrAccessResult.Denied) {
        return@withContext QrRepoResult.Error(403, QrApiErrorCodes.FORBIDDEN, access.reason)
      }
      val cashier = session!!
      val existing = qrDao.getOrder(cleanBiz, orderId.trim())
        ?: return@withContext QrRepoResult.Error(404, QrApiErrorCodes.ORDER_NOT_FOUND, "Order not found.")
      if (existing.status == QrOrderStatus.CANCELLED.name) {
        return@withContext QrRepoResult.Error(409, QrApiErrorCodes.INVALID_TRANSITION, "Cannot settle a cancelled order.")
      }

      val idempotencyKey = "qro-sale:$cleanBiz:${existing.orderId}"
      if (existing.paymentStatus == QrPaymentStatus.PAID.name && existing.linkedSaleId != null) {
        val sale = saleFinalizer.getFinalizedSale(cleanBiz, existing.linkedSaleId)
        val receipt = saleFinalizer.getReceiptForSale(cleanBiz, existing.linkedSaleId)
        if (sale != null && receipt != null) {
          val items = qrDao.getOrderItems(cleanBiz, existing.orderId)
          var deductedOnRetry = false
          if (!existing.inventoryDeducted) {
            val invRes = deductOrderInventoryExactOnce(
              cleanBiz = cleanBiz,
              orderId = existing.orderId,
              orderItems = items,
              saleLocalReference = sale.localReference,
              staffId = cashier.cashierId,
              staffName = cashier.displayName,
              actorRole = StaffRole.CASHIER.wireName,
              deviceId = deviceId,
              notePrefix = "STOCK SHORTAGE on settlement",
              reasonLabel = "settlement",
              now = clockMs(),
            )
            deductedOnRetry = invRes.deductedNow
          }
          val reloaded = qrDao.getOrder(cleanBiz, existing.orderId) ?: existing
          return@withContext QrRepoResult.Success(
            QrSettlementResult(
              order = reloaded.toDomain(items),
              saleResult = SaleFinalizationResult.Success(sale, receipt, wasDuplicate = true),
              wasAlreadySettled = true,
              inventoryDeductedNow = deductedOnRetry,
            ),
          )
        }
      }

      val orderItems = qrDao.getOrderItems(cleanBiz, existing.orderId)
      if (orderItems.isEmpty()) {
        return@withContext QrRepoResult.Error(400, QrApiErrorCodes.INVALID_REQUEST, "Order has no line items.")
      }

      val storedFin = financialConfigStorage?.load(cleanBiz)
      val currencyCfg = overrideCurrencyConfig ?: storedFin?.currencyConfig ?: CurrencyConfig.ETB
      val taxCfg = overrideTaxConfig ?: storedFin?.toTaxConfiguration() ?: TaxConfiguration.ZeroTax
      val rounding = overrideRoundingMode ?: storedFin?.roundingMode ?: FinancialRoundingMode.HALF_UP

      val cartLines = orderItems.mapIndexed { idx, item ->
        val resolvedGrams: Long? = when {
          item.weightGrams != null && item.weightGrams > 0L -> item.weightGrams
          item.isWeightBased && item.weightKg > 0.0 -> BigDecimal.valueOf(item.weightKg)
            .movePointRight(3)
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()
          else -> null
        }
        val productSnapshot = runCatching { catalogDao.getProductById(cleanBiz, item.productId) }.getOrNull()
        val weightLabel = if (item.isWeightBased && resolvedGrams != null) {
          val kg = BigDecimal.valueOf(resolvedGrams).movePointLeft(3).stripTrailingZeros().toPlainString()
          "$kg kg"
        } else null
        CartLineItem(
          lineId = "qro-line-${existing.orderId}-$idx",
          cartId = "qro-cart-${existing.orderId}",
          businessId = cleanBiz,
          productId = item.productId,
          productName = item.productNameSnapshot,
          categoryName = item.categoryIdSnapshot.ifBlank { "Menu" },
          currencyCode = currencyCfg.code,
          imageResName = null,
          selectedOptions = emptyList(),
          capturedBasePriceMinor = item.unitPriceSnapshotMinor,
          capturedOptionsDeltaMinor = 0L,
          currentCatalogPriceMinor = item.unitPriceSnapshotMinor,
          quantity = item.quantity,
          isAvailableInCatalog = true,
          trackStock = productSnapshot?.trackStock ?: false,
          stockQuantity = productSnapshot?.stockQuantity,
          isTaxable = item.isTaxable,
          isWeightBased = item.isWeightBased && resolvedGrams != null,
          weightGrams = resolvedGrams,
          weightLabel = weightLabel,
        )
      }

      val finalizationRequest = SaleFinalizationRequest(
        idempotencyKey = idempotencyKey,
        activeSession = cashier,
        activeBusinessId = cleanBiz,
        cartItems = cartLines,
        currencyConfig = currencyCfg,
        taxConfiguration = taxCfg,
        roundingMode = rounding,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = cashReceivedMinor,
        clearCartOnSuccess = false,
        deductTrackedInventory = false, // Handled below with QR exact-once CAS flag to prevent double deduction
        sourceType = "QR_ORDER_SETTLEMENT",
        deviceId = deviceId,
      )

      val saleRes = saleFinalizer.finalizeCashSale(finalizationRequest)
      if (saleRes is SaleFinalizationResult.Failure) {
        val code = when (saleRes.reason) {
          SaleFinalizationFailureReason.INVALID_SESSION,
          SaleFinalizationFailureReason.EXPIRED_SESSION,
          -> QrApiErrorCodes.FORBIDDEN
          SaleFinalizationFailureReason.BUSINESS_MISMATCH -> QrApiErrorCodes.BUSINESS_MISMATCH
          else -> QrApiErrorCodes.INVALID_REQUEST
        }
        return@withContext QrRepoResult.Error(400, code, saleRes.message)
      }
      val success = saleRes as SaleFinalizationResult.Success
      val now = clockMs()

      // Link order to SaleTransaction & mark COMPLETED/PAID
      val marked = qrDao.markOrderPaidAndCompleted(
        businessId = cleanBiz,
        orderId = existing.orderId,
        saleId = success.sale.saleId,
        localReference = success.sale.localReference,
        staffName = cashier.displayName,
        deviceId = deviceId,
        updatedAtEpochMs = now,
      )
      if (marked == 1) {
        qrDao.insertAuditEvent(
          QrOrderAuditEventEntity(
            eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            orderId = existing.orderId,
            businessId = cleanBiz,
            fromStatus = existing.status,
            toStatus = QrOrderStatus.COMPLETED.name,
            actorRole = StaffRole.CASHIER.wireName,
            actorStaffId = cashier.cashierId,
            actorName = cashier.displayName,
            deviceId = deviceId,
            note = "Paid via Cash POS sale ${success.sale.localReference}",
            createdAtEpochMs = now,
          ),
        )
      }

      val latestOrderBeforeInv = qrDao.getOrder(cleanBiz, existing.orderId) ?: existing
      val deductedNow = if (!latestOrderBeforeInv.inventoryDeducted) {
        deductOrderInventoryExactOnce(
          cleanBiz = cleanBiz,
          orderId = existing.orderId,
          orderItems = orderItems,
          saleLocalReference = success.sale.localReference,
          staffId = cashier.cashierId,
          staffName = cashier.displayName,
          actorRole = StaffRole.CASHIER.wireName,
          deviceId = deviceId,
          notePrefix = "STOCK SHORTAGE on settlement",
          reasonLabel = "settlement",
          now = now,
        ).deductedNow
      } else {
        false
      }

      if (!success.wasDuplicate) {
        onSaleSettled?.invoke()
      }

      val reloaded = qrDao.getOrder(cleanBiz, existing.orderId) ?: existing
      QrRepoResult.Success(
        QrSettlementResult(
          order = reloaded.toDomain(orderItems),
          saleResult = success,
          wasAlreadySettled = success.wasDuplicate || marked == 0,
          inventoryDeductedNow = deductedNow,
        ),
      )
    }
  }

  /**
   * Executes exact-once inventory deduction for every line item in a committed QR settlement.
   *
   * When [database] is provided, each tracked line's stock decrement and `inventory_movements`
   * ledger insert run inside a single `KurtJamboDatabase.withTransaction` guarded by the unique
   * `(businessId, idempotencyKey)` index so concurrent repository instances or crash recoveries
   * cannot double-decrement stock.
   *
   * Never sets `inventoryDeducted = 1` unless every tracked line either already has a durable
   * ledger entry or succeeded atomically.
   */
  private suspend fun deductOrderInventoryExactOnce(
    cleanBiz: String,
    orderId: String,
    orderItems: List<QrCustomerOrderItemEntity>,
    saleLocalReference: String,
    staffId: String,
    staffName: String,
    actorRole: String,
    deviceId: String,
    notePrefix: String,
    reasonLabel: String,
    now: Long,
  ): InventoryDeductionResult {
    val shortageProducts = ArrayList<String>()
    var anyTrackedDecremented = false
    for (item in orderItems) {
      val lineKey = "qro-inv:$cleanBiz:$orderId:${item.itemId}"
      val shortageLabel = "${item.productNameSnapshot} (req=${item.quantity})"
      val lineOutcome = if (database != null) {
        try {
          database.withTransaction {
            if (inventoryMovementDao?.findByIdempotencyKey(cleanBiz, lineKey) != null) {
              return@withTransaction 0 // already deducted
            }
            val prod = catalogDao.getProductById(cleanBiz, item.productId)
              ?: return@withTransaction 0
            if (!prod.trackStock) return@withTransaction 0
            val beforeQty = (prod.stockQuantity ?: 0).coerceAtLeast(0)
            val rows = catalogDao.decrementStockIfTracked(cleanBiz, item.productId, item.quantity, now)
            if (rows != 1) {
              return@withTransaction -1 // shortage
            }
            if (inventoryMovementDao != null) {
              val afterQty = (beforeQty - item.quantity).coerceAtLeast(0)
              val insertedId = inventoryMovementDao.insertIgnore(
                InventoryMovementEntity(
                  movementId = "mov_${UUID.randomUUID()}",
                  businessId = cleanBiz,
                  productId = item.productId,
                  movementType = InventoryMovementType.QR_ORDER_SETTLEMENT,
                  quantityDelta = -item.quantity,
                  quantityBefore = beforeQty,
                  quantityAfter = afterQty,
                  unitLabel = if (item.isWeightBased) "kg" else "unit",
                  sourceTransactionType = "QR_ORDER",
                  sourceTransactionId = orderId,
                  staffId = staffId,
                  staffName = staffName,
                  reason = "QR order $orderId $reasonLabel ($saleLocalReference)",
                  idempotencyKey = lineKey,
                  createdAtEpochMs = now,
                ),
              )
              if (insertedId == -1L) {
                throw DuplicateInventoryMovementRollback()
              }
            }
            1 // decremented now
          }
        } catch (_: DuplicateInventoryMovementRollback) {
          0 // rolled back duplicate decrement; ledger entry already exists
        }
      } else {
        if (inventoryMovementDao?.findByIdempotencyKey(cleanBiz, lineKey) != null) {
          0
        } else {
          val prod = catalogDao.getProductById(cleanBiz, item.productId)
          if (prod == null || !prod.trackStock) {
            0
          } else {
            val beforeQty = (prod.stockQuantity ?: 0).coerceAtLeast(0)
            val rows = catalogDao.decrementStockIfTracked(cleanBiz, item.productId, item.quantity, now)
            if (rows == 1) {
              val afterQty = (beforeQty - item.quantity).coerceAtLeast(0)
              inventoryMovementDao?.insertIgnore(
                InventoryMovementEntity(
                  movementId = "mov_${UUID.randomUUID()}",
                  businessId = cleanBiz,
                  productId = item.productId,
                  movementType = InventoryMovementType.QR_ORDER_SETTLEMENT,
                  quantityDelta = -item.quantity,
                  quantityBefore = beforeQty,
                  quantityAfter = afterQty,
                  unitLabel = if (item.isWeightBased) "kg" else "unit",
                  sourceTransactionType = "QR_ORDER",
                  sourceTransactionId = orderId,
                  staffId = staffId,
                  staffName = staffName,
                  reason = "QR order $orderId $reasonLabel ($saleLocalReference)",
                  idempotencyKey = lineKey,
                  createdAtEpochMs = now,
                ),
              )
              1
            } else {
              -1
            }
          }
        }
      }
      when (lineOutcome) {
        1 -> anyTrackedDecremented = true
        -1 -> {
          val latestAvail = runCatching { catalogDao.getProductById(cleanBiz, item.productId)?.stockQuantity }.getOrNull()
          shortageProducts.add(
            if (latestAvail != null) "${item.productNameSnapshot} (req=${item.quantity}, avail=$latestAvail)" else shortageLabel,
          )
        }
      }
    }

    return if (shortageProducts.isNotEmpty()) {
      val shortageNote = "$notePrefix: ${shortageProducts.joinToString(", ").take(120)}"
      val latestAuditNote = runCatching {
        qrDao.getAuditEvents(cleanBiz, orderId).lastOrNull()?.note
      }.getOrNull()
      if (latestAuditNote != shortageNote) {
        qrDao.insertAuditEvent(
          QrOrderAuditEventEntity(
            eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            orderId = orderId,
            businessId = cleanBiz,
            fromStatus = QrOrderStatus.COMPLETED.name,
            toStatus = QrOrderStatus.COMPLETED.name,
            actorRole = "SYSTEM",
            actorStaffId = "INVENTORY",
            actorName = if (deviceId == "RECOVERY") "Recovery Guard" else "Inventory Guard",
            deviceId = deviceId,
            note = shortageNote,
            createdAtEpochMs = now,
          ),
        )
        runCatching {
          auditLogger?.record(
            businessId = cleanBiz,
            actorStaffId = staffId,
            actorRole = actorRole,
            actorName = staffName,
            deviceId = deviceId,
            actionType = "QR_INVENTORY_SHORTAGE",
            outcome = "DENIED",
            sourceEntityType = "QR_ORDER",
            sourceEntityId = orderId,
            details = shortageNote,
          )
        }
      }
      InventoryDeductionResult(allSatisfied = false, deductedNow = false)
    } else {
      val claimed = qrDao.claimInventoryDeduction(cleanBiz, orderId, now)
      InventoryDeductionResult(
        allSatisfied = true,
        deductedNow = claimed == 1 || anyTrackedDecremented,
      )
    }
  }

  /**
   * Process-restart recovery helper serialized by [settlementMutex]:
   * 1. Scans ALL unpaid active QR orders via keyset pagination (no 500-row blind spot) and
   *    finishes linkage + exact-once stock deduction for any order whose POS SaleTransaction
   *    already committed before a crash.
   * 2. Scans ALL `PAID` QR orders with `inventoryDeducted = 0` (crash between
   *    `markOrderPaidAndCompleted` and `claimInventoryDeduction`, or post-restock shortage
   *    recovery) and completes inventory deduction without duplicating sales or stock writes.
   */
  suspend fun reconcilePendingSettlements(businessId: String): Int = settlementMutex.withLock {
    withContext(ioDispatcher) {
      val cleanBiz = businessId.trim()
      if (cleanBiz.isEmpty()) return@withContext 0
      var reconciled = 0
      val now = clockMs()
      val attemptedOrderIds = HashSet<String>()

      // Pass 1: UNPAID orders whose POS sale already committed before a crash
      var beforeTs: Long? = null
      var beforeId = ""
      while (true) {
        val page = qrDao.getUnpaidActiveOrdersKeyset(
          businessId = cleanBiz,
          beforeCreatedAtEpochMs = beforeTs,
          beforeOrderId = beforeId,
          limit = 500,
        )
        if (page.isEmpty()) break
        for (order in page) {
          val sale = saleDao.findSaleByIdempotencyKey("qro-sale:$cleanBiz:${order.orderId}") ?: continue
          attemptedOrderIds.add(order.orderId)
          val marked = qrDao.markOrderPaidAndCompleted(
            businessId = cleanBiz,
            orderId = order.orderId,
            saleId = sale.saleId,
            localReference = sale.localReference,
            staffName = sale.cashierDisplayName,
            deviceId = "RECOVERY",
            updatedAtEpochMs = now,
          )
          if (marked == 1) {
            qrDao.insertAuditEvent(
              QrOrderAuditEventEntity(
                eventId = "evt_${UUID.randomUUID().toString().replace("-", "").take(14)}",
                orderId = order.orderId,
                businessId = cleanBiz,
                fromStatus = order.status,
                toStatus = QrOrderStatus.COMPLETED.name,
                actorRole = "SYSTEM",
                actorStaffId = "RECOVERY",
                actorName = "Recovery Guard",
                deviceId = "RECOVERY",
                note = "Recovered link to committed POS sale ${sale.localReference}",
                createdAtEpochMs = now,
              ),
            )
          }
          var deductedNow = false
          if (!order.inventoryDeducted) {
            deductedNow = deductOrderInventoryExactOnce(
              cleanBiz = cleanBiz,
              orderId = order.orderId,
              orderItems = qrDao.getOrderItems(cleanBiz, order.orderId),
              saleLocalReference = sale.localReference,
              staffId = sale.cashierId,
              staffName = sale.cashierDisplayName,
              actorRole = "SYSTEM",
              deviceId = "RECOVERY",
              notePrefix = "Recovery stock shortage",
              reasonLabel = "recovery settlement",
              now = now,
            ).deductedNow
          }
          if (marked == 1 || deductedNow) reconciled++
        }
        if (page.size < 500) break
        beforeTs = page.last().createdAtEpochMs
        beforeId = page.last().orderId
      }

      // Pass 2: PAID orders that still have inventoryDeducted = 0
      beforeTs = null
      beforeId = ""
      while (true) {
        val page = qrDao.getPaidOrdersPendingInventoryKeyset(
          businessId = cleanBiz,
          beforeCreatedAtEpochMs = beforeTs,
          beforeOrderId = beforeId,
          limit = 500,
        )
        if (page.isEmpty()) break
        for (order in page) {
          if (!attemptedOrderIds.add(order.orderId)) continue
          val sale = saleDao.findSaleByIdempotencyKey("qro-sale:$cleanBiz:${order.orderId}")
            ?: order.linkedSaleId?.let { saleDao.getSaleById(cleanBiz, it) }
            ?: continue
          val invRes = deductOrderInventoryExactOnce(
            cleanBiz = cleanBiz,
            orderId = order.orderId,
            orderItems = qrDao.getOrderItems(cleanBiz, order.orderId),
            saleLocalReference = sale.localReference,
            staffId = sale.cashierId,
            staffName = sale.cashierDisplayName,
            actorRole = "SYSTEM",
            deviceId = "RECOVERY",
            notePrefix = "Recovery stock shortage",
            reasonLabel = "recovery settlement",
            now = now,
          )
          if (invRes.deductedNow) reconciled++
        }
        if (page.size < 500) break
        beforeTs = page.last().createdAtEpochMs
        beforeId = page.last().orderId
      }

      if (reconciled > 0) {
        onSaleSettled?.invoke()
      }
      reconciled
    }
  }

  private fun resolveCurrencyConfig(businessId: String): CurrencyConfig =
    financialConfigStorage?.load(businessId)?.currencyConfig ?: CurrencyConfig.ETB

  private fun pow10(n: Int): Long {
    var result = 1L
    repeat(n.coerceIn(0, 6)) { result *= 10L }
    return result
  }

  private fun parseCsvSet(csv: String): Set<String> =
    csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

  private fun resolveTableSecret(entity: QrDiningTableEntity): String {
    val stored = tokenStorage.loadTableSecret(entity.businessId, entity.tableId)
    if (!stored.isNullOrBlank()) return stored
    return if (entity.qrTokenSecret == KEYSTORE_SECRET_SENTINEL) "" else entity.qrTokenSecret
  }

  private fun QrDiningTableEntity.toDomain(
    resolveSecret: Boolean = true,
    resolvedSecret: String? = null,
  ) = DiningTable(
    tableId = tableId,
    businessId = businessId,
    displayName = displayName,
    zoneLabel = zoneLabel,
    qrTokenSecret = resolvedSecret ?: if (resolveSecret) resolveTableSecret(this) else "",
    qrVersion = qrVersion,
    isActive = isActive,
    assignedWaiterId = assignedWaiterId,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun LocalStaffAccountEntity.toDomain() = LocalStaffAccount(
    staffId = staffId,
    businessId = businessId,
    displayName = displayName,
    role = StaffRole.fromWireExact(role) ?: StaffRole.UNKNOWN,
    assignedTableIds = parseCsvSet(assignedTableIdsCsv),
    isActive = isActive,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun QrCustomerOrderItemEntity.toDomain() = CustomerOrderItem(
    itemId = itemId,
    orderId = orderId,
    businessId = businessId,
    productId = productId,
    productNameSnapshot = productNameSnapshot,
    categoryIdSnapshot = categoryIdSnapshot,
    unitLabelSnapshot = unitLabelSnapshot,
    isWeightBased = isWeightBased,
    quantity = quantity,
    weightKg = weightKg,
    unitPriceSnapshotMinor = unitPriceSnapshotMinor,
    lineTotalMinor = lineTotalMinor,
    cookingStyle = cookingStyle,
    specialNotes = specialNotes,
    isTaxable = isTaxable,
    weightGrams = weightGrams,
  )

  private fun QrCustomerOrderEntity.toDomain(items: List<QrCustomerOrderItemEntity>) = CustomerOrder(
    orderId = orderId,
    businessId = businessId,
    tableId = tableId,
    tableNameSnapshot = tableNameSnapshot,
    qrVersion = qrVersion,
    sessionId = sessionId,
    customerId = customerId,
    customerName = customerName,
    customerPhone = customerPhone,
    idempotencyKey = idempotencyKey,
    status = QrOrderStatus.fromWireOrNull(status) ?: QrOrderStatus.PENDING,
    paymentStatus = QrPaymentStatus.fromWireOrNull(paymentStatus) ?: QrPaymentStatus.UNPAID,
    currencyCode = currencyCode,
    subtotalMinor = subtotalMinor,
    totalMinor = totalMinor,
    notes = notes,
    assignedWaiterId = assignedWaiterId,
    paymentReportedByWaiter = paymentReportedByWaiter,
    reportedPaymentMethod = reportedPaymentMethod,
    reportedAmountMinor = reportedAmountMinor,
    reportedPaymentNote = reportedPaymentNote,
    reportedByStaffId = reportedByStaffId,
    reportedByStaffName = reportedByStaffName,
    reportedAtEpochMs = reportedAtEpochMs,
    linkedSaleId = linkedSaleId,
    linkedLocalReference = linkedLocalReference,
    inventoryDeducted = inventoryDeducted,
    lastUpdatedByStaffName = lastUpdatedByStaffName,
    lastUpdatedByDeviceId = lastUpdatedByDeviceId,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
    items = items.map { it.toDomain() },
    taxAmountMinor = taxAmountMinor,
    taxMode = taxMode,
    taxRateBasisPoints = taxRateBasisPoints,
    taxLabel = taxLabel,
  )

  companion object {
    const val KEYSTORE_SECRET_SENTINEL = "KS_ENC_V1"
    private const val MIN_TABLE_SECRET_BYTES = 16
    private val STAFF_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$")
    private const val MAX_ORDER_ITEMS = 50
    private const val MAX_LINE_QTY = 99
  }
}

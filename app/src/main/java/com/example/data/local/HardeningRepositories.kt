package com.example.data.local

import androidx.room.withTransaction
import com.example.domain.finance.FinancialEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Normalizes phone numbers for consistent business-scoped customer deduplication across
 * local Ethiopian formats (`0911...`, `+251911...`, `251911...`) and international digits.
 */
object PhoneNormalizer {
  fun normalize(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val digitsOnly = raw.filter { it.isDigit() }
    if (digitsOnly.isEmpty()) return ""
    return when {
      digitsOnly.startsWith("251") && digitsOnly.length == 12 -> "0${digitsOnly.drop(3)}"
      digitsOnly.startsWith("00251") && digitsOnly.length == 14 -> "0${digitsOnly.drop(5)}"
      digitsOnly.startsWith("9") && digitsOnly.length == 9 -> "0$digitsOnly"
      digitsOnly.startsWith("7") && digitsOnly.length == 9 -> "0$digitsOnly"
      else -> digitsOnly
    }
  }
}

/**
 * Business-day (`Africa/Addis_Ababa`, UTC+3) and UTC calendar day formatter (`YYYY-MM-DD`),
 * safe across API 24+ (zero java.time desugaring needed).
 */
object DayKeyFormatter {
  val ETHIOPIA_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Africa/Addis_Ababa")

  fun formatBusinessDay(epochMs: Long, timeZone: TimeZone = ETHIOPIA_TIME_ZONE): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    sdf.timeZone = timeZone
    return sdf.format(Date(epochMs))
  }

  fun formatUtcDay(epochMs: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date(epochMs))
  }
}

/**
 * Redacts any credential-like substrings before writing to `security_audit_logs`.
 */
object AuditRedactor {
  private val SENSITIVE_KEY_PATTERN = Regex(
    "(?i)(pin|password|passcode|token|secret|private[_-]?key|apikey|api[_-]?key|authorization|session|bearer)\\s*[:=]\\s*[^\\s,;|}]+",
  )

  fun redact(details: String, maxLength: Int = 400): String {
    val cleaned = SENSITIVE_KEY_PATTERN.replace(details) { match ->
      val key = match.groupValues[1]
      "$key=[REDACTED]"
    }
    return cleaned.take(maxLength)
  }
}

class SecurityAuditLogger(
  private val auditDao: AuditAndEventDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun record(
    businessId: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
    actionType: String,
    outcome: String,
    sourceEntityType: String = "",
    sourceEntityId: String = "",
    details: String = "",
  ) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    auditDao.insertAuditLog(
      SecurityAuditLogEntity(
        auditId = "aud_${UUID.randomUUID()}",
        businessId = businessId.trim(),
        actorStaffId = actorStaffId.trim().ifBlank { "SYSTEM" },
        actorRole = actorRole.trim().ifBlank { "SYSTEM" },
        actorName = actorName.trim().ifBlank { "System" }.take(80),
        deviceId = deviceId.trim().ifBlank { "LOCAL" }.take(64),
        actionType = actionType.trim().uppercase(Locale.US),
        outcome = outcome.trim().uppercase(Locale.US),
        sourceEntityType = sourceEntityType.trim().take(48),
        sourceEntityId = sourceEntityId.trim().take(96),
        redactedDetails = AuditRedactor.redact(details),
        createdAtEpochMs = clockMs(),
      ),
    )
  }
}

class BusinessEventRecorder(
  private val auditDao: AuditAndEventDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun recordEvent(
    businessId: String,
    deviceId: String,
    eventType: String,
    sourceTransactionId: String,
    idempotencyKey: String,
    payloadJson: String,
    schemaVersion: Int = 1,
    timestampMs: Long = clockMs(),
  ): Boolean = withContext(ioDispatcher) {
    if (businessId.isBlank() || idempotencyKey.isBlank()) return@withContext false
    val rowId = auditDao.insertBusinessEvent(
      BusinessEventEntity(
        eventId = "evt_${UUID.randomUUID()}",
        businessId = businessId.trim(),
        deviceId = deviceId.trim().ifBlank { "CASHIER-POS" },
        eventType = eventType.trim().uppercase(Locale.US),
        sourceTransactionId = sourceTransactionId.trim(),
        idempotencyKey = idempotencyKey.trim(),
        schemaVersion = schemaVersion,
        payloadJson = payloadJson,
        syncStatus = "PENDING",
        createdAtEpochMs = timestampMs,
      ),
    )
    rowId != -1L
  }
}

class CustomerRepository(
  private val customerDao: CustomerDao,
  private val auditLogger: SecurityAuditLogger? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun findOrCreateByPhone(
    businessId: String,
    fullName: String,
    phoneRaw: String,
    email: String? = null,
    notes: String? = null,
  ): CustomerEntity = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val normalized = PhoneNormalizer.normalize(phoneRaw)
    if (normalized.isNotEmpty()) {
      val existing = customerDao.findActiveByNormalizedPhone(cleanBiz, normalized)
      if (existing != null) return@withContext existing
    }
    val now = clockMs()
    val cleanName = fullName.trim().ifBlank { "Customer" }.take(120)
    val entity = CustomerEntity(
      customerId = "cust_${UUID.randomUUID()}",
      businessId = cleanBiz,
      fullName = cleanName,
      nameLower = cleanName.lowercase(Locale.US),
      phoneRaw = phoneRaw.trim().take(32),
      phoneNormalized = normalized,
      email = email?.trim()?.takeIf { it.isNotEmpty() }?.take(120),
      notes = notes?.trim()?.takeIf { it.isNotEmpty() }?.take(250),
      createdAtEpochMs = now,
      updatedAtEpochMs = now,
    )
    customerDao.insertCustomer(entity)
    entity
  }

  suspend fun searchActive(businessId: String, query: String, limit: Int = 50): List<CustomerEntity> =
    withContext(ioDispatcher) {
      val trimmed = query.trim()
      val prefix = if (trimmed.any { it.isDigit() }) {
        PhoneNormalizer.normalize(trimmed)
      } else {
        trimmed.lowercase(Locale.US)
      }
      customerDao.searchActiveCustomersPage(businessId.trim(), prefix, limit.coerceIn(1, 200))
    }

  suspend fun mergeDuplicates(
    businessId: String,
    sourceCustomerId: String,
    targetCustomerId: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): Boolean = withContext(ioDispatcher) {
    val ok = customerDao.mergeCustomersAtomically(
      businessId = businessId.trim(),
      sourceCustomerId = sourceCustomerId.trim(),
      targetCustomerId = targetCustomerId.trim(),
      updatedAtEpochMs = clockMs(),
    )
    auditLogger?.record(
      businessId = businessId,
      actorStaffId = actorStaffId,
      actorRole = actorRole,
      actorName = actorName,
      deviceId = deviceId,
      actionType = "CUSTOMER_MERGE",
      outcome = if (ok) "SUCCESS" else "FAILED",
      sourceEntityType = "CUSTOMER",
      sourceEntityId = targetCustomerId,
      details = "sourceCustomerId=$sourceCustomerId targetCustomerId=$targetCustomerId",
    )
    ok
  }
}

sealed class InventoryAdjustmentResult {
  data class Applied(val movement: InventoryMovementEntity, val wasDuplicate: Boolean = false) : InventoryAdjustmentResult()
  data class Rejected(val reason: String) : InventoryAdjustmentResult()
}

class InventoryLedgerRepository(
  private val db: KurtJamboDatabase,
  private val catalogDao: CatalogDao = db.catalogDao(),
  private val movementDao: InventoryMovementDao = db.inventoryMovementDao(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  /**
   * Atomically adjusts tracked product stock and appends an immutable `inventory_movements` row.
   * Prevents negative stock unless [allowNegative] is explicitly enabled.
   */
  suspend fun recordStockAdjustment(
    businessId: String,
    productId: String,
    movementType: String,
    quantityDelta: Int,
    unitLabel: String = "unit",
    sourceTransactionType: String,
    sourceTransactionId: String,
    staffId: String,
    staffName: String,
    reason: String,
    idempotencyKey: String,
    allowNegative: Boolean = false,
  ): InventoryAdjustmentResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanKey = idempotencyKey.trim()
    if (cleanBiz.isEmpty() || cleanKey.isEmpty()) {
      return@withContext InventoryAdjustmentResult.Rejected("Missing businessId or idempotencyKey.")
    }
    if (quantityDelta == 0) {
      return@withContext InventoryAdjustmentResult.Rejected("Quantity delta must be non-zero.")
    }

    val existing = movementDao.findByIdempotencyKey(cleanBiz, cleanKey)
    if (existing != null) {
      return@withContext InventoryAdjustmentResult.Applied(existing, wasDuplicate = true)
    }

    val now = clockMs()
    var outcome: InventoryAdjustmentResult? = null
    db.withTransaction {
      val product = catalogDao.getProductById(cleanBiz, productId.trim())
      if (product == null) {
        outcome = InventoryAdjustmentResult.Rejected("Product not found.")
        return@withTransaction
      }
      val dupInside = movementDao.findByIdempotencyKey(cleanBiz, cleanKey)
      if (dupInside != null) {
        outcome = InventoryAdjustmentResult.Applied(dupInside, wasDuplicate = true)
        return@withTransaction
      }
      val before = product.stockQuantity ?: 0
      val after = before + quantityDelta
      if (!allowNegative && product.trackStock && after < 0) {
        outcome = InventoryAdjustmentResult.Rejected(
          "Insufficient stock for ${product.name}: available=$before, requested=$quantityDelta.",
        )
        return@withTransaction
      }
      val movement = InventoryMovementEntity(
        movementId = "inv_${UUID.randomUUID()}",
        businessId = cleanBiz,
        productId = product.id,
        movementType = movementType,
        quantityDelta = quantityDelta,
        quantityBefore = before,
        quantityAfter = after,
        unitLabel = unitLabel.ifBlank { "unit" },
        sourceTransactionType = sourceTransactionType,
        sourceTransactionId = sourceTransactionId,
        staffId = staffId.ifBlank { "SYSTEM" },
        staffName = staffName.ifBlank { "System" },
        reason = reason.take(200),
        idempotencyKey = cleanKey,
        createdAtEpochMs = now,
      )
      if (product.trackStock) {
        catalogDao.upsertProducts(
          listOf(
            product.copy(
              stockQuantity = after,
              isAvailable = if (after <= 0) false else product.isAvailable,
              updatedAtEpochMs = now,
            ),
          ),
        )
      }
      movementDao.insertIgnore(movement)
      outcome = InventoryAdjustmentResult.Applied(movement, wasDuplicate = false)
    }
    outcome ?: InventoryAdjustmentResult.Rejected("Unable to apply stock adjustment.")
  }
}

sealed class StockTransferResult {
  data class Success(val transfer: StockTransferEntity, val items: List<StockTransferItemEntity>, val wasDuplicate: Boolean = false) : StockTransferResult()
  data class Failure(val reason: String) : StockTransferResult()
}

data class TransferLineRequest(
  val productId: String,
  val productName: String,
  val requestedQuantity: Int,
  val unitLabel: String = "unit",
  val notes: String = "",
)

class StockTransferRepository(
  private val db: KurtJamboDatabase,
  private val transferDao: StockTransferDao = db.stockTransferDao(),
  private val movementDao: InventoryMovementDao = db.inventoryMovementDao(),
  private val catalogDao: CatalogDao = db.catalogDao(),
  private val auditLogger: SecurityAuditLogger? = null,
  private val eventRecorder: BusinessEventRecorder? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun createTransfer(
    businessId: String,
    idempotencyKey: String,
    sourceLocationId: String,
    destinationLocationId: String,
    requestedByStaffId: String,
    requestedByStaffName: String,
    lines: List<TransferLineRequest>,
    notes: String = "",
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanKey = idempotencyKey.trim()
    if (cleanBiz.isEmpty() || cleanKey.isEmpty() || lines.isEmpty()) {
      return@withContext StockTransferResult.Failure("Transfer requires businessId, idempotencyKey, and at least one item.")
    }
    if (lines.any { it.requestedQuantity <= 0 }) {
      return@withContext StockTransferResult.Failure("Transfer quantities must be strictly positive.")
    }
    if (sourceLocationId.trim() == destinationLocationId.trim()) {
      return@withContext StockTransferResult.Failure("Source and destination locations must differ.")
    }
    val existing = transferDao.findByIdempotencyKey(cleanBiz, cleanKey)
    if (existing != null) {
      return@withContext StockTransferResult.Success(existing, transferDao.getItems(cleanBiz, existing.transferId), wasDuplicate = true)
    }

    val now = clockMs()
    val transferId = "trf_${UUID.randomUUID()}"
    val ref = "TRF-${now.toString().takeLast(6)}-${UUID.randomUUID().toString().take(4).uppercase(Locale.US)}"
    val transfer = StockTransferEntity(
      transferId = transferId,
      transferReference = ref,
      businessId = cleanBiz,
      idempotencyKey = cleanKey,
      sourceLocationId = sourceLocationId.trim(),
      destinationLocationId = destinationLocationId.trim(),
      status = StockTransferStatus.DRAFT,
      requestedByStaffId = requestedByStaffId.trim(),
      requestedByStaffName = requestedByStaffName.trim(),
      notes = notes.take(240),
      createdAtEpochMs = now,
      updatedAtEpochMs = now,
    )
    val items = lines.mapIndexed { idx, line ->
      StockTransferItemEntity(
        transferItemId = "$transferId-${idx.toString().padStart(3, '0')}",
        transferId = transferId,
        businessId = cleanBiz,
        productId = line.productId.trim(),
        productNameSnapshot = line.productName.trim(),
        requestedQuantity = line.requestedQuantity,
        unitLabel = line.unitLabel,
        notes = line.notes.take(160),
      )
    }
    db.withTransaction {
      transferDao.insertTransfer(transfer)
      transferDao.insertItems(items)
    }
    StockTransferResult.Success(transfer, items)
  }

  suspend fun authorizeTransfer(
    businessId: String,
    transferId: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val now = clockMs()
    val updated = transferDao.transitionTransferIfMatches(
      businessId = cleanBiz,
      transferId = transferId,
      expectedStatus = StockTransferStatus.DRAFT,
      newStatus = StockTransferStatus.AUTHORIZED,
      authorizedByStaffId = actorStaffId,
      authorizedByStaffName = actorName,
      authorizedAtEpochMs = now,
      updatedAtEpochMs = now,
    )
    if (updated != 1) {
      return@withContext StockTransferResult.Failure("Transfer cannot be authorized in its current status.")
    }
    auditLogger?.record(cleanBiz, actorStaffId, actorRole, actorName, deviceId, "STOCK_TRANSFER_AUTHORIZE", "SUCCESS", "STOCK_TRANSFER", transferId)
    val reload = transferDao.getTransfer(cleanBiz, transferId)!!
    StockTransferResult.Success(reload, transferDao.getItems(cleanBiz, transferId))
  }

  suspend fun dispatchTransfer(
    businessId: String,
    transferId: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val transfer = transferDao.getTransfer(cleanBiz, transferId)
      ?: return@withContext StockTransferResult.Failure("Transfer not found.")
    if (transfer.status != StockTransferStatus.AUTHORIZED) {
      return@withContext StockTransferResult.Failure("Only AUTHORIZED transfers can be dispatched.")
    }
    val items = transferDao.getItems(cleanBiz, transferId)
    val now = clockMs()
    var failedReason: String? = null
    try {
      db.withTransaction {
        for (item in items) {
          val product = catalogDao.getProductById(cleanBiz, item.productId)
          val before = product?.stockQuantity ?: 0
          if (product != null && product.trackStock) {
            val dec = catalogDao.decrementStockIfTracked(cleanBiz, product.id, item.requestedQuantity, now)
            if (dec != 1) {
              failedReason = "Insufficient stock to dispatch ${item.productNameSnapshot}."
              throw IllegalStateException(failedReason)
            }
          }
          val after = if (product?.trackStock == true) before - item.requestedQuantity else before
          transferDao.updateItemDispatched(cleanBiz, item.transferItemId, item.requestedQuantity)
          movementDao.insertIgnore(
            InventoryMovementEntity(
              movementId = "inv_${UUID.randomUUID()}",
              businessId = cleanBiz,
              productId = item.productId,
              movementType = InventoryMovementType.TRANSFER_OUT,
              quantityDelta = -item.requestedQuantity,
              quantityBefore = before,
              quantityAfter = after,
              unitLabel = item.unitLabel,
              sourceTransactionType = "STOCK_TRANSFER",
              sourceTransactionId = transferId,
              staffId = actorStaffId,
              staffName = actorName,
              reason = "Dispatch transfer ${transfer.transferReference} to ${transfer.destinationLocationId}",
              idempotencyKey = "trf-out:$cleanBiz:$transferId:${item.transferItemId}",
              createdAtEpochMs = now,
            ),
          )
        }
        val moved = transferDao.transitionTransferIfMatches(
          businessId = cleanBiz,
          transferId = transferId,
          expectedStatus = StockTransferStatus.AUTHORIZED,
          newStatus = StockTransferStatus.DISPATCHED,
          dispatchedByStaffId = actorStaffId,
          dispatchedAtEpochMs = now,
          updatedAtEpochMs = now,
        )
        if (moved != 1) {
          failedReason = "Transfer status changed concurrently."
          throw IllegalStateException(failedReason)
        }
      }
    } catch (e: IllegalStateException) {
      return@withContext StockTransferResult.Failure(failedReason ?: e.message ?: "Unable to dispatch transfer.")
    }
    if (failedReason != null) return@withContext StockTransferResult.Failure(failedReason!!)
    auditLogger?.record(cleanBiz, actorStaffId, actorRole, actorName, deviceId, "STOCK_TRANSFER_DISPATCH", "SUCCESS", "STOCK_TRANSFER", transferId)
    val reload = transferDao.getTransfer(cleanBiz, transferId)!!
    StockTransferResult.Success(reload, transferDao.getItems(cleanBiz, transferId))
  }

  suspend fun receiveTransfer(
    businessId: String,
    transferId: String,
    receivedByItemId: Map<String, Int>,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val transfer = transferDao.getTransfer(cleanBiz, transferId)
      ?: return@withContext StockTransferResult.Failure("Transfer not found.")
    if (transfer.status != StockTransferStatus.DISPATCHED && transfer.status != StockTransferStatus.PARTIALLY_RECEIVED) {
      return@withContext StockTransferResult.Failure("Transfer must be DISPATCHED before receiving.")
    }
    val items = transferDao.getItems(cleanBiz, transferId)
    val now = clockMs()
    var allFullyReceived = true
    var err: String? = null
    try {
      db.withTransaction {
        for (item in items) {
          val addNow = receivedByItemId[item.transferItemId] ?: 0
          if (addNow < 0) {
            err = "Received quantity cannot be negative."
            throw IllegalStateException(err)
          }
          val totalReceived = item.receivedQuantity + addNow
          if (totalReceived > item.dispatchedQuantity) {
            err = "Cannot receive more than dispatched for ${item.productNameSnapshot}."
            throw IllegalStateException(err)
          }
          val discrepancy = item.dispatchedQuantity - totalReceived
          if (discrepancy > 0) allFullyReceived = false
          transferDao.updateItemReceived(cleanBiz, item.transferItemId, totalReceived, discrepancy)
          if (addNow > 0) {
            val product = catalogDao.getProductById(cleanBiz, item.productId)
            val before = product?.stockQuantity ?: 0
            val after = before + addNow
            if (product != null && product.trackStock) {
              // Preserve Owner-disabled availability/active flags; receiving stock never reactivates disabled products.
              catalogDao.upsertProducts(
                listOf(product.copy(stockQuantity = after, updatedAtEpochMs = now)),
              )
            }
            movementDao.insertIgnore(
              InventoryMovementEntity(
                movementId = "inv_${UUID.randomUUID()}",
                businessId = cleanBiz,
                productId = item.productId,
                movementType = InventoryMovementType.TRANSFER_IN,
                quantityDelta = addNow,
                quantityBefore = before,
                quantityAfter = after,
                unitLabel = item.unitLabel,
                sourceTransactionType = "STOCK_TRANSFER",
                sourceTransactionId = transferId,
                staffId = actorStaffId,
                staffName = actorName,
                reason = "Receive transfer ${transfer.transferReference}",
                idempotencyKey = "trf-in:$cleanBiz:$transferId:${item.transferItemId}:$totalReceived",
                createdAtEpochMs = now,
              ),
            )
          }
        }
        val nextStatus = if (allFullyReceived) StockTransferStatus.RECEIVED else StockTransferStatus.PARTIALLY_RECEIVED
        transferDao.transitionTransferIfMatches(
          businessId = cleanBiz,
          transferId = transferId,
          expectedStatus = transfer.status,
          newStatus = nextStatus,
          receivedByStaffId = actorStaffId,
          receivedAtEpochMs = now,
          updatedAtEpochMs = now,
        )
        val stableKeyMaterial = items
          .sortedBy { it.transferItemId }
          .joinToString("|") { item ->
            val added = receivedByItemId[item.transferItemId] ?: 0
            "${item.transferItemId}:${item.receivedQuantity + added}"
          }
        val stableDigest = java.security.MessageDigest.getInstance("SHA-256")
          .digest(stableKeyMaterial.toByteArray(Charsets.UTF_8))
          .take(12)
          .joinToString("") { "%02x".format(it) }
        db.auditAndEventDao().insertBusinessEvent(
          BusinessEventEntity(
            eventId = "evt_${UUID.randomUUID()}",
            businessId = cleanBiz,
            deviceId = deviceId.trim().ifBlank { "CASHIER-POS" },
            eventType = "STOCK_TRANSFER_RECEIVED",
            sourceTransactionId = transferId,
            idempotencyKey = "evt-trf-rx:$cleanBiz:$transferId:$stableDigest",
            schemaVersion = 1,
            payloadJson = JSONObject()
              .put("transferId", transferId)
              .put("allReceived", allFullyReceived)
              .put("status", nextStatus)
              .toString(),
            syncStatus = "PENDING",
            createdAtEpochMs = now,
          ),
        )
      }
    } catch (e: IllegalStateException) {
      return@withContext StockTransferResult.Failure(err ?: e.message ?: "Unable to receive transfer.")
    }
    if (err != null) return@withContext StockTransferResult.Failure(err!!)
    auditLogger?.record(cleanBiz, actorStaffId, actorRole, actorName, deviceId, "STOCK_TRANSFER_RECEIVE", "SUCCESS", "STOCK_TRANSFER", transferId, "allReceived=$allFullyReceived")
    val reload = transferDao.getTransfer(cleanBiz, transferId)!!
    StockTransferResult.Success(reload, transferDao.getItems(cleanBiz, transferId))
  }

  suspend fun rejectTransfer(
    businessId: String,
    transferId: String,
    reason: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val transfer = transferDao.getTransfer(cleanBiz, transferId)
      ?: return@withContext StockTransferResult.Failure("Transfer not found.")
    if (transfer.status != StockTransferStatus.DRAFT && transfer.status != StockTransferStatus.AUTHORIZED) {
      return@withContext StockTransferResult.Failure("Only DRAFT or AUTHORIZED transfers can be rejected; reverse dispatched transfers instead.")
    }
    val now = clockMs()
    val updated = transferDao.transitionTransferIfMatches(
      businessId = cleanBiz,
      transferId = transferId,
      expectedStatus = transfer.status,
      newStatus = StockTransferStatus.REJECTED,
      rejectionReason = reason.take(240),
      updatedAtEpochMs = now,
    )
    if (updated != 1) return@withContext StockTransferResult.Failure("Concurrent transfer status change.")
    auditLogger?.record(cleanBiz, actorStaffId, actorRole, actorName, deviceId, "STOCK_TRANSFER_REJECT", "SUCCESS", "STOCK_TRANSFER", transferId, reason)
    StockTransferResult.Success(transferDao.getTransfer(cleanBiz, transferId)!!, transferDao.getItems(cleanBiz, transferId))
  }

  suspend fun reverseDispatchedTransfer(
    businessId: String,
    transferId: String,
    reason: String,
    actorStaffId: String,
    actorRole: String,
    actorName: String,
    deviceId: String,
  ): StockTransferResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val transfer = transferDao.getTransfer(cleanBiz, transferId)
      ?: return@withContext StockTransferResult.Failure("Transfer not found.")
    if (transfer.status != StockTransferStatus.DISPATCHED) {
      return@withContext StockTransferResult.Failure("Only DISPATCHED transfers with zero received items can be reversed.")
    }
    val items = transferDao.getItems(cleanBiz, transferId)
    val now = clockMs()
    db.withTransaction {
      for (item in items) {
        val unreceived = (item.dispatchedQuantity - item.receivedQuantity).coerceAtLeast(0)
        if (unreceived <= 0) continue
        val product = catalogDao.getProductById(cleanBiz, item.productId)
        val before = product?.stockQuantity ?: 0
        val after = before + unreceived
        if (product != null && product.trackStock) {
          // Preserve Owner-disabled availability/active flags on transfer reversal.
          catalogDao.upsertProducts(
            listOf(product.copy(stockQuantity = after, updatedAtEpochMs = now)),
          )
        }
        movementDao.insertIgnore(
          InventoryMovementEntity(
            movementId = "inv_${UUID.randomUUID()}",
            businessId = cleanBiz,
            productId = item.productId,
            movementType = InventoryMovementType.REVERSAL_CORRECTION,
            quantityDelta = unreceived,
            quantityBefore = before,
            quantityAfter = after,
            unitLabel = item.unitLabel,
            sourceTransactionType = "STOCK_TRANSFER_REVERSAL",
            sourceTransactionId = transferId,
            staffId = actorStaffId,
            staffName = actorName,
            reason = "Reversal of transfer ${transfer.transferReference}: ${reason.take(120)}",
            idempotencyKey = "trf-rev:$cleanBiz:$transferId:${item.transferItemId}",
            createdAtEpochMs = now,
          ),
        )
      }
      transferDao.transitionTransferIfMatches(
        businessId = cleanBiz,
        transferId = transferId,
        expectedStatus = StockTransferStatus.DISPATCHED,
        newStatus = StockTransferStatus.REVERSED,
        rejectionReason = reason.take(240),
        updatedAtEpochMs = now,
      )
    }
    auditLogger?.record(cleanBiz, actorStaffId, actorRole, actorName, deviceId, "STOCK_TRANSFER_REVERSE", "SUCCESS", "STOCK_TRANSFER", transferId, reason)
    StockTransferResult.Success(transferDao.getTransfer(cleanBiz, transferId)!!, transferDao.getItems(cleanBiz, transferId))
  }
}

data class RefundLineRequest(
  val originalSaleItemId: String,
  val refundQuantity: Int,
  val restoreStock: Boolean = true,
  val refundWeightGrams: Long? = null,
)

sealed class RefundOperationResult {
  data class Success(val refund: RefundEntity, val items: List<RefundItemEntity>, val wasDuplicate: Boolean = false) : RefundOperationResult()
  data class Failure(val reason: String) : RefundOperationResult()
}

/**
 * Immutable refund & void repository.
 * NEVER edits or deletes the original `sales`, `sale_items`, or `payments` records.
 */
class RefundRepository(
  private val db: KurtJamboDatabase,
  private val saleDao: SaleDao = db.saleDao(),
  private val refundDao: RefundDao = db.refundDao(),
  private val catalogDao: CatalogDao = db.catalogDao(),
  private val movementDao: InventoryMovementDao = db.inventoryMovementDao(),
  private val syncMetaDao: SyncMetadataDao = db.syncMetadataDao(),
  private val auditLogger: SecurityAuditLogger? = null,
  private val eventRecorder: BusinessEventRecorder? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun recordRefundOrVoid(
    businessId: String,
    idempotencyKey: String,
    originalSaleId: String,
    recordType: String,
    lines: List<RefundLineRequest>,
    reason: String,
    authorizedByStaffId: String,
    authorizedByStaffName: String,
    authorizedByRole: String,
    deviceId: String,
  ): RefundOperationResult = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanKey = idempotencyKey.trim()
    if (cleanBiz.isEmpty() || cleanKey.isEmpty() || reason.isBlank()) {
      return@withContext RefundOperationResult.Failure("Refund requires businessId, idempotencyKey, and reason.")
    }
    if (authorizedByRole.uppercase(Locale.US) !in setOf("CASHIER", "OWNER", "MANAGER", "ADMIN")) {
      auditLogger?.record(cleanBiz, authorizedByStaffId, authorizedByRole, authorizedByStaffName, deviceId, "REFUND_REQUEST", "DENIED", "SALE", originalSaleId, "Unauthorized role")
      return@withContext RefundOperationResult.Failure("Only authorized Cashier/Manager roles may process refunds or voids.")
    }

    val now = clockMs()
    val refundId = "ref_${UUID.randomUUID()}"
    val refCode = "RFD-${now.toString().takeLast(6)}-${UUID.randomUUID().toString().take(4).uppercase(Locale.US)}"
    var outcome: RefundOperationResult? = null
    var auditAmountMinor = 0L
    var auditNoteSuffix = ""

    db.withTransaction {
      val existingInside = refundDao.findByIdempotencyKey(cleanBiz, cleanKey)
      if (existingInside != null) {
        outcome = RefundOperationResult.Success(
          existingInside,
          refundDao.getRefundItems(cleanBiz, existingInside.refundId),
          wasDuplicate = true,
        )
        return@withTransaction
      }

      val sale = saleDao.getSaleById(cleanBiz, originalSaleId)
      if (sale == null) {
        outcome = RefundOperationResult.Failure("Original sale not found.")
        return@withTransaction
      }
      val payment = saleDao.getPaymentsForSale(cleanBiz, originalSaleId).firstOrNull()
      if (payment == null) {
        outcome = RefundOperationResult.Failure("Original payment not found.")
        return@withTransaction
      }
      val saleItemsById = saleDao.getSaleItems(cleanBiz, originalSaleId).associateBy { it.saleItemId }

      val effectiveLines = if (recordType == RefundRecordType.FULL_REFUND || recordType == RefundRecordType.VOID) {
        if (lines.isEmpty()) {
          saleItemsById.values.map { item ->
            val alreadyQty = refundDao.getAlreadyRefundedQuantityForLine(cleanBiz, item.saleItemId)
            val remaining = (item.quantity - alreadyQty).coerceAtLeast(0)
            RefundLineRequest(item.saleItemId, remaining, restoreStock = true)
          }.filter { it.refundQuantity > 0 }
        } else lines
      } else {
        lines
      }
      if (effectiveLines.isEmpty()) {
        outcome = RefundOperationResult.Failure("Sale is already fully refunded or no valid items selected.")
        return@withTransaction
      }

      val builtItems = ArrayList<RefundItemEntity>(effectiveLines.size)
      var totalRefundMinor = 0L
      var totalTaxRefundMinor = 0L
      val weightNotes = ArrayList<String>()

      for ((idx, req) in effectiveLines.withIndex()) {
        val originalItem = saleItemsById[req.originalSaleItemId]
        if (originalItem == null) {
          outcome = RefundOperationResult.Failure("Referenced sale item not found on original sale.")
          return@withTransaction
        }
        val alreadyQty = refundDao.getAlreadyRefundedQuantityForLine(cleanBiz, originalItem.saleItemId)
        val alreadyMinor = refundDao.getAlreadyRefundedMinorForLine(cleanBiz, originalItem.saleItemId)

        val isWeightedPartial = originalItem.isWeightBased &&
          originalItem.weightGrams != null &&
          originalItem.weightGrams > 0L &&
          req.refundWeightGrams != null

        val refundMinor: Long
        val taxPortion: Long
        val recordedQty: Int
        if (isWeightedPartial) {
          val reqGrams = req.refundWeightGrams!!
          val origGrams = originalItem.weightGrams!!
          if (reqGrams <= 0L || reqGrams > origGrams) {
            outcome = RefundOperationResult.Failure("Refund weight must be between 1g and ${origGrams}g for ${originalItem.productNameSnapshot}.")
            return@withTransaction
          }
          val remainingMinor = (originalItem.finalLineTotalMinor - alreadyMinor).coerceAtLeast(0L)
          val prorated = FinancialEngine.multiplyDivideRounded(
            value = originalItem.finalLineTotalMinor,
            multiplier = reqGrams,
            divisor = origGrams,
            roundingMode = com.example.domain.finance.FinancialRoundingMode.HALF_UP,
          )
          if (prorated <= 0L || prorated > remainingMinor) {
            outcome = RefundOperationResult.Failure("Refund weight exceeds remaining refundable amount for ${originalItem.productNameSnapshot}.")
            return@withTransaction
          }
          refundMinor = prorated
          taxPortion = if (originalItem.taxAllocationMinor > 0L) {
            FinancialEngine.multiplyDivideRounded(
              value = originalItem.taxAllocationMinor,
              multiplier = reqGrams,
              divisor = origGrams,
              roundingMode = com.example.domain.finance.FinancialRoundingMode.HALF_UP,
            )
          } else 0L
          val closesLineTotal = alreadyMinor + prorated >= originalItem.finalLineTotalMinor
          recordedQty = when {
            req.refundQuantity > 0 && alreadyQty + req.refundQuantity <= originalItem.quantity ->
              req.refundQuantity
            closesLineTotal ->
              (originalItem.quantity - alreadyQty).coerceAtLeast(0)
            else -> 0
          }
          weightNotes.add("${originalItem.productNameSnapshot}:${reqGrams}g")
        } else {
          if (req.refundQuantity <= 0) {
            outcome = RefundOperationResult.Failure("Refund quantity must be positive.")
            return@withTransaction
          }
          if (alreadyQty + req.refundQuantity > originalItem.quantity) {
            outcome = RefundOperationResult.Failure("Refund quantity exceeds remaining refundable quantity for ${originalItem.productNameSnapshot}.")
            return@withTransaction
          }
          refundMinor = FinancialEngine.calculateCappedLineRefundMinor(
            finalLineTotalMinor = originalItem.finalLineTotalMinor,
            originalQuantity = originalItem.quantity,
            alreadyRefundedQuantity = alreadyQty,
            refundQuantity = req.refundQuantity,
            alreadyRefundedMinor = alreadyMinor,
          )
          taxPortion = if (originalItem.taxAllocationMinor > 0L) {
            FinancialEngine.multiplyDivideRounded(
              value = originalItem.taxAllocationMinor,
              multiplier = req.refundQuantity.toLong(),
              divisor = originalItem.quantity.toLong(),
              roundingMode = com.example.domain.finance.FinancialRoundingMode.HALF_UP,
            )
          } else 0L
          recordedQty = req.refundQuantity
        }

        totalRefundMinor = FinancialEngine.safeAdd(totalRefundMinor, refundMinor)
        totalTaxRefundMinor = FinancialEngine.safeAdd(totalTaxRefundMinor, taxPortion)
        builtItems.add(
          RefundItemEntity(
            refundItemId = "$refundId-${idx.toString().padStart(3, '0')}",
            refundId = refundId,
            businessId = cleanBiz,
            originalSaleItemId = originalItem.saleItemId,
            productId = originalItem.productId,
            productNameSnapshot = originalItem.productNameSnapshot,
            refundedQuantity = recordedQty,
            refundedAmountMinor = refundMinor,
            taxAllocationRefundMinor = taxPortion,
            restoreStock = req.restoreStock,
          ),
        )
      }

      val alreadyTotalForSale = refundDao.getTotalRefundedForSale(cleanBiz, originalSaleId)
      if (alreadyTotalForSale + totalRefundMinor > sale.grandTotalMinor) {
        outcome = RefundOperationResult.Failure("Cumulative refunds cannot exceed original sale grand total.")
        return@withTransaction
      }

      val reasonText = if (weightNotes.isEmpty()) {
        reason.trim().take(240)
      } else {
        "${reason.trim()} [${weightNotes.joinToString(",")}]".take(240)
      }
      auditAmountMinor = totalRefundMinor
      auditNoteSuffix = if (weightNotes.isEmpty()) "" else " weights=${weightNotes.joinToString(",")}"

      val refundEntity = RefundEntity(
        refundId = refundId,
        refundReference = refCode,
        businessId = cleanBiz,
        idempotencyKey = cleanKey,
        originalSaleId = originalSaleId,
        originalPaymentId = payment.paymentId,
        recordType = recordType,
        currencyCode = sale.currencyCode,
        totalRefundMinor = totalRefundMinor,
        taxRefundMinor = totalTaxRefundMinor,
        reason = reasonText,
        authorizedByStaffId = authorizedByStaffId.trim(),
        authorizedByStaffName = authorizedByStaffName.trim(),
        deviceId = deviceId.trim(),
        createdAtEpochMs = now,
      )

      refundDao.insertRefund(refundEntity)
      refundDao.insertRefundItems(builtItems)
      for (ri in builtItems) {
        if (!ri.restoreStock || ri.refundedQuantity <= 0) continue
        val product = catalogDao.getProductById(cleanBiz, ri.productId) ?: continue
        val before = product.stockQuantity ?: 0
        val after = before + ri.refundedQuantity
        if (product.trackStock) {
          // Preserve Owner-disabled availability/active flags on stock return.
          catalogDao.upsertProducts(
            listOf(product.copy(stockQuantity = after, updatedAtEpochMs = now)),
          )
        }
        movementDao.insertIgnore(
          InventoryMovementEntity(
            movementId = "inv_${UUID.randomUUID()}",
            businessId = cleanBiz,
            productId = product.id,
            movementType = InventoryMovementType.RETURN,
            quantityDelta = ri.refundedQuantity,
            quantityBefore = before,
            quantityAfter = after,
            sourceTransactionType = recordType,
            sourceTransactionId = refundId,
            staffId = authorizedByStaffId,
            staffName = authorizedByStaffName,
            reason = "Stock returned for $refCode: ${reason.take(100)}",
            idempotencyKey = "ref-inv:$cleanBiz:$refundId:${ri.refundItemId}",
            createdAtEpochMs = now,
          ),
        )
      }
      syncMetaDao.incrementDailyRefundRollup(
        businessId = cleanBiz,
        dayKey = DayKeyFormatter.formatBusinessDay(now),
        currencyCode = sale.currencyCode,
        refundMinor = totalRefundMinor,
        updatedAtEpochMs = now,
      )
      db.auditAndEventDao().insertBusinessEvent(
        BusinessEventEntity(
          eventId = "evt_${UUID.randomUUID()}",
          businessId = cleanBiz,
          deviceId = deviceId.trim().ifBlank { "CASHIER-POS" },
          eventType = recordType,
          sourceTransactionId = refundId,
          idempotencyKey = "evt-ref:$cleanBiz:$cleanKey",
          schemaVersion = 1,
          payloadJson = JSONObject()
            .put("refundId", refundId)
            .put("originalSaleId", originalSaleId)
            .put("originalPaymentId", payment.paymentId)
            .put("totalRefundMinor", totalRefundMinor)
            .put("currencyCode", sale.currencyCode)
            .toString(),
          syncStatus = "PENDING",
          createdAtEpochMs = now,
        ),
      )
      outcome = RefundOperationResult.Success(refundEntity, builtItems)
    }

    val finalOutcome = outcome ?: return@withContext RefundOperationResult.Failure("Unable to record refund.")
    if (finalOutcome is RefundOperationResult.Success && !finalOutcome.wasDuplicate) {
      auditLogger?.record(
        businessId = cleanBiz,
        actorStaffId = authorizedByStaffId,
        actorRole = authorizedByRole,
        actorName = authorizedByStaffName,
        deviceId = deviceId,
        actionType = recordType,
        outcome = "SUCCESS",
        sourceEntityType = "SALE",
        sourceEntityId = originalSaleId,
        details = "refundId=$refundId ref=$refCode amountMinor=$auditAmountMinor$auditNoteSuffix",
      )
    }
    finalOutcome
  }
}

/**
 * Deterministically rebuilds `daily_sales_rollups` from authoritative `sales` and `refunds`.
 */
class DailyRollupRebuilder(
  private val db: KurtJamboDatabase,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun rebuildForBusiness(businessId: String): Int = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val now = clockMs()
    var bucketCount = 0

    // Read sales & refunds AND replace rollups inside ONE transaction for snapshot consistency.
    db.withTransaction {
      val buckets = LinkedHashMap<Pair<String, String>, DailySalesRollupEntity>()
      val sqlite = db.openHelper.writableDatabase
      sqlite.query(
        """
        SELECT s.createdAtEpochMs, s.currencyCode, s.grandTotalMinor, s.discountAmountMinor, s.taxAmountMinor,
               COALESCE(si_agg.itemsQty, 0) AS itemsQty
        FROM sales s
        LEFT JOIN (
          SELECT saleId, SUM(quantity) AS itemsQty
          FROM sale_items
          WHERE businessId = ?
          GROUP BY saleId
        ) si_agg ON si_agg.saleId = s.saleId
        WHERE s.businessId = ? AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        """.trimIndent(),
        arrayOf(cleanBiz, cleanBiz),
      ).use { cursor ->
        while (cursor.moveToNext()) {
          val dayKey = DayKeyFormatter.formatBusinessDay(cursor.getLong(0))
          val curr = cursor.getString(1)
          val gross = cursor.getLong(2)
          val disc = cursor.getLong(3)
          val tax = cursor.getLong(4)
          val itemsQty = cursor.getLong(5)
          val key = dayKey to curr
          val prev = buckets[key]
          buckets[key] = if (prev == null) {
            DailySalesRollupEntity(
              businessId = cleanBiz,
              dayKey = dayKey,
              currencyCode = curr,
              transactionCount = 1L,
              grossSalesMinor = gross,
              discountTotalMinor = disc,
              taxTotalMinor = tax,
              netSalesMinor = gross,
              totalItemsSold = itemsQty,
              updatedAtEpochMs = now,
            )
          } else {
            prev.copy(
              transactionCount = prev.transactionCount + 1L,
              grossSalesMinor = prev.grossSalesMinor + gross,
              discountTotalMinor = prev.discountTotalMinor + disc,
              taxTotalMinor = prev.taxTotalMinor + tax,
              netSalesMinor = prev.netSalesMinor + gross,
              totalItemsSold = prev.totalItemsSold + itemsQty,
              updatedAtEpochMs = now,
            )
          }
        }
      }

      sqlite.query(
        "SELECT createdAtEpochMs, currencyCode, totalRefundMinor FROM refunds WHERE businessId = ?",
        arrayOf(cleanBiz),
      ).use { cursor ->
        while (cursor.moveToNext()) {
          val dayKey = DayKeyFormatter.formatBusinessDay(cursor.getLong(0))
          val curr = cursor.getString(1)
          val refundMinor = cursor.getLong(2)
          val key = dayKey to curr
          val prev = buckets[key]
          buckets[key] = if (prev == null) {
            DailySalesRollupEntity(
              businessId = cleanBiz,
              dayKey = dayKey,
              currencyCode = curr,
              refundCount = 1L,
              refundTotalMinor = refundMinor,
              netSalesMinor = -refundMinor,
              updatedAtEpochMs = now,
            )
          } else {
            prev.copy(
              refundCount = prev.refundCount + 1L,
              refundTotalMinor = prev.refundTotalMinor + refundMinor,
              netSalesMinor = prev.netSalesMinor - refundMinor,
              updatedAtEpochMs = now,
            )
          }
        }
      }

      val syncMetaDao = db.syncMetadataDao()
      syncMetaDao.clearRollupsForBusiness(cleanBiz)
      if (buckets.isNotEmpty()) {
        syncMetaDao.upsertRollups(buckets.values.toList())
      }
      bucketCount = buckets.size
    }
    bucketCount
  }
}

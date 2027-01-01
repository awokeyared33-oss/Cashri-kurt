package com.example.data.payment

import androidx.room.withTransaction
import com.example.data.local.AuditAndEventDao
import com.example.data.local.BusinessEventEntity
import com.example.data.local.CatalogDao
import com.example.data.local.CustomerDao
import com.example.data.local.DayKeyFormatter
import com.example.data.local.InventoryMovementDao
import com.example.data.local.InventoryMovementEntity
import com.example.data.local.InventoryMovementType
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSaleSummaryEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.SaleDao
import com.example.data.local.StorageCheckResult
import com.example.data.local.StorageGuard
import com.example.data.local.SyncMetadataDao
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartRepository
import com.example.domain.cart.SelectedOptionsCodec
import com.example.domain.finance.BreakdownValidationResult
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.CashTenderError
import com.example.domain.payment.CashTenderValidationResult
import com.example.domain.payment.CashTenderValidator
import com.example.domain.payment.FinalizedPayment
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.FinalizedSaleItem
import com.example.domain.payment.LocalTransactionReference
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentStatus
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStateTransitions
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Contract for atomic, idempotent local cash sale finalization and immutable receipt retrieval.
 */
interface SaleFinalizerRepository {
  suspend fun finalizeCashSale(request: SaleFinalizationRequest): SaleFinalizationResult
  suspend fun getFinalizedSale(businessId: String, saleId: String): FinalizedSale?
  suspend fun getReceiptForSale(businessId: String, saleId: String): ReceiptDocument?
  suspend fun getRecentSales(businessId: String, limit: Int = 50): List<LocalSaleEntity>
  suspend fun countPendingOutbox(businessId: String): Int
}

/**
 * Room-backed implementation guaranteeing:
 * - Fail-closed validation of cashier session, expiry, business isolation, cart validity,
 *   authoritative tax configuration, payment method availability, and integer cash tender.
 * - Single SQLite transaction persisting `sales`, `sale_items`, `payments`, `local_sale_records`,
 *   `sync_outbox`, and clearing active `cart_items`/`cart_headers`.
 * - Strict idempotency via both mutex serialization and unique DB `idempotencyKey`.
 * - Cart is NEVER cleared if persistence fails.
 * - Debug preview sales are flagged `BLOCKED_DEBUG_PREVIEW` so they cannot sync to Owner.
 */
class RoomSaleRepository(
  private val saleDao: SaleDao,
  private val cartRepository: CartRepository,
  private val isDebugBuild: Boolean = false,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val referenceGenerator: (Long) -> String = { LocalTransactionReference.generate(it) },
  private val storageGuard: StorageGuard? = null,
  private val storageDir: java.io.File? = null,
  private val catalogDao: CatalogDao? = null,
  private val inventoryMovementDao: InventoryMovementDao? = null,
  private val auditAndEventDao: AuditAndEventDao? = null,
  private val syncMetadataDao: SyncMetadataDao? = null,
  private val customerDao: CustomerDao? = null,
  private val database: KurtJamboDatabase? = null,
) : SaleFinalizerRepository {

  private class AtomicStockShortageException(message: String) : RuntimeException(message)

  private val finalizationMutex = Mutex()

  override suspend fun finalizeCashSale(request: SaleFinalizationRequest): SaleFinalizationResult =
    finalizationMutex.withLock {
      val now = clockMs()

      if (request.idempotencyKey.isBlank()) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.IDEMPOTENCY_CONFLICT,
          "Missing transaction idempotency key.",
        )
      }

      // Check idempotency BEFORE rejecting empty cart, so retries after a committed sale return cleanly.
      val existingSaleEntity = try {
        withContext(ioDispatcher) {
          saleDao.findSaleByIdempotencyKey(request.idempotencyKey)
        }
      } catch (e: Exception) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.PERSISTENCE_FAILED,
          e.message ?: "Unable to verify transaction status.",
        )
      }
      if (existingSaleEntity != null) {
        if (existingSaleEntity.businessId != request.activeBusinessId.trim()) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.BUSINESS_MISMATCH,
            "Transaction key belongs to a different business.",
          )
        }
        val existing = loadFinalizedSaleInternal(existingSaleEntity.businessId, existingSaleEntity.saleId)
        if (existing != null) {
          return@withLock SaleFinalizationResult.Success(
            sale = existing,
            receipt = ReceiptDocument.fromFinalizedSale(existing),
            wasDuplicate = true,
          )
        }
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.IDEMPOTENCY_CONFLICT,
          "This sale was already recorded.",
        )
      }

      // 1. Validate cashier session & expiry
      val session = request.activeSession
        ?: return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.INVALID_SESSION,
          "Sign in with a valid cashier session before completing a sale.",
        )
      if (session.sessionId.isBlank() || session.cashierId.isBlank()) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.INVALID_SESSION,
          "Active cashier session is invalid.",
        )
      }
      if (session.expiresAtEpochMs != null && now >= session.expiresAtEpochMs) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.EXPIRED_SESSION,
          "Your cashier session has expired. Please sign in again.",
        )
      }
      if (session.isDevelopmentSession && !isDebugBuild) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.INVALID_SESSION,
          "Development preview sessions cannot finalize sales in production builds.",
        )
      }
      if (session.isWaiterSession) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.INVALID_SESSION,
          "Waiter accounts cannot approve or process payments. Submit collected payments to Cashier.",
        )
      }

      // 2. Strict business isolation
      val businessId = request.activeBusinessId.trim()
      if (businessId.isBlank()) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.BUSINESS_MISMATCH,
          "No active business is bound to this session.",
        )
      }
      if (!session.isDevelopmentSession && session.businessId != businessId) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.BUSINESS_MISMATCH,
          "Active session does not match the cart business.",
        )
      }

      // 3. Payment method enforcement (Batch 5 supports CASH only)
      if (request.paymentMethod != PaymentMethod.CASH) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.PAYMENT_METHOD_UNAVAILABLE,
          request.paymentMethod.unavailableReason
            ?: "${request.paymentMethod.displayLabel} is not available yet.",
        )
      }

      // 4. Validate cart lines
      if (request.cartItems.isEmpty()) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.EMPTY_CART,
          "Cannot finalize an empty cart.",
        )
      }
      for (item in request.cartItems) {
        if (item.businessId != businessId) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.BUSINESS_MISMATCH,
            "Cart contains an item belonging to a different business.",
          )
        }
        if (item.quantity <= 0 || item.quantity > FinancialEngine.MAX_LINE_QUANTITY) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.INVALID_CART_ITEM,
            "Invalid quantity for ${item.productName}.",
          )
        }
        if (!item.isAvailableInCatalog || item.isOutOfStock) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.INVALID_CART_ITEM,
            "${item.productName} is currently unavailable. Remove it before checkout.",
          )
        }
        if (item.isStockExceeded) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.INVALID_CART_ITEM,
            "Quantity for ${item.productName} exceeds available stock.",
          )
        }
        if (item.capturedUnitPriceMinor < 0L || item.currencyCode != request.currencyConfig.code) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.INVALID_CART_ITEM,
            "Invalid price or currency for ${item.productName}.",
          )
        }
      }

      // 5. Authoritative recalculation through FinancialEngine (sole source of truth)
      val calcResult = FinancialEngine.calculateOrder(
        lines = request.cartItems.map { it.toFinancialLineInput() },
        currencyConfig = request.currencyConfig,
        discount = request.discountSpec,
        taxConfiguration = request.taxConfiguration,
        defaultRoundingMode = request.roundingMode,
      )
      val breakdown = when (calcResult) {
        is FinancialCalculationResult.Failure -> {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.FINANCIAL_CALCULATION_ERROR,
            calcResult.message,
          )
        }
        is FinancialCalculationResult.Success -> calcResult.breakdown
      }

      if (!breakdown.isConfigurationComplete) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE,
          "Authoritative tax and rounding rules must be configured before finalizing sales.",
        )
      }

      if (request.expectedBreakdown != null) {
        val mismatch = FinancialEngine.validateExpectedBreakdown(
          expected = request.expectedBreakdown,
          actual = breakdown,
        )
        if (mismatch is BreakdownValidationResult.Mismatch) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.FINANCIAL_CALCULATION_ERROR,
            "${mismatch.message} Please review and try again.",
          )
        }
      }

      // 6. Strict integer cash tender validation
      val tenderCheck = CashTenderValidator.validateMinor(
        receivedMinor = request.cashReceivedMinor,
        amountDueMinor = breakdown.grandTotalMinor,
      )
      val validTender = when (tenderCheck) {
        is CashTenderValidationResult.Valid -> tenderCheck
        is CashTenderValidationResult.Invalid -> {
          val reason = when (tenderCheck.error) {
            CashTenderError.INSUFFICIENT -> SaleFinalizationFailureReason.INSUFFICIENT_TENDER
            else -> SaleFinalizationFailureReason.INVALID_TENDER
          }
          return@withLock SaleFinalizationResult.Failure(reason, tenderCheck.message)
        }
      }

      // 7. Build immutable sale, item, payment, summary, and sync outbox snapshots
      val targetSaleStatus = if (session.isDevelopmentSession) {
        SaleStatus.COMPLETED_LOCAL
      } else {
        SaleStatus.PENDING_OWNER_SYNC
      }
      val targetSyncStatus = if (session.isDevelopmentSession) {
        SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW
      } else {
        SyncOutboxStatus.PENDING
      }
      check(SaleStateTransitions.canTransition(SaleStatus.FINALIZING, targetSaleStatus)) {
        "Invalid sale state transition to $targetSaleStatus"
      }

      val saleId = UUID.randomUUID().toString()
      val localRef = referenceGenerator(now)
      val paymentId = UUID.randomUUID().toString()
      val paymentRef = "$localRef-PAY1"

      val taxConfig = breakdown.taxConfiguration
      val (taxMode, taxRateBps, taxLabel) = when (taxConfig) {
        is TaxConfiguration.Configured -> Triple(taxConfig.mode, taxConfig.rateBasisPoints, taxConfig.label)
        TaxConfiguration.ZeroTax -> Triple(null, 0, "Tax")
        TaxConfiguration.Unconfigured -> error("Unreachable: checked isConfigurationComplete")
      }
      val discountLabel = when (val disc = breakdown.discountSpec) {
        is DiscountSpec.FixedMinor -> disc.label ?: "Discount"
        is DiscountSpec.PercentageBps -> disc.label ?: "Discount"
        DiscountSpec.None -> null
      }

      val saleEntity = LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = request.idempotencyKey,
        localReference = localRef,
        businessId = businessId,
        cashierId = session.cashierId,
        cashierDisplayName = session.displayName,
        sessionSource = session.source.name,
        createdAtEpochMs = now,
        currencyCode = breakdown.currencyConfig.code,
        currencyFractionDigits = breakdown.currencyConfig.fractionDigits,
        subtotalMinor = breakdown.subtotalMinor,
        discountAmountMinor = breakdown.discountAmountMinor,
        discountLabel = discountLabel,
        taxableBaseMinor = breakdown.taxableBaseMinor,
        taxAmountMinor = breakdown.taxAmountMinor ?: 0L,
        taxMode = taxMode?.name,
        taxRateBasisPoints = taxRateBps,
        taxLabel = taxLabel,
        grandTotalMinor = breakdown.grandTotalMinor,
        roundingMode = breakdown.roundingModeUsed.name,
        saleStatus = targetSaleStatus.name,
        syncStatus = targetSyncStatus.name,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = now,
        shiftId = request.shiftId,
        customerId = request.customerId,
        localReferenceLower = localRef.lowercase(Locale.US),
      )

      val itemEntities = withContext(ioDispatcher) {
        request.cartItems.mapIndexed { index, cartItem ->
          val lineBreakdown = breakdown.lineBreakdowns[index]
          val costSnapshot = catalogDao?.getProductById(businessId, cartItem.productId)?.costPriceMinor
          LocalSaleItemEntity(
            saleItemId = "$saleId-${index.toString().padStart(3, '0')}",
            saleId = saleId,
            businessId = businessId,
            productId = cartItem.productId,
            productNameSnapshot = cartItem.productName,
            productCodeSnapshot = null,
            categoryNameSnapshot = cartItem.categoryName,
            configurationSummary = cartItem.configurationSummary,
            encodedSelectedOptions = SelectedOptionsCodec.encode(cartItem.selectedOptions),
            quantity = cartItem.quantity,
            unitPriceSnapshotMinor = cartItem.capturedUnitPriceMinor,
            lineSubtotalMinor = lineBreakdown.lineSubtotalMinor,
            discountAllocationMinor = lineBreakdown.discountAllocationMinor,
            taxAllocationMinor = lineBreakdown.taxAllocationMinor,
            finalLineTotalMinor = lineBreakdown.finalLineTotalMinor,
            isTaxable = cartItem.isTaxable,
            costPriceSnapshotMinor = costSnapshot,
            isWeightBased = cartItem.isWeightBased,
            weightGrams = cartItem.weightGrams,
            weightLabel = cartItem.weightLabel,
          )
        }
      }

      val paymentEntity = LocalPaymentEntity(
        paymentId = paymentId,
        saleId = saleId,
        businessId = businessId,
        method = PaymentMethod.CASH.code,
        amountDueMinor = validTender.amountDueMinor,
        amountReceivedMinor = validTender.amountReceivedMinor,
        changeDueMinor = validTender.changeDueMinor,
        currencyCode = breakdown.currencyConfig.code,
        paymentStatus = PaymentStatus.COMPLETED_LOCAL.name,
        localPaymentReference = paymentRef,
        providerReference = null,
        createdAtEpochMs = now,
      )

      val summaryEntity = LocalSaleSummaryEntity(
        saleId = saleId,
        businessId = businessId,
        totalAmountMinor = breakdown.grandTotalMinor,
        currencyCode = breakdown.currencyConfig.code,
        completedAtEpochMs = now,
      )

      val outboxEntity = LocalSyncOutboxEntity(
        outboxId = UUID.randomUUID().toString(),
        businessId = businessId,
        entityType = "SALE",
        entityId = saleId,
        idempotencyKey = request.idempotencyKey,
        operationType = "CREATE_SALE",
        payloadSummary = "ref=$localRef|items=${itemEntities.size}|total=${breakdown.grandTotalMinor}|currency=${breakdown.currencyConfig.code}",
        status = targetSyncStatus.name,
        attemptCount = 0,
        createdAtEpochMs = now,
        updatedAtEpochMs = now,
      )

      // 7b. Pre-flight storage check before committing sale atomically (never deletes existing sales)
      val activeStorageGuard = storageGuard
      val activeStorageDir = storageDir
      if (activeStorageGuard != null && activeStorageDir != null) {
        val spaceCheck = activeStorageGuard.checkForSaleWrite(activeStorageDir)
        if (spaceCheck is StorageCheckResult.Insufficient) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.PERSISTENCE_FAILED,
            spaceCheck.userMessage,
          )
        }
      }

      // 8. Commit sale, items, payment, summary, outbox, stock deduction, inventory ledger,
      // customer spend, daily rollup (Africa/Addis_Ababa), business event, and cart clear
      // ATOMICALLY inside ONE Room transaction (zero silent runCatching on critical writes).
      val inserted = try {
        val gateResult = com.example.data.local.DatabaseRecoveryGate.runWithCheckoutAccess {
          withContext(ioDispatcher) {
            val commitBlock: suspend () -> Boolean = {
              val didInsert = saleDao.finalizeSaleAtomically(
                sale = saleEntity,
                items = itemEntities,
                payment = paymentEntity,
                saleSummary = summaryEntity,
                outboxEntry = outboxEntity,
                clearCart = request.clearCartOnSuccess,
              )
              if (didInsert) {
                val activeCatalogDao = catalogDao ?: database?.catalogDao()
                val activeMovementDao = inventoryMovementDao ?: database?.inventoryMovementDao()
                val activeSyncMetaDao = syncMetadataDao ?: database?.syncMetadataDao()
                val activeCustomerDao = customerDao ?: database?.customerDao()
                val activeAuditEventDao = auditAndEventDao ?: database?.auditAndEventDao()

                if (request.deductTrackedInventory && activeCatalogDao != null && !session.isDevelopmentSession) {
                  for (item in itemEntities) {
                    val prod = activeCatalogDao.getProductById(businessId, item.productId) ?: continue
                    if (prod.trackStock && prod.stockQuantity != null) {
                      val dec = activeCatalogDao.decrementStockIfTracked(businessId, prod.id, item.quantity, now)
                      if (dec != 1) {
                        throw AtomicStockShortageException(
                          "Insufficient stock for ${item.productNameSnapshot}. Sale was not completed.",
                        )
                      }
                      activeMovementDao?.insertIgnore(
                        InventoryMovementEntity(
                          movementId = "inv_${UUID.randomUUID()}",
                          businessId = businessId,
                          productId = prod.id,
                          movementType = if (request.sourceType == "QR_ORDER_SETTLEMENT") {
                            InventoryMovementType.QR_ORDER_SETTLEMENT
                          } else {
                            InventoryMovementType.POS_SALE
                          },
                          quantityDelta = -item.quantity,
                          quantityBefore = prod.stockQuantity,
                          quantityAfter = prod.stockQuantity - item.quantity,
                          sourceTransactionType = request.sourceType,
                          sourceTransactionId = saleId,
                          staffId = session.cashierId,
                          staffName = session.displayName,
                          reason = "Sale $localRef",
                          idempotencyKey = "sale-inv:$businessId:${item.saleItemId}",
                          createdAtEpochMs = now,
                        ),
                      )
                    }
                  }
                }
                if (!session.isDevelopmentSession) {
                  activeSyncMetaDao?.incrementDailySaleRollup(
                    businessId = businessId,
                    dayKey = DayKeyFormatter.formatBusinessDay(now),
                    currencyCode = breakdown.currencyConfig.code,
                    grossMinor = breakdown.grandTotalMinor,
                    discountMinor = breakdown.discountAmountMinor,
                    taxMinor = breakdown.taxAmountMinor ?: 0L,
                    itemsSold = itemEntities.sumOf { it.quantity.toLong() },
                    updatedAtEpochMs = now,
                  )
                  if (request.customerId != null && activeCustomerDao != null) {
                    activeCustomerDao.recordVisitAndSpend(
                      businessId = businessId,
                      customerId = request.customerId,
                      spentDeltaMinor = breakdown.grandTotalMinor,
                      visitDelta = 1,
                      visitAtEpochMs = now,
                      updatedAtEpochMs = now,
                    )
                  }
                }
                activeAuditEventDao?.insertBusinessEvent(
                  BusinessEventEntity(
                    eventId = "evt_${UUID.randomUUID()}",
                    businessId = businessId,
                    deviceId = request.deviceId,
                    eventType = "SALE_COMPLETED",
                    sourceTransactionId = saleId,
                    idempotencyKey = "evt-sale:$businessId:${request.idempotencyKey}",
                    schemaVersion = 1,
                    payloadJson = JSONObject()
                      .put("saleId", saleId)
                      .put("localReference", localRef)
                      .put("grandTotalMinor", breakdown.grandTotalMinor)
                      .put("currencyCode", breakdown.currencyConfig.code)
                      .put("itemCount", itemEntities.size)
                      .put("sourceType", request.sourceType)
                      .toString(),
                    syncStatus = if (session.isDevelopmentSession) "BLOCKED_DEBUG_PREVIEW" else "PENDING",
                    createdAtEpochMs = now,
                  ),
                )
              }
              didInsert
            }
            if (database != null) {
              database.withTransaction { commitBlock() }
            } else {
              commitBlock()
            }
          }
        }
        if (gateResult == null) {
          return@withLock SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.PERSISTENCE_FAILED,
            "Database maintenance or recovery is in progress. Your cart was kept safely; please retry.",
          )
        }
        gateResult
      } catch (e: AtomicStockShortageException) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.INVALID_CART_ITEM,
          e.message ?: "Insufficient stock to complete this sale. Your cart was kept safely.",
        )
      } catch (e: Exception) {
        return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.PERSISTENCE_FAILED,
          StorageGuard.toOfflineErrorMessage(
            e,
            "Unable to save finalized sale. Your cart was kept safely.",
          ),
        )
      }
      if (inserted) {
        com.example.data.cache.CacheHygieneManager.shared.onSaleFinalizedOrSynced()
      }

      if (!inserted) {
        // Race-condition duplicate detected inside SQLite transaction
        val existingAfterRace = withContext(ioDispatcher) {
          saleDao.findSaleByIdempotencyKey(request.idempotencyKey)
        }
        val domainExisting = existingAfterRace?.let {
          loadFinalizedSaleInternal(it.businessId, it.saleId)
        }
        return@withLock if (domainExisting != null) {
          SaleFinalizationResult.Success(
            sale = domainExisting,
            receipt = ReceiptDocument.fromFinalizedSale(domainExisting),
            wasDuplicate = true,
          )
        } else {
          SaleFinalizationResult.Failure(
            SaleFinalizationFailureReason.IDEMPOTENCY_CONFLICT,
            "Duplicate transaction detected.",
          )
        }
      }

      // 9. Sync in-memory cart state ONLY after SQLite transaction committed successfully
      if (request.clearCartOnSuccess) {
        cartRepository.refreshFromDatabase()
      }

      val finalizedDomain = toDomain(saleEntity, itemEntities, paymentEntity)
        ?: return@withLock SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.PERSISTENCE_FAILED,
          "Persisted payment method is unrecognized.",
        )
      SaleFinalizationResult.Success(
        sale = finalizedDomain,
        receipt = ReceiptDocument.fromFinalizedSale(finalizedDomain),
        wasDuplicate = false,
      )
    }

  override suspend fun getFinalizedSale(businessId: String, saleId: String): FinalizedSale? =
    withContext(ioDispatcher) {
      if (businessId.isBlank() || saleId.isBlank()) return@withContext null
      loadFinalizedSaleInternal(businessId.trim(), saleId.trim())
    }

  override suspend fun getReceiptForSale(businessId: String, saleId: String): ReceiptDocument? =
    getFinalizedSale(businessId, saleId)?.let { ReceiptDocument.fromFinalizedSale(it) }

  override suspend fun getRecentSales(businessId: String, limit: Int): List<LocalSaleEntity> =
    withContext(ioDispatcher) {
      if (businessId.isBlank()) return@withContext emptyList()
      saleDao.getRecentSales(businessId.trim(), limit.coerceIn(1, 200))
    }

  override suspend fun countPendingOutbox(businessId: String): Int =
    withContext(ioDispatcher) {
      if (businessId.isBlank()) return@withContext 0
      saleDao.countPendingOutbox(businessId.trim())
    }

  private suspend fun loadFinalizedSaleInternal(businessId: String, saleId: String): FinalizedSale? {
    val sale = saleDao.getSaleById(businessId, saleId) ?: return null
    val items = saleDao.getSaleItems(businessId, saleId)
    val payment = saleDao.getPaymentsForSale(businessId, saleId).firstOrNull() ?: return null
    return toDomain(sale, items, payment)
  }

  private fun toDomain(
    sale: LocalSaleEntity,
    items: List<LocalSaleItemEntity>,
    payment: LocalPaymentEntity,
  ): FinalizedSale? {
    val paymentMethod = PaymentMethod.fromCodeOrNull(payment.method) ?: return null
    val sessionSource = SessionSource.entries.firstOrNull { it.name == sale.sessionSource } ?: return null
    val taxMode = sale.taxMode?.let { raw ->
      TaxMode.entries.firstOrNull { it.name == raw } ?: return null
    }
    val roundingMode = FinancialRoundingMode.entries.firstOrNull { it.name == sale.roundingMode } ?: return null
    val saleStatus = SaleStatus.entries.firstOrNull { it.name == sale.saleStatus } ?: return null
    val syncStatus = SyncOutboxStatus.entries.firstOrNull { it.name == sale.syncStatus } ?: return null
    val paymentStatus = PaymentStatus.entries.firstOrNull { it.name == payment.paymentStatus } ?: return null
    val currency = CurrencyConfig(
      code = sale.currencyCode,
      fractionDigits = sale.currencyFractionDigits,
    )
    return FinalizedSale(
      saleId = sale.saleId,
      idempotencyKey = sale.idempotencyKey,
      localReference = sale.localReference,
      businessId = sale.businessId,
      cashierId = sale.cashierId,
      cashierDisplayName = sale.cashierDisplayName,
      sessionSource = sessionSource,
      createdAtEpochMs = sale.createdAtEpochMs,
      currencyConfig = currency,
      subtotalMinor = sale.subtotalMinor,
      discountAmountMinor = sale.discountAmountMinor,
      discountLabel = sale.discountLabel,
      taxableBaseMinor = sale.taxableBaseMinor,
      taxAmountMinor = sale.taxAmountMinor,
      taxMode = taxMode,
      taxRateBasisPoints = sale.taxRateBasisPoints,
      taxLabel = sale.taxLabel,
      grandTotalMinor = sale.grandTotalMinor,
      roundingMode = roundingMode,
      saleStatus = saleStatus,
      syncStatus = syncStatus,
      isProvisionalReference = sale.isProvisionalReference,
      receiptCreatedAtEpochMs = sale.receiptCreatedAtEpochMs,
      shiftId = sale.shiftId,
      customerId = sale.customerId,
      items = items.map { item ->
        FinalizedSaleItem(
          saleItemId = item.saleItemId,
          saleId = item.saleId,
          businessId = item.businessId,
          productId = item.productId,
          productNameSnapshot = item.productNameSnapshot,
          productCodeSnapshot = item.productCodeSnapshot,
          categoryNameSnapshot = item.categoryNameSnapshot,
          configurationSummary = item.configurationSummary,
          encodedSelectedOptions = item.encodedSelectedOptions,
          quantity = item.quantity,
          unitPriceSnapshotMinor = item.unitPriceSnapshotMinor,
          lineSubtotalMinor = item.lineSubtotalMinor,
          discountAllocationMinor = item.discountAllocationMinor,
          taxAllocationMinor = item.taxAllocationMinor,
          finalLineTotalMinor = item.finalLineTotalMinor,
          isTaxable = item.isTaxable,
          isWeightBased = item.isWeightBased,
          weightGrams = item.weightGrams,
          weightLabel = item.weightLabel,
          costPriceSnapshotMinor = item.costPriceSnapshotMinor,
        )
      },
      payment = FinalizedPayment(
        paymentId = payment.paymentId,
        saleId = payment.saleId,
        businessId = payment.businessId,
        method = paymentMethod,
        amountDueMinor = payment.amountDueMinor,
        amountReceivedMinor = payment.amountReceivedMinor,
        changeDueMinor = payment.changeDueMinor,
        currencyCode = payment.currencyCode,
        paymentStatus = paymentStatus,
        localPaymentReference = payment.localPaymentReference,
        providerReference = payment.providerReference,
        createdAtEpochMs = payment.createdAtEpochMs,
      ),
    )
  }
}

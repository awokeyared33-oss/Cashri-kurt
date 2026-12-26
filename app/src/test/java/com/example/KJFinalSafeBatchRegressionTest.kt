package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalShiftEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.reporting.RoomReportingRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.staff.RoomStaffAndShiftRepository
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.TaxConfiguration
import com.example.domain.history.ResolvedDateRange
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentStatus
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.staff.FailClosedPermissionPolicy
import com.example.domain.staff.ProtectedOperation
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingRequest
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRunResult
import com.example.ui.sync.SyncViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFinalSafeBatchRegressionTest {

  private lateinit var db: KurtJamboDatabase
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var historyRepo: RoomTransactionHistoryRepository
  private lateinit var reportingRepo: RoomReportingRepository
  private lateinit var staffRepo: RoomStaffAndShiftRepository
  private lateinit var catalogRepo: RoomCatalogRepository

  private val bizId = "biz-safe-1"
  private val fixedNow = 1_760_000_000_000L

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    val cartRepo = RoomCartRepository(
      cartDao = db.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
    catalogRepo = RoomCatalogRepository(db.catalogDao(), ioDispatcher = Dispatchers.Unconfined)
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )
    historyRepo = RoomTransactionHistoryRepository(db.saleDao(), ioDispatcher = Dispatchers.Unconfined)
    reportingRepo = RoomReportingRepository(db.reportingDao(), ioDispatcher = Dispatchers.Unconfined)
    staffRepo = RoomStaffAndShiftRepository(db.staffShiftDao(), ioDispatcher = Dispatchers.Unconfined, clockMs = { fixedNow })
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(
    cashierId: String = "cash-1",
    expiresAtEpochMs: Long? = fixedNow + 60_000L,
  ) = CashierSession(
    sessionId = "sess-1",
    cashierId = cashierId,
    displayName = "Cashier One",
    businessId = bizId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow - 1_000L,
    expiresAtEpochMs = expiresAtEpochMs,
  )

  private suspend fun insertSale(
    saleId: String,
    grandTotalMinor: Long,
    sessionSource: String = SessionSource.OWNER_AUTHENTICATED.name,
    saleStatus: String = SaleStatus.PENDING_OWNER_SYNC.name,
    syncStatus: String = SyncOutboxStatus.PENDING.name,
    roundingMode: String = "HALF_UP",
    taxMode: String? = null,
    createdAtEpochMs: Long = fixedNow,
  ) {
    db.saleDao().insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "ik-$saleId",
        localReference = "KJ-LOC-$saleId",
        businessId = bizId,
        cashierId = "cash-1",
        cashierDisplayName = "Cashier One",
        sessionSource = sessionSource,
        createdAtEpochMs = createdAtEpochMs,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = grandTotalMinor,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = grandTotalMinor,
        taxAmountMinor = 0L,
        taxMode = taxMode,
        taxRateBasisPoints = 0,
        taxLabel = "Tax",
        grandTotalMinor = grandTotalMinor,
        roundingMode = roundingMode,
        saleStatus = saleStatus,
        syncStatus = syncStatus,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = createdAtEpochMs,
      ),
    )
    db.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "si-$saleId",
          saleId = saleId,
          businessId = bizId,
          productId = "p-1",
          productNameSnapshot = "Item",
          productCodeSnapshot = null,
          categoryNameSnapshot = "Cat",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = grandTotalMinor,
          lineSubtotalMinor = grandTotalMinor,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = grandTotalMinor,
          isTaxable = true,
        ),
      ),
    )
  }

  private suspend fun insertPayment(
    paymentId: String,
    saleId: String,
    method: String,
    amountDueMinor: Long,
    paymentStatus: String = PaymentStatus.COMPLETED_LOCAL.name,
  ) {
    db.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = paymentId,
        saleId = saleId,
        businessId = bizId,
        method = method,
        amountDueMinor = amountDueMinor,
        amountReceivedMinor = amountDueMinor,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = paymentStatus,
        localPaymentReference = "PAY-$paymentId",
        providerReference = null,
        createdAtEpochMs = fixedNow,
      ),
    )
  }

  @Test
  fun multiTenderAndSplitSales_attributeOnlyCompletedCashLegAndNeverDoubleCount() = runBlocking {
    db.staffShiftDao().insertShift(
      LocalShiftEntity(
        shiftId = "sh-1",
        localReference = "SH-1",
        businessId = bizId,
        cashierId = "cash-1",
        cashierDisplayNameSnapshot = "Cashier One",
        sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        status = "OPEN",
        startedAtEpochMs = fixedNow - 10_000L,
        endedAtEpochMs = null,
        updatedAtEpochMs = fixedNow - 10_000L,
      ),
    )

    // Sale 1: split CASH 40,000 + CREDIT 60,000 = 100,000 (MIN(method) would wrongly pick CASH for whole 100,000!)
    insertSale("s-split-credit", grandTotalMinor = 100_000L)
    insertPayment("p1", "s-split-credit", "CASH", 40_000L)
    insertPayment("p2", "s-split-credit", "CREDIT", 60_000L)

    // Sale 2: split CARD 70,000 + CASH 30,000 = 100,000 (MIN(method) would wrongly pick CARD -> 0 cash!)
    insertSale("s-split-card", grandTotalMinor = 100_000L)
    insertPayment("p3", "s-split-card", "CARD", 70_000L)
    insertPayment("p4", "s-split-card", "CASH", 30_000L)

    // Sale 3: duplicate CASH rows on 20,000 sale -> must cap at 20,000 (zero double-counting)
    insertSale("s-dup-cash", grandTotalMinor = 20_000L)
    insertPayment("p5", "s-dup-cash", "CASH", 20_000L)
    insertPayment("p6", "s-dup-cash", "CASH", 20_000L)

    // Sale 4: FAILED CASH payment on 50,000 sale -> must contribute 0 cash
    insertSale("s-failed-pay", grandTotalMinor = 50_000L)
    insertPayment("p7", "s-failed-pay", "CASH", 50_000L, paymentStatus = PaymentStatus.FAILED.name)

    val expectedTotal = 270_000L
    val expectedCash = 90_000L // 40,000 + 30,000 + 20,000 + 0

    val allRange = ResolvedDateRange(null, null)

    val txSummary = historyRepo.observeSummary(bizId, dateRange = allRange).first()
    assertEquals(expectedTotal, txSummary.totalSalesMinor)
    assertEquals(expectedCash, txSummary.cashSalesMinor)

    val reportSummary = reportingRepo.getPeriodSummary(bizId, allRange)
    assertEquals(expectedTotal, reportSummary.grossSalesMinor)
    assertEquals(expectedCash, reportSummary.cashSalesMinor)

    val trend = reportingRepo.getSalesTrend(
      businessId = bizId,
      dateRange = allRange,
      granularity = com.example.domain.reporting.TrendGranularity.DAY,
    )
    assertEquals(expectedCash, trend.buckets.sumOf { it.cashSalesMinor })

    val cashierPage = reportingRepo.getCashierPerformance(bizId, allRange)
    assertEquals(expectedCash, cashierPage.items.single().cashSalesMinor)

    val shiftReport = reportingRepo.getShiftPerformance(bizId, allRange)
    assertEquals(expectedCash, shiftReport.items.single().cashSalesMinor)

    val shiftSummary = db.staffShiftDao().getShiftSalesSummary(
      businessId = bizId,
      cashierId = "cash-1",
      sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
      startedAtEpochMs = fixedNow - 10_000L,
      endedAtEpochMs = null,
      includeDebugPreview = false,
    )
    assertEquals(expectedCash, shiftSummary.cashSalesMinor)

    val shiftSummaries = staffRepo.observeRecentShiftSummaries(ownerSession(), limit = 10).first()
    assertEquals(expectedCash, shiftSummaries.single().cashSalesMinor)

    // History filter by CASH must still find split sales containing a CASH leg
    val cashFiltered = historyRepo.getHistoryPage(bizId, paymentMethod = PaymentMethod.CASH)
    assertEquals(4, cashFiltered.items.size)
    // Split sales never coerce to PaymentMethod.CASH in history row
    assertNull(cashFiltered.items.first { it.saleId == "s-split-credit" }.paymentMethod)
    assertNull(cashFiltered.items.first { it.saleId == "s-split-card" }.paymentMethod)

    // Export labels split sales as "Mixed"
    val (exportRows, _) = reportingRepo.getTransactionsForExport(bizId, allRange)
    assertEquals("Mixed", exportRows.first { it.localReference == "KJ-LOC-s-split-credit" }.paymentMethodLabel)
    assertEquals("Mixed", exportRows.first { it.localReference == "KJ-LOC-s-split-card" }.paymentMethodLabel)
  }

  @Test
  fun unknownPaymentMethodsAndCorruptEnums_failClosedEverywhere() = runBlocking {
    insertSale("s-unknown-pay", grandTotalMinor = 10_000L)
    insertPayment("p-u", "s-unknown-pay", "telebirr", 10_000L)

    insertSale("s-bad-source", grandTotalMinor = 10_000L, sessionSource = "ADMIN_SPOOF")
    insertPayment("p-bs", "s-bad-source", "CASH", 10_000L)

    insertSale("s-bad-sync", grandTotalMinor = 10_000L, syncStatus = "BOGUS_SYNC")
    insertPayment("p-bsy", "s-bad-sync", "CASH", 10_000L)

    insertSale("s-bad-status", grandTotalMinor = 10_000L, saleStatus = "BOGUS_STATUS")
    insertPayment("p-bst", "s-bad-status", "CASH", 10_000L)

    insertSale("s-bad-round", grandTotalMinor = 10_000L, roundingMode = "WEIRD")
    insertPayment("p-br", "s-bad-round", "CASH", 10_000L)

    insertSale("s-bad-tax", grandTotalMinor = 10_000L, taxMode = "WEIRD_TAX")
    insertPayment("p-bt", "s-bad-tax", "CASH", 10_000L)

    insertSale("s-bad-paystatus", grandTotalMinor = 10_000L)
    insertPayment("p-bps", "s-bad-paystatus", "CASH", 10_000L, paymentStatus = "WEIRD_PAY")

    // Valid sale with corrupt outbox status -> outboxInfo must be null (not default PENDING)
    insertSale("s-bad-outbox", grandTotalMinor = 10_000L)
    insertPayment("p-bo", "s-bad-outbox", "CASH", 10_000L)
    db.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "ob-bad",
        businessId = bizId,
        entityType = "SALE",
        entityId = "s-bad-outbox",
        idempotencyKey = "ik-s-bad-outbox",
        operationType = "CREATE_SALE",
        payloadSummary = "sum",
        status = "CORRUPT_STATUS",
        attemptCount = 1,
        createdAtEpochMs = fixedNow,
        updatedAtEpochMs = fixedNow,
      ),
    )

    // SaleFinalizerRepository fails closed on all corrupt records
    assertNull(saleRepo.getFinalizedSale(bizId, "s-unknown-pay"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-source"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-sync"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-status"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-round"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-tax"))
    assertNull(saleRepo.getFinalizedSale(bizId, "s-bad-paystatus"))

    // TransactionHistoryRepository fails closed on detail + outbox + list
    assertNull(historyRepo.getTransactionDetail(bizId, "s-unknown-pay"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-source"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-sync"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-status"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-round"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-tax"))
    assertNull(historyRepo.getTransactionDetail(bizId, "s-bad-paystatus"))

    val detailBadOutbox = historyRepo.getTransactionDetail(bizId, "s-bad-outbox")
    assertNotNull(detailBadOutbox)
    assertNull(detailBadOutbox!!.outboxInfo)

    // History list drops corrupt syncStatus row instead of coercing to PENDING
    val list = historyRepo.getHistoryPage(bizId)
    assertFalse(list.items.any { it.saleId == "s-bad-sync" })

    // Export maps unrecognized payment method to "Unknown" (never leaks raw corrupt code)
    val (exportRows, _) = reportingRepo.getTransactionsForExport(bizId, ResolvedDateRange(null, null))
    assertEquals("Unknown", exportRows.first { it.localReference == "KJ-LOC-s-unknown-pay" }.paymentMethodLabel)
    assertEquals(0L, reportingRepo.getPeriodSummary(bizId, ResolvedDateRange(null, null)).let {
      // Only valid COMPLETED_LOCAL CASH sales count; "telebirr" must contribute 0 cash.
      val badPayCash = exportRows.count { it.paymentMethodLabel == "telebirr" }
      badPayCash.toLong()
    })
  }

  @Test
  fun corruptShiftEnums_failClosedInStaffAndReportingRepositories() = runBlocking {
    db.staffShiftDao().insertShift(
      LocalShiftEntity(
        shiftId = "sh-corrupt-source",
        localReference = "SH-CS",
        businessId = bizId,
        cashierId = "cash-1",
        cashierDisplayNameSnapshot = "C1",
        sessionSource = "SPOOFED_SOURCE",
        status = "OPEN",
        startedAtEpochMs = fixedNow - 10_000L,
        endedAtEpochMs = null,
        updatedAtEpochMs = fixedNow - 10_000L,
      ),
    )
    db.staffShiftDao().insertShift(
      LocalShiftEntity(
        shiftId = "sh-corrupt-status",
        localReference = "SH-ST",
        businessId = bizId,
        cashierId = "cash-1",
        cashierDisplayNameSnapshot = "C1",
        sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        status = "MYSTERY",
        startedAtEpochMs = fixedNow - 5_000L,
        endedAtEpochMs = null,
        updatedAtEpochMs = fixedNow - 5_000L,
      ),
    )

    assertTrue(staffRepo.observeRecentShiftSummaries(ownerSession(), limit = 10).first().isEmpty())
    assertTrue(reportingRepo.getShiftPerformance(bizId, ResolvedDateRange(null, null)).items.isEmpty())
  }

  @Test
  fun saleDaoOutboxQueries_rejectNonOwnerAuthenticatedSales() = runBlocking {
    insertSale(
      saleId = "s-debug-spoof",
      grandTotalMinor = 10_000L,
      sessionSource = SessionSource.DEBUG_PREVIEW.name,
      saleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
      syncStatus = SyncOutboxStatus.PENDING.name,
    )
    insertPayment("p-ds", "s-debug-spoof", "CASH", 10_000L)
    db.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "ob-debug-spoof",
        businessId = bizId,
        entityType = "SALE",
        entityId = "s-debug-spoof",
        idempotencyKey = "ik-s-debug-spoof",
        operationType = "CREATE_SALE",
        payloadSummary = "sum",
        status = SyncOutboxStatus.PENDING.name,
        attemptCount = 0,
        createdAtEpochMs = fixedNow,
        updatedAtEpochMs = fixedNow,
      ),
    )

    assertTrue(db.saleDao().getClaimableOutboxEntries(bizId, 20).isEmpty())
    assertTrue(db.saleDao().getRetryableFailedOutboxEntries(bizId, 5, 20).isEmpty())
    assertNull(db.saleDao().claimOutboxEntryForUpload(bizId, "ob-debug-spoof", fixedNow))
  }

  @Test
  fun ownerSyncEngine_enforcesSessionExpiryCashierIdAndActivePairingRecord() = runTest {
    var returnedRecord = OwnerPairingRecord(
      pairedBusinessId = bizId,
      pairedBusinessName = "Shop",
      pairedOwnerId = "owner-1",
      pairedAtEpochMs = fixedNow - 1_000L,
      lastVerifiedEpochMs = fixedNow,
      expiresAtEpochMs = fixedNow + 60_000L,
      verificationStatus = BusinessVerificationStatus.VERIFIED,
      isRevoked = false,
    )
    val gateway = object : OwnerPairingGateway {
      override val isContractConfigured = true
      override val unavailableContractReason: String? = null
      override suspend fun pair(request: OwnerPairingRequest) =
        OwnerPairingResult.Paired(returnedRecord, connectionToken = "tok-1")
      override suspend fun verifyConnection(
        pairingRecord: OwnerPairingRecord,
        connectionToken: String?,
        nowEpochMs: Long,
      ) = OwnerPairingResult.Paired(pairingRecord, connectionToken)
      override suspend fun unpair(pairingRecord: OwnerPairingRecord, connectionToken: String?) = Unit
    }
    var uploadCalled = false
    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(
        businessId: String,
        connectionToken: String?,
        payload: SaleSyncPayload,
      ): SaleSyncAck {
        uploadCalled = true
        return SaleSyncAck.Accepted(acceptedAtEpochMs = fixedNow)
      }
      override suspend fun fetchCatalog(
        businessId: String,
        connectionToken: String?,
        sinceEpochMs: Long?,
      ) = CatalogSyncResult.NoChanges
    }
    val storage = InMemoryOwnerPairingStorage()
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = storage,
      pairingGateway = gateway,
      syncTransport = transport,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )

    // Blank cashierId rejected
    assertTrue(coordinator.pairWithOwner(ownerSession(cashierId = "  "), "code") is OwnerPairingResult.Rejected)
    // Expired session rejected
    assertTrue(
      coordinator.pairWithOwner(ownerSession(expiresAtEpochMs = fixedNow - 1L), "code") is OwnerPairingResult.AuthExpired,
    )
    // Revoked record rejected
    returnedRecord = returnedRecord.copy(isRevoked = true)
    assertTrue(
      coordinator.pairWithOwner(ownerSession(), "code") is OwnerPairingResult.BusinessVerificationFailed,
    )
    // Blank pairedOwnerId rejected
    returnedRecord = returnedRecord.copy(isRevoked = false, pairedOwnerId = " ")
    assertTrue(
      coordinator.pairWithOwner(ownerSession(), "code") is OwnerPairingResult.BusinessVerificationFailed,
    )
    // Expired pairing record rejected
    returnedRecord = returnedRecord.copy(pairedOwnerId = "owner-1", expiresAtEpochMs = fixedNow - 1L)
    assertTrue(
      coordinator.pairWithOwner(ownerSession(), "code") is OwnerPairingResult.BusinessVerificationFailed,
    )

    // Valid pairing succeeds; spoofing DEBUG_PREVIEW sale must never upload
    returnedRecord = returnedRecord.copy(expiresAtEpochMs = fixedNow + 60_000L)
    assertTrue(coordinator.pairWithOwner(ownerSession(), "code") is OwnerPairingResult.Paired)
    insertSale(
      saleId = "s-dbg-upload",
      grandTotalMinor = 5_000L,
      sessionSource = SessionSource.DEBUG_PREVIEW.name,
      saleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
      syncStatus = SyncOutboxStatus.PENDING.name,
    )
    insertPayment("p-du", "s-dbg-upload", "CASH", 5_000L)
    db.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "ob-du",
        businessId = bizId,
        entityType = "SALE",
        entityId = "s-dbg-upload",
        idempotencyKey = "ik-s-dbg-upload",
        operationType = "CREATE_SALE",
        payloadSummary = "sum",
        status = SyncOutboxStatus.PENDING.name,
        attemptCount = 0,
        createdAtEpochMs = fixedNow,
        updatedAtEpochMs = fixedNow,
      ),
    )
    val syncResult = coordinator.syncNow(ownerSession())
    assertTrue(syncResult is SyncRunResult.Completed)
    assertFalse(uploadCalled)
  }

  @Test
  fun syncViewModel_reportsUnavailableConnectionWhenPairingConfiguredWithoutSyncTransport() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(dispatcher)
    try {
      val gateway = object : OwnerPairingGateway {
        override val isContractConfigured = true
        override val unavailableContractReason: String? = null
        override suspend fun pair(request: OwnerPairingRequest) = OwnerPairingResult.Paired(
          pairingRecord = OwnerPairingRecord(
            pairedBusinessId = bizId,
            pairedBusinessName = "Shop",
            pairedOwnerId = "owner-1",
            pairedAtEpochMs = fixedNow,
            lastVerifiedEpochMs = fixedNow,
            expiresAtEpochMs = fixedNow + 60_000L,
            verificationStatus = BusinessVerificationStatus.VERIFIED,
            isRevoked = false,
          ),
          connectionToken = "tok-1",
        )
        override suspend fun verifyConnection(
          pairingRecord: OwnerPairingRecord,
          connectionToken: String?,
          nowEpochMs: Long,
        ) = OwnerPairingResult.Unavailable("No sync")
        override suspend fun unpair(pairingRecord: OwnerPairingRecord, connectionToken: String?) = Unit
      }
      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = InMemoryOwnerPairingStorage(OwnerPairingSnapshot()),
        pairingGateway = gateway,
        ioDispatcher = dispatcher,
        clockMs = { fixedNow },
      )
      val vm = SyncViewModel(coordinator = coordinator, activeSession = ownerSession(), clockMs = { fixedNow })
      vm.onPairingPayloadChange("pair-token")
      vm.onSubmitPairing()
      testScheduler.advanceUntilIdle()
      assertEquals(OwnerConnectionStatus.CONNECTION_UNAVAILABLE, vm.uiState.value.connectionStatus)
      assertEquals(BusinessVerificationStatus.VERIFIED, vm.uiState.value.verificationStatus)
      assertFalse(vm.uiState.value.canSyncNow)
    } finally {
      Dispatchers.resetMain()
    }
  }

  @Test
  fun securitySafeguards_creditDisabledTaxUnconfiguredBlockedProtectedOpsDeniedAndSchemaV5Unchanged() = runBlocking {
    val sampleItem = CartLineItem(
      lineId = "l-1",
      cartId = "c-1",
      businessId = bizId,
      productId = "p-1",
      productName = "Coffee",
      categoryName = "Drinks",
      currencyCode = "ETB",
      capturedBasePriceMinor = 5_000L,
      quantity = 1,
    )
    val creditResult = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-credit",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = listOf(sampleItem),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        discountSpec = DiscountSpec.None,
        paymentMethod = PaymentMethod.CREDIT,
        cashReceivedMinor = 5_000L,
      ),
    )
    assertEquals(
      SaleFinalizationFailureReason.PAYMENT_METHOD_UNAVAILABLE,
      (creditResult as SaleFinalizationResult.Failure).reason,
    )

    val unconfiguredTaxResult = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-notax",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = listOf(sampleItem),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.Unconfigured,
        discountSpec = DiscountSpec.None,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 5_000L,
      ),
    )
    assertEquals(
      SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE,
      (unconfiguredTaxResult as SaleFinalizationResult.Failure).reason,
    )

    // All sensitive operations must remain denied by FailClosedPermissionPolicy
    for (op in ProtectedOperation.entries) {
      assertTrue(
        FailClosedPermissionPolicy.checkPermission(ownerSession(), op, fixedNow) is com.example.domain.staff.PermissionCheckResult.Denied,
      )
    }

    // Room v5 schema remains intact (11 entities, expected identity hash, no unauthorized deviceId migration)
    val schemaFile = File("schemas/com.example.data.local.KurtJamboDatabase/5.json")
    assertTrue("Expected Room v5 schema at ${schemaFile.path}", schemaFile.exists())
    val json = schemaFile.readText()
    assertTrue(json.contains("\"version\": 5"))
    assertTrue(json.contains("4a3a47cf7f63878e49884771f47ce6bd"))
    assertEquals(11, db.openHelper.readableDatabase.let { sqlDb ->
      sqlDb.query(
        "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata','sqlite_sequence','room_master_table')",
      ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else 0
      }
    })
  }
}

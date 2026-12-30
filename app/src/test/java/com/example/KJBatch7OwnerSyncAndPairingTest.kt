package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.security.KeystoreOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerConnectionStateTransitions
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingRequest
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncMetadataRecord
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import com.example.domain.sync.SyncStateTransitionGuard
import com.example.domain.sync.UnavailableOwnerSyncTransport
import com.example.ui.screens.SyncScreen
import com.example.ui.sync.SyncUiState
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch7OwnerSyncAndPairingTest {

  @get:Rule
  val composeRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private val refCounter = AtomicInteger(1)
  private var fakeNowMs: Long = 1_766_200_000_000L

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"

  private fun ownerSession(
    businessId: String? = bizA,
    expiresAtEpochMs: Long? = fakeNowMs + 3_600_000L,
  ) = CashierSession(
    sessionId = "sess_${businessId ?: "none"}",
    cashierId = "csh_01",
    displayName = "Hanna",
    businessId = businessId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fakeNowMs - 60_000L,
    expiresAtEpochMs = expiresAtEpochMs,
  )

  private fun debugSession() = CashierSession(
    sessionId = "debug_sess_1",
    cashierId = "dev_preview",
    displayName = "Preview User",
    businessId = bizA,
    role = "Preview",
    source = SessionSource.DEBUG_PREVIEW,
    authenticatedAtEpochMs = fakeNowMs - 60_000L,
    expiresAtEpochMs = fakeNowMs + 3_600_000L,
  )

  private fun verifiedPairing(
    businessId: String = bizA,
    expiresAtEpochMs: Long? = fakeNowMs + 7_200_000L,
    isRevoked: Boolean = false,
    verificationStatus: BusinessVerificationStatus = BusinessVerificationStatus.VERIFIED,
  ) = OwnerPairingRecord(
    pairedBusinessId = businessId,
    pairedBusinessName = "Kurt & Jambo $businessId",
    pairedOwnerId = "owner_01",
    pairedAtEpochMs = fakeNowMs - 10_000L,
    lastVerifiedEpochMs = fakeNowMs - 5_000L,
    expiresAtEpochMs = expiresAtEpochMs,
    verificationStatus = verificationStatus,
    isRevoked = isRevoked,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    catalogRepo = RoomCatalogRepository(db.catalogDao())
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = InMemoryCartRepository(),
      isDebugBuild = true,
      clockMs = { fakeNowMs },
      referenceGenerator = { "KJ-LOC-TEST-${refCounter.getAndIncrement().toString().padStart(4, '0')}" },
    )
    pairingStorage = InMemoryOwnerPairingStorage()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun finalizeSampleSale(
    session: CashierSession = ownerSession(),
    businessId: String = bizA,
    productId: String = "prod_burger",
    productName: String = "Classic Burger",
    unitPriceMinor: Long = 15_000L,
    quantity: Int = 1,
    idempotencyKey: String = "idem_${refCounter.get()}_${System.nanoTime()}",
  ): SaleFinalizationResult.Success {
    val result = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = idempotencyKey,
        activeSession = session,
        activeBusinessId = businessId,
        cartItems = listOf(
          CartLineItem(
            lineId = "line_$productId",
            cartId = "cart_$businessId",
            businessId = businessId,
            productId = productId,
            productName = productName,
            categoryName = "Food",
            currencyCode = "ETB",
            capturedBasePriceMinor = unitPriceMinor,
            quantity = quantity,
            isAvailableInCatalog = true,
            isTaxable = true,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.Configured(
          rateBasisPoints = 1500,
          mode = TaxMode.EXCLUSIVE,
          label = "VAT",
        ),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = unitPriceMinor * quantity * 2,
      ),
    )
    assertTrue("Expected sale finalization to succeed, got $result", result is SaleFinalizationResult.Success)
    return result as SaleFinalizationResult.Success
  }

  private fun buildCoordinator(
    pairingGateway: OwnerPairingGateway = FailClosedOwnerPairingGateway,
    transport: OwnerSyncTransport = UnavailableOwnerSyncTransport,
    retryPolicy: SyncRetryPolicy = SyncRetryPolicy(),
  ) = RoomOwnerSyncCoordinator(
    saleDao = db.saleDao(),
    saleFinalizer = saleRepo,
    catalogRepository = catalogRepo,
    pairingStorage = pairingStorage,
    pairingGateway = pairingGateway,
    syncTransport = transport,
    retryPolicy = retryPolicy,
    clockMs = { fakeNowMs },
  )

  private class FakeSyncTransport(
    override val isConfigured: Boolean = true,
    private val uploadHandler: suspend (String, String?, SaleSyncPayload) -> SaleSyncAck = { _, _, _ ->
      SaleSyncAck.Accepted(acceptedAtEpochMs = 1_766_200_000_000L)
    },
    private val catalogHandler: suspend (String, String?, Long?) -> CatalogSyncResult = { _, _, _ ->
      CatalogSyncResult.NoChanges
    },
  ) : OwnerSyncTransport {
    override val unavailableReason: String? = null
    val uploadedPayloads = mutableListOf<SaleSyncPayload>()
    var lastCatalogSince: Long? = null

    override suspend fun uploadSale(
      businessId: String,
      connectionToken: String?,
      payload: SaleSyncPayload,
    ): SaleSyncAck {
      uploadedPayloads.add(payload)
      return uploadHandler(businessId, connectionToken, payload)
    }

    override suspend fun fetchCatalog(
      businessId: String,
      connectionToken: String?,
      sinceEpochMs: Long?,
    ): CatalogSyncResult {
      lastCatalogSince = sinceEpochMs
      return catalogHandler(businessId, connectionToken, sinceEpochMs)
    }
  }

  @Test
  fun businessIdentityVerifier_enforcesStrictIsolationAndAllFailureStates() {
    // Unauthenticated
    val noSess = BusinessIdentityVerifier.verifyForSync(null, verifiedPairing(), fakeNowMs)
    assertTrue(noSess is BusinessIdentityCheck.Rejected)
    assertEquals(OwnerConnectionStatus.NOT_CONNECTED, (noSess as BusinessIdentityCheck.Rejected).status)

    // Debug preview blocked
    val dbg = BusinessIdentityVerifier.verifyForSync(debugSession(), verifiedPairing(), fakeNowMs)
    assertTrue(dbg is BusinessIdentityCheck.Rejected)
    assertEquals(OwnerConnectionStatus.NOT_CONNECTED, (dbg as BusinessIdentityCheck.Rejected).status)

    // Expired session
    val expSess = BusinessIdentityVerifier.verifyForSync(
      ownerSession(expiresAtEpochMs = fakeNowMs - 1L),
      verifiedPairing(),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.AUTH_EXPIRED, (expSess as BusinessIdentityCheck.Rejected).status)

    // Blank session businessId
    val blankBiz = BusinessIdentityVerifier.verifyForSync(
      ownerSession(businessId = "  "),
      verifiedPairing(),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED, (blankBiz as BusinessIdentityCheck.Rejected).status)

    // Not paired
    val noPair = BusinessIdentityVerifier.verifyForSync(ownerSession(), null, fakeNowMs)
    assertEquals(OwnerConnectionStatus.NOT_CONNECTED, (noPair as BusinessIdentityCheck.Rejected).status)

    // Revoked pairing
    val revoked = BusinessIdentityVerifier.verifyForSync(
      ownerSession(),
      verifiedPairing(isRevoked = true),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.PAIRING_REJECTED, (revoked as BusinessIdentityCheck.Rejected).status)

    // Expired pairing
    val expPair = BusinessIdentityVerifier.verifyForSync(
      ownerSession(),
      verifiedPairing(expiresAtEpochMs = fakeNowMs - 1L),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.AUTH_EXPIRED, (expPair as BusinessIdentityCheck.Rejected).status)

    // Unverified pairing
    val unverified = BusinessIdentityVerifier.verifyForSync(
      ownerSession(),
      verifiedPairing(verificationStatus = BusinessVerificationStatus.UNVERIFIED),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED, (unverified as BusinessIdentityCheck.Rejected).status)

    // Cross-business mismatch
    val mismatch = BusinessIdentityVerifier.verifyForSync(
      ownerSession(businessId = bizA),
      verifiedPairing(businessId = bizB),
      fakeNowMs,
    )
    assertEquals(OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED, (mismatch as BusinessIdentityCheck.Rejected).status)

    // Happy path
    val ok = BusinessIdentityVerifier.verifyForSync(
      ownerSession(businessId = bizA),
      verifiedPairing(businessId = bizA),
      fakeNowMs,
    )
    assertEquals(BusinessIdentityCheck.Verified(bizA), ok)
  }

  @Test
  fun pairingStateTransitions_supportAllSevenRequiredStates() {
    assertEquals(7, OwnerConnectionStatus.entries.size)
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.NOT_CONNECTED,
        OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      ),
    )
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.PAIRING_IN_PROGRESS,
        OwnerConnectionStatus.CONNECTED,
      ),
    )
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.PAIRING_IN_PROGRESS,
        OwnerConnectionStatus.PAIRING_REJECTED,
      ),
    )
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.PAIRING_IN_PROGRESS,
        OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      ),
    )
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.CONNECTED,
        OwnerConnectionStatus.AUTH_EXPIRED,
      ),
    )
    assertTrue(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.CONNECTED,
        OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      ),
    )
    assertFalse(
      OwnerConnectionStateTransitions.canTransition(
        OwnerConnectionStatus.PAIRING_REJECTED,
        OwnerConnectionStatus.CONNECTED,
      ),
    )
  }

  @Test
  fun failClosedDefaults_reportUnavailableWithoutTouchingOutboxOrTimestamp() {
    runBlocking {
      val sale = finalizeSampleSale().sale
      val coordinator = buildCoordinator()

      val pairRes = coordinator.pairWithOwner(ownerSession(), "sample_payload")
      assertTrue(pairRes is OwnerPairingResult.Unavailable)

      val syncRes = coordinator.syncNow(ownerSession())
      assertTrue(syncRes is SyncRunResult.Unavailable)

      val outbox = db.saleDao().getOutboxEntryForSale(bizA, sale.saleId)
      assertNotNull(outbox)
      assertEquals(SyncOutboxStatus.PENDING.name, outbox!!.status)
      assertEquals(0, outbox.attemptCount)
      assertNull(pairingStorage.load().syncMetadata.lastSuccessfulSyncEpochMs)
    }
  }

  @Test
  fun pairingGateway_rejectsMismatchedBusinessAndStoresVerifiedPairing() {
    runBlocking {
      val mismatchGateway = object : OwnerPairingGateway {
        override val isContractConfigured = true
        override val unavailableContractReason: String? = null
        override suspend fun pair(request: OwnerPairingRequest) = OwnerPairingResult.Paired(
          pairingRecord = verifiedPairing(businessId = bizB),
          connectionToken = "tok_secret_never_logged",
        )
        override suspend fun verifyConnection(
          pairingRecord: OwnerPairingRecord,
          connectionToken: String?,
          nowEpochMs: Long,
        ) = OwnerPairingResult.Paired(pairingRecord, connectionToken)
        override suspend fun unpair(pairingRecord: OwnerPairingRecord, connectionToken: String?) = Unit
      }

      val coordMismatch = buildCoordinator(pairingGateway = mismatchGateway)
      val rej = coordMismatch.pairWithOwner(ownerSession(bizA), "code")
      assertTrue(rej is OwnerPairingResult.BusinessVerificationFailed)
      assertNull(pairingStorage.load().pairingRecord)

      val matchGateway = object : OwnerPairingGateway {
        override val isContractConfigured = true
        override val unavailableContractReason: String? = null
        override suspend fun pair(request: OwnerPairingRequest) = OwnerPairingResult.Paired(
          pairingRecord = verifiedPairing(businessId = bizA),
          connectionToken = "tok_secret_value",
        )
        override suspend fun verifyConnection(
          pairingRecord: OwnerPairingRecord,
          connectionToken: String?,
          nowEpochMs: Long,
        ) = OwnerPairingResult.Paired(pairingRecord, connectionToken)
        override suspend fun unpair(pairingRecord: OwnerPairingRecord, connectionToken: String?) = Unit
      }
      val coordOk = buildCoordinator(pairingGateway = matchGateway)
      val ok = coordOk.pairWithOwner(ownerSession(bizA), "code")
      assertTrue(ok is OwnerPairingResult.Paired)
      assertEquals(bizA, pairingStorage.load().pairingRecord?.pairedBusinessId)
      assertFalse(pairingStorage.load().toString().contains("tok_secret_value"))
    }
  }

  @Test
  fun syncNow_handlesAcceptedAndDuplicateAcceptedWithoutAlteringTotals() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_1"))
      val s1 = finalizeSampleSale(productName = "Burger", unitPriceMinor = 10_000L).sale
      val s2 = finalizeSampleSale(productName = "Pizza", unitPriceMinor = 20_000L).sale

      val transport = FakeSyncTransport(
        uploadHandler = { _, _, payload ->
          if (payload.saleId == s1.saleId) {
            SaleSyncAck.Accepted(ownerReference = "OWN-1", acceptedAtEpochMs = fakeNowMs)
          } else {
            SaleSyncAck.DuplicateAccepted(ownerReference = "OWN-2", acceptedAtEpochMs = fakeNowMs)
          }
        },
      )
      val coordinator = buildCoordinator(transport = transport)
      val res = coordinator.syncNow(ownerSession())
      assertTrue(res is SyncRunResult.Completed)
      val completed = res as SyncRunResult.Completed
      assertEquals(1, completed.acceptedCount)
      assertEquals(1, completed.duplicateAcceptedCount)

      val dbSale1 = db.saleDao().getSaleById(bizA, s1.saleId)!!
      val dbSale2 = db.saleDao().getSaleById(bizA, s2.saleId)!!
      assertEquals(SaleStatus.ACCEPTED_BY_OWNER.name, dbSale1.saleStatus)
      assertEquals(SyncOutboxStatus.SYNCED.name, dbSale1.syncStatus)
      assertEquals(s1.grandTotalMinor, dbSale1.grandTotalMinor)
      assertEquals(SaleStatus.ACCEPTED_BY_OWNER.name, dbSale2.saleStatus)
      assertEquals(SyncOutboxStatus.SYNCED.name, dbSale2.syncStatus)
      assertEquals(s2.grandTotalMinor, dbSale2.grandTotalMinor)
      assertEquals(fakeNowMs, pairingStorage.load().syncMetadata.lastSuccessfulSyncEpochMs)

      val counts = coordinator.observeCounts(bizA).first()
      assertEquals(0, counts.pendingCount)
      assertEquals(2, counts.syncedCount)
      assertEquals(0, counts.failedCount)
    }
  }

  @Test
  fun syncNow_partialFailureAndPermanentRejectionKeepSalesSafe() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_1"))
      val sOk = finalizeSampleSale(productName = "OK Item").sale
      val sTransient = finalizeSampleSale(productName = "Transient Item").sale
      val sRejected = finalizeSampleSale(productName = "Rejected Item").sale

      val transport = FakeSyncTransport(
        uploadHandler = { _, _, payload ->
          when (payload.saleId) {
            sOk.saleId -> SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
            sTransient.saleId -> SaleSyncAck.TransientFailure("Timeout")
            else -> SaleSyncAck.Rejected("Invalid tax code")
          }
        },
      )
      val coordinator = buildCoordinator(transport = transport)
      val res = coordinator.syncNow(ownerSession())
      assertTrue(res is SyncRunResult.PartialFailure)
      val partial = res as SyncRunResult.PartialFailure
      assertEquals(1, partial.acceptedCount)
      assertEquals(1, partial.failedCount)
      assertEquals(1, partial.rejectedCount)
      assertNull(pairingStorage.load().syncMetadata.lastSuccessfulSyncEpochMs)

      assertEquals(SaleStatus.ACCEPTED_BY_OWNER.name, db.saleDao().getSaleById(bizA, sOk.saleId)!!.saleStatus)
      assertEquals(SaleStatus.PENDING_OWNER_SYNC.name, db.saleDao().getSaleById(bizA, sTransient.saleId)!!.saleStatus)
      assertEquals(SyncOutboxStatus.FAILED.name, db.saleDao().getOutboxEntryForSale(bizA, sTransient.saleId)!!.status)
      assertEquals(SaleStatus.REJECTED_BY_OWNER.name, db.saleDao().getSaleById(bizA, sRejected.saleId)!!.saleStatus)
      assertEquals(SyncOutboxStatus.FAILED.name, db.saleDao().getOutboxEntryForSale(bizA, sRejected.saleId)!!.status)

      // Retryable query must include transient failure and exclude permanent rejection
      val retryable = db.saleDao().getRetryableFailedOutboxEntries(bizA, maxAttempts = 5, limit = 10)
      assertEquals(listOf(sTransient.saleId), retryable.map { it.entityId })
    }
  }

  @Test
  fun retryPolicy_enforcesBoundedExponentialBackoffAndMaxAttempts() {
    val policy = SyncRetryPolicy(maxAttempts = 3, baseBackoffMs = 30_000L, maxBackoffMs = 90_000L)
    assertEquals(0L, policy.backoffDelayMs(0))
    assertEquals(30_000L, policy.backoffDelayMs(1))
    assertEquals(60_000L, policy.backoffDelayMs(2))
    assertEquals(90_000L, policy.backoffDelayMs(3)) // capped
    assertEquals(90_000L, policy.backoffDelayMs(10)) // capped, no overflow
    assertFalse(policy.isEligibleForRetryNow(attemptCount = 1, lastUpdatedAtEpochMs = 100_000L, nowEpochMs = 110_000L))
    assertTrue(policy.isEligibleForRetryNow(attemptCount = 1, lastUpdatedAtEpochMs = 100_000L, nowEpochMs = 130_000L))
    assertFalse(policy.isEligibleForRetryNow(attemptCount = 3, lastUpdatedAtEpochMs = 100_000L, nowEpochMs = 999_999L))

    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_1"))
      val s = finalizeSampleSale().sale
      var callCount = 0
      val transport = FakeSyncTransport(
        uploadHandler = { _, _, _ ->
          callCount++
          if (callCount == 1) SaleSyncAck.TransientFailure("Network down") else SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
        },
      )
      val coordinator = buildCoordinator(transport = transport, retryPolicy = policy)
      assertTrue(coordinator.syncNow(ownerSession()) is SyncRunResult.PartialFailure)
      assertEquals(1, callCount)

      // Immediate retry blocked by backoff
      fakeNowMs += 5_000L
      coordinator.retryFailed(ownerSession())
      assertEquals(1, callCount)

      // Retry after backoff succeeds
      fakeNowMs += 30_000L
      val okRes = coordinator.retryFailed(ownerSession())
      assertTrue(okRes is SyncRunResult.Completed)
      assertEquals(2, callCount)
      assertEquals(SyncOutboxStatus.SYNCED.name, db.saleDao().getOutboxEntryForSale(bizA, s.saleId)!!.status)
    }
  }

  @Test
  fun syncNow_transientAuthFailurePreservesPairingAndPermanentRevocationExpiresIt() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_session"))
      val s1 = finalizeSampleSale(productName = "Item 1").sale
      val s2 = finalizeSampleSale(productName = "Item 2").sale

      val transientTransport = FakeSyncTransport(
        uploadHandler = { _, _, _ -> SaleSyncAck.AuthFailed("Session expired", isPermanent = false) },
      )
      val transientCoordinator = buildCoordinator(transport = transientTransport)
      val transientRes = transientCoordinator.syncNow(ownerSession())
      assertTrue(transientRes is SyncRunResult.AuthRequired)
      assertEquals(1, transientTransport.uploadedPayloads.size)
      assertEquals(SyncOutboxStatus.PENDING.name, db.saleDao().getOutboxEntryForSale(bizA, s1.saleId)!!.status)
      assertEquals(SyncOutboxStatus.PENDING.name, db.saleDao().getOutboxEntryForSale(bizA, s2.saleId)!!.status)
      assertFalse(pairingStorage.load().pairingRecord!!.isExpired(fakeNowMs))
      assertFalse(pairingStorage.load().pairingRecord!!.isRevoked)

      val revokedTransport = FakeSyncTransport(
        uploadHandler = { _, _, _ -> SaleSyncAck.AuthFailed("Device revoked", isPermanent = true) },
      )
      val revokedCoordinator = buildCoordinator(transport = revokedTransport)
      val revokedRes = revokedCoordinator.syncNow(ownerSession())
      assertTrue(revokedRes is SyncRunResult.AuthRequired)
      assertTrue(pairingStorage.load().pairingRecord!!.isExpired(fakeNowMs))
    }
  }

  @Test
  fun processDeathRecovery_resetsStaleInProgressWithoutMutatingSale() {
    runBlocking {
      val s = finalizeSampleSale(unitPriceMinor = 12_500L).sale
      val entry = db.saleDao().getOutboxEntryForSale(bizA, s.saleId)!!
      val claimed = db.saleDao().claimOutboxEntryForUpload(bizA, entry.outboxId, fakeNowMs - 200_000L)
      assertNotNull(claimed)
      assertEquals(SyncOutboxStatus.IN_PROGRESS.name, db.saleDao().getSaleById(bizA, s.saleId)!!.syncStatus)

      val coordinator = buildCoordinator()
      val recovered = coordinator.recoverStaleEntries(bizA)
      assertEquals(1, recovered)

      val afterOutbox = db.saleDao().getOutboxEntryForSale(bizA, s.saleId)!!
      val afterSale = db.saleDao().getSaleById(bizA, s.saleId)!!
      assertEquals(SyncOutboxStatus.PENDING.name, afterOutbox.status)
      assertEquals(1, afterOutbox.attemptCount)
      assertEquals(SyncOutboxStatus.PENDING.name, afterSale.syncStatus)
      assertEquals(s.grandTotalMinor, afterSale.grandTotalMinor)
    }
  }

  @Test
  fun concurrentSyncCalls_preventDuplicateUploadsViaMutex() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_1"))
      finalizeSampleSale()

      val entered = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val transport = FakeSyncTransport(
        uploadHandler = { _, _, _ ->
          entered.complete(Unit)
          release.await()
          SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
        },
      )
      val coordinator = buildCoordinator(transport = transport)

      val firstJob = async { coordinator.syncNow(ownerSession()) }
      entered.await()
      val secondResult = coordinator.syncNow(ownerSession())
      release.complete(Unit)
      val firstResult = firstJob.await()

      assertEquals(SyncRunResult.AlreadyRunning, secondResult)
      assertTrue(firstResult is SyncRunResult.Completed)
      assertEquals(1, transport.uploadedPayloads.size)
    }
  }

  @Test
  fun debugPreviewSales_areStrictlyBlockedFromSyncAndPairing() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok_1"))
      val dbgSale = finalizeSampleSale(session = debugSession()).sale
      assertEquals(SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW.name, dbgSale.syncStatus.name)

      val transport = FakeSyncTransport()
      val coordinator = buildCoordinator(transport = transport)

      val pairRes = coordinator.pairWithOwner(debugSession(), "code")
      assertTrue(pairRes is OwnerPairingResult.Rejected)

      val syncRes = coordinator.syncNow(debugSession())
      assertTrue(syncRes is SyncRunResult.BlockedDebugSession)
      assertTrue(transport.uploadedPayloads.isEmpty())

      // Even under an Owner session for the same business, debug preview outbox row is never claimable
      val ownerSyncRes = coordinator.syncNow(ownerSession())
      assertTrue(ownerSyncRes is SyncRunResult.Completed)
      assertTrue(transport.uploadedPayloads.isEmpty())
      assertEquals(
        SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW.name,
        db.saleDao().getOutboxEntryForSale(bizA, dbgSale.saleId)!!.status,
      )
      assertFalse(
        SyncStateTransitionGuard.canTransitionOutbox(
          SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW,
          SyncOutboxStatus.SYNCED,
        ),
      )
      val counts = coordinator.observeCounts(bizA).first()
      assertEquals(1, counts.blockedDebugCount)
      assertEquals(0, counts.pendingCount)
    }
  }

  @Test
  fun catalogSync_updatesProductsWhilePreservingImmutableHistoricalSaleSnapshots() {
    runBlocking {
      pairingStorage.save(
        OwnerPairingSnapshot(
          pairingRecord = verifiedPairing(businessId = bizA),
          connectionToken = "tok_1",
          syncMetadata = SyncMetadataRecord(lastCatalogSyncEpochMs = 1_000L),
        ),
      )
      val sale = finalizeSampleSale(
        productId = "p1",
        productName = "Original Burger",
        unitPriceMinor = 10_000L,
      ).sale

      val updatedCat = CatalogCategory("cat_1", bizA, "Burgers", 1, true)
      val updatedProd = CatalogProduct(
        id = "p1",
        businessId = bizA,
        categoryId = "cat_1",
        categoryName = "Burgers",
        name = "Renamed Burger Deluxe",
        unitPriceMinor = 25_000L,
      )
      val transport = FakeSyncTransport(
        catalogHandler = { _, _, _ ->
          CatalogSyncResult.Updated(
            CatalogSyncPayload(
              businessId = bizA,
              categories = listOf(updatedCat),
              products = listOf(updatedProd),
              serverTimestampEpochMs = fakeNowMs,
            ),
          )
        },
      )
      val coordinator = buildCoordinator(transport = transport)
      val res = coordinator.syncNow(ownerSession())
      assertTrue(res is SyncRunResult.Completed)
      assertEquals(1_000L, transport.lastCatalogSince)

      // Live catalog updated
      val liveProducts = catalogRepo.observeProducts(bizA).first()
      assertEquals(1, liveProducts.size)
      assertEquals("Renamed Burger Deluxe", liveProducts.first().name)
      assertEquals(25_000L, liveProducts.first().unitPriceMinor)

      // Historical finalized sale snapshot remains strictly immutable
      val historical = saleRepo.getFinalizedSale(bizA, sale.saleId)!!
      assertEquals("Original Burger", historical.items.first().productNameSnapshot)
      assertEquals(10_000L, historical.items.first().unitPriceSnapshotMinor)
      assertEquals(sale.grandTotalMinor, historical.grandTotalMinor)
    }
  }

  @Test
  fun catalogSync_rejectsCrossBusinessPayloadAndMarksVerificationFailed() {
    runBlocking {
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(bizA), "tok_1"))
      val transport = FakeSyncTransport(
        catalogHandler = { _, _, _ ->
          CatalogSyncResult.Updated(
            CatalogSyncPayload(
              businessId = bizA,
              categories = listOf(CatalogCategory("c1", bizA, "Food", 1, true)),
              products = listOf(
                CatalogProduct(
                  id = "p_foreign",
                  businessId = bizB, // cross-business contamination attempt!
                  categoryId = "c1",
                  categoryName = "Food",
                  name = "Foreign Item",
                  unitPriceMinor = 5_000L,
                ),
              ),
              serverTimestampEpochMs = fakeNowMs,
            ),
          )
        },
      )
      val coordinator = buildCoordinator(transport = transport)
      val res = coordinator.syncNow(ownerSession())
      assertTrue(res is SyncRunResult.BusinessVerificationFailed)
      assertTrue(catalogRepo.observeProducts(bizA).first().isEmpty())
      assertEquals(
        BusinessVerificationStatus.MISMATCH_FAILED,
        pairingStorage.load().pairingRecord?.verificationStatus,
      )
    }
  }

  @Test
  fun crossBusinessOutboxCounts_areStrictlyIsolated() {
    runBlocking {
      finalizeSampleSale(session = ownerSession(bizA), businessId = bizA)
      finalizeSampleSale(session = ownerSession(bizA), businessId = bizA)
      finalizeSampleSale(session = ownerSession(bizB), businessId = bizB)

      val coordinator = buildCoordinator()
      assertEquals(2, coordinator.observeCounts(bizA).first().pendingCount)
      assertEquals(1, coordinator.observeCounts(bizB).first().pendingCount)
    }
  }

  @Test
  fun keystoreOwnerPairingStorage_failsClosedOnCorruptedCiphertext() {
    val prefs = context.getSharedPreferences(KeystoreOwnerPairingStorage.PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit()
      .putString("pairing_iv", "not_valid_base64!!!")
      .putString("pairing_payload", "corrupted_payload")
      .commit()

    val storage = KeystoreOwnerPairingStorage(context)
    val loaded = storage.load()
    assertNull(loaded.pairingRecord)
    assertNull(loaded.connectionToken)
    assertNull(loaded.syncMetadata.lastSuccessfulSyncEpochMs)
    assertFalse(prefs.contains("pairing_payload"))
  }

  @Test
  fun syncScreen_showsHonestUnconfiguredStateAndDisablesUnsupportedActions() {
    var dialogOpened = false
    composeRule.setContent {
      KurtJamboCashierTheme {
        SyncScreen(
          uiState = SyncUiState(
            connectionStatus = OwnerConnectionStatus.NOT_CONNECTED,
            verificationStatus = BusinessVerificationStatus.UNVERIFIED,
            isPairingContractConfigured = false,
            isSyncContractConfigured = false,
          ),
          onConnectClick = { dialogOpened = true },
          onDismissPairingDialog = {},
          onPairingPayloadChange = {},
          onSubmitPairing = {},
          onSyncNow = {},
          onRetryFailed = {},
          onRequestUnpair = {},
          onDismissUnpairDialog = {},
          onConfirmUnpair = {},
        )
      }
    }

    composeRule.onNodeWithTag("screen_sync").assertIsDisplayed()
    composeRule.onNodeWithTag("sync_connection_status_label").assertIsDisplayed()
    composeRule.onNodeWithTag("sync_last_success_value").assertIsDisplayed()
    composeRule.onNodeWithText("Never synced").assertIsDisplayed()
    composeRule.onNodeWithTag("sync_now_button").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("sync_retry_failed_button").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("sync_connect_button").performScrollTo().performClick()
    assertTrue(dialogOpened)
  }

  @Test
  fun syncScreen_pairingDialogShowsHonestMissingContractNotice() {
    composeRule.setContent {
      KurtJamboCashierTheme {
        SyncScreen(
          uiState = SyncUiState(
            connectionStatus = OwnerConnectionStatus.NOT_CONNECTED,
            verificationStatus = BusinessVerificationStatus.UNVERIFIED,
            isPairingContractConfigured = false,
            isSyncContractConfigured = false,
            isPairingDialogVisible = true,
          ),
          onConnectClick = {},
          onDismissPairingDialog = {},
          onPairingPayloadChange = {},
          onSubmitPairing = {},
          onSyncNow = {},
          onRetryFailed = {},
          onRequestUnpair = {},
          onDismissUnpairDialog = {},
          onConfirmUnpair = {},
        )
      }
    }

    composeRule.onNodeWithTag("sync_pairing_close_button").assertIsDisplayed()
    composeRule.onNodeWithText("Understood").assertIsDisplayed()
  }
}

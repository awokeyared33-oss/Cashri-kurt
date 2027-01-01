package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.auth.LoginInputValidator
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.payment.RoomSaleRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.LoginValidationError
import com.example.domain.auth.SessionSource
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialError
import com.example.domain.finance.FinancialLineInput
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
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPaymentMethod
import com.example.domain.sync.OwnerPaymentMethodCodec
import com.example.domain.sync.PaymentMethodMappingResult
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRetryPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/**
 * Joint Owner O1–O5 compatibility regression suite (Cashier side only).
 * Verifies fail-closed payment identifier parsing/mapping, Room deserialization hardening,
 * exact ETB Long minor-unit math, identifiers/retry/revocation invariants, and catalog flags
 * without enabling LAN networking, pairing, sync, or Room schema mutations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJJointOwnerCompatibilityTest {

  private lateinit var database: KurtJamboDatabase
  private lateinit var cartRepository: RoomCartRepository
  private lateinit var saleRepository: RoomSaleRepository
  private lateinit var historyRepository: RoomTransactionHistoryRepository

  private val bizA = "biz_compat_a"
  private val fixedNow = 1_766_300_000_000L

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    database = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    cartRepository = RoomCartRepository(database.cartDao(), ioDispatcher = Dispatchers.Unconfined)
    saleRepository = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )
    historyRepository = RoomTransactionHistoryRepository(
      saleDao = database.saleDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun ownerPaymentMethod_acceptsOnlyExactFiveLowercaseWireCodes() {
    assertEquals(OwnerPaymentMethod.CASH, OwnerPaymentMethod.fromWireCodeOrNull("cash"))
    assertEquals(OwnerPaymentMethod.TELEBIRR, OwnerPaymentMethod.fromWireCodeOrNull("telebirr"))
    assertEquals(OwnerPaymentMethod.CBE, OwnerPaymentMethod.fromWireCodeOrNull("cbe"))
    assertEquals(OwnerPaymentMethod.CREDIT, OwnerPaymentMethod.fromWireCodeOrNull("credit"))
    assertEquals(OwnerPaymentMethod.SPLIT, OwnerPaymentMethod.fromWireCodeOrNull("split"))
    assertEquals(5, OwnerPaymentMethod.entries.size)
  }

  @Test
  fun ownerPaymentMethod_rejectsWrongCaseWhitespaceLegacyAndUnknownValues() {
    val rejected = listOf(
      null,
      "",
      " ",
      "CASH",
      "Cash",
      "TELEBIRR",
      "Telebirr",
      "CBE",
      "Cbe",
      "CREDIT",
      "Credit",
      "SPLIT",
      "Split",
      " cash",
      "cash ",
      "\tcash",
      "cash\n",
      "CARD",
      "card",
      "BANK_TRANSFER",
      "bank_transfer",
      "MOBILE_MONEY",
      "mobile_money",
      "crypto",
      "unknown",
      "telebirr_qr",
    )
    for (raw in rejected) {
      assertNull("Expected null for Owner wire code <$raw>", OwnerPaymentMethod.fromWireCodeOrNull(raw))
    }
  }

  @Test
  fun cashierPaymentMethod_fromCodeOrNull_acceptsOnlyExactPersistedCodesAndFailsClosed() {
    assertEquals(PaymentMethod.CASH, PaymentMethod.fromCodeOrNull("CASH"))
    assertEquals(PaymentMethod.CARD, PaymentMethod.fromCodeOrNull("CARD"))
    assertEquals(PaymentMethod.BANK_TRANSFER, PaymentMethod.fromCodeOrNull("BANK_TRANSFER"))
    assertEquals(PaymentMethod.MOBILE_MONEY, PaymentMethod.fromCodeOrNull("MOBILE_MONEY"))
    assertEquals(PaymentMethod.CREDIT, PaymentMethod.fromCodeOrNull("CREDIT"))
    assertEquals(5, PaymentMethod.entries.size)

    val rejected = listOf(
      null,
      "",
      " ",
      "cash",
      "telebirr",
      "cbe",
      "credit",
      "split",
      "Cash",
      " CASH",
      "CASH ",
      "CARD ",
      "UNKNOWN",
      "CORRUPT",
    )
    for (raw in rejected) {
      assertNull("Expected null (never default to CASH) for <$raw>", PaymentMethod.fromCodeOrNull(raw))
    }
  }

  @Test
  fun ownerPaymentMethodCodec_mapsOnlyUnambiguousIdentifiersAndFailsClosedOnAmbiguous() {
    assertEquals(
      PaymentMethodMappingResult.Mapped(OwnerPaymentMethod.CASH),
      OwnerPaymentMethodCodec.mapCashierToOwner(PaymentMethod.CASH),
    )
    assertEquals("cash", OwnerPaymentMethodCodec.toOwnerWireCodeOrNull(PaymentMethod.CASH))
    assertEquals(PaymentMethod.CASH, OwnerPaymentMethodCodec.mapOwnerWireCodeToCashierOrNull("cash"))

    assertEquals(
      PaymentMethodMappingResult.Mapped(OwnerPaymentMethod.CREDIT),
      OwnerPaymentMethodCodec.mapCashierToOwner(PaymentMethod.CREDIT),
    )
    assertEquals("credit", OwnerPaymentMethodCodec.toOwnerWireCodeOrNull(PaymentMethod.CREDIT))
    assertEquals(PaymentMethod.CREDIT, OwnerPaymentMethodCodec.mapOwnerWireCodeToCashierOrNull("credit"))

    val unmappedCashier = listOf(
      PaymentMethod.CARD,
      PaymentMethod.MOBILE_MONEY,
      PaymentMethod.BANK_TRANSFER,
    )
    for (method in unmappedCashier) {
      val result = OwnerPaymentMethodCodec.mapCashierToOwner(method)
      assertTrue("Expected Unmapped for $method", result is PaymentMethodMappingResult.Unmapped)
      assertNull("Expected null wire code for $method", OwnerPaymentMethodCodec.toOwnerWireCodeOrNull(method))
    }

    val unmappedOwnerWire = listOf("telebirr", "cbe", "split", "CASH", "CARD", "", "unknown", null)
    for (wire in unmappedOwnerWire) {
      assertNull(
        "Expected null Cashier mapping for Owner wire code <$wire>",
        OwnerPaymentMethodCodec.mapOwnerWireCodeToCashierOrNull(wire),
      )
    }
  }

  @Test
  fun repositories_failClosedWhenPersistedPaymentMethodIsUnknownOrOwnerLowercase() = runBlocking {
    val unmappedMethods = listOf("telebirr", "cbe", "split", "cash", "CORRUPT", "")
    unmappedMethods.forEachIndexed { idx, rawMethod ->
      val saleId = "sale_bad_$idx"
      val ref = "KJ-LOC-261221-BAD0000$idx"
      insertSyntheticSale(saleId = saleId, localReference = ref, rawPaymentMethod = rawMethod, idx = idx)

      assertNull(
        "SaleFinalizerRepository must not coerce <$rawMethod> to CASH",
        saleRepository.getFinalizedSale(bizA, saleId),
      )
      assertNull(
        "TransactionHistoryRepository detail must not coerce <$rawMethod> to CASH",
        historyRepository.getTransactionDetail(bizA, saleId),
      )
    }

    val page = historyRepository.observeHistory(businessId = bizA, limit = 20).first()
    assertEquals(unmappedMethods.size, page.items.size)
    for (item in page.items) {
      assertNull(
        "History summary row ${item.saleId} must report null paymentMethod instead of CASH",
        item.paymentMethod,
      )
    }
  }

  @Test
  fun saleFinalizerAndHistory_acceptValidKnownPaymentMethod() = runBlocking {
    insertSyntheticSale(
      saleId = "sale_ok_cash",
      localReference = "KJ-LOC-261221-000000AA",
      rawPaymentMethod = PaymentMethod.CASH.code,
      idx = 99,
    )
    val sale = saleRepository.getFinalizedSale(bizA, "sale_ok_cash")
    assertNotNull(sale)
    assertEquals(PaymentMethod.CASH, sale!!.payment.method)

    val detail = historyRepository.getTransactionDetail(bizA, "sale_ok_cash")
    assertNotNull(detail)
    assertEquals(PaymentMethod.CASH, detail!!.sale.payment.method)
  }

  @Test
  fun etbMinorUnitMath_andCashTenderValidator_useExactIntegerArithmetic() {
    assertEquals("ETB", CurrencyConfig.ETB.code)
    assertEquals(2, CurrencyConfig.ETB.fractionDigits)
    assertEquals(100L, CurrencyConfig.ETB.minorUnitsPerMajor)

    // Exact cash tender parsing & precision checks
    assertEquals(10_550L, CashTenderValidator.parseToMinorUnits("105.50").getOrNull())
    assertEquals(10_500L, CashTenderValidator.parseToMinorUnits("105").getOrNull())
    assertEquals(100_000L, CashTenderValidator.parseToMinorUnits("1,000").getOrNull())

    val tooManyDecimals = CashTenderValidator.validate("10.123", 1000L)
    assertTrue(tooManyDecimals is CashTenderValidationResult.Invalid)
    assertEquals(CashTenderError.INVALID_PRECISION, (tooManyDecimals as CashTenderValidationResult.Invalid).error)

    val negative = CashTenderValidator.validate("-5.00", 1000L)
    assertEquals(CashTenderError.NEGATIVE, (negative as CashTenderValidationResult.Invalid).error)

    val overflow = CashTenderValidator.validate("99999999999999999999", 1000L)
    assertEquals(CashTenderError.OVERFLOW, (overflow as CashTenderValidationResult.Invalid).error)

    val insufficient = CashTenderValidator.validate("9.99", 1000L)
    val invalidInsufficient = insufficient as CashTenderValidationResult.Invalid
    assertEquals(CashTenderError.INSUFFICIENT, invalidInsufficient.error)
    assertEquals(1L, invalidInsufficient.shortfallMinor)

    val valid = CashTenderValidator.validate("20.00", 1250L)
    assertTrue(valid is CashTenderValidationResult.Valid)
    assertEquals(750L, (valid as CashTenderValidationResult.Valid).changeDueMinor)

    // Unconfigured tax fails closed; configured tax calculates exact santim with largest-remainder
    val lines = listOf(
      FinancialLineInput("l1", unitPriceMinor = 333L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = true),
      FinancialLineInput("l2", unitPriceMinor = 333L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = true),
      FinancialLineInput("l3", unitPriceMinor = 334L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = true),
    )
    val unconfigured = FinancialEngine.calculateOrder(
      lines = lines,
      currencyConfig = CurrencyConfig.ETB,
      discount = DiscountSpec.None,
      taxConfiguration = TaxConfiguration.Unconfigured,
    )
    assertTrue(unconfigured is FinancialCalculationResult.Success)
    assertNull((unconfigured as FinancialCalculationResult.Success).breakdown.taxAmountMinor)

    val configured = FinancialEngine.calculateOrder(
      lines = lines,
      currencyConfig = CurrencyConfig.ETB,
      discount = DiscountSpec.None,
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = true,
        roundingMode = FinancialRoundingMode.HALF_UP,
        label = "VAT",
      ),
    )
    assertTrue(configured is FinancialCalculationResult.Success)
    val breakdown = (configured as FinancialCalculationResult.Success).breakdown
    assertEquals(1000L, breakdown.subtotalMinor)
    assertEquals(150L, breakdown.taxAmountMinor)
    assertEquals(1150L, breakdown.grandTotalMinor)
    assertEquals(150L, breakdown.lineBreakdowns.sumOf { it.taxAllocationMinor })

    // Mixed taxable + exempt fixed discount with applyAfterDiscount=true fails closed
    val mixed = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("t1", unitPriceMinor = 500L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("e1", unitPriceMinor = 500L, quantity = 1, currencyCode = "ETB", isTaxable = false, discountEligible = true),
      ),
      currencyConfig = CurrencyConfig.ETB,
      discount = DiscountSpec.FixedMinor(100L),
      taxConfiguration = TaxConfiguration.Configured(rateBasisPoints = 1500, mode = TaxMode.EXCLUSIVE),
    )
    assertTrue(mixed is FinancialCalculationResult.Failure)
    assertEquals(
      FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION,
      (mixed as FinancialCalculationResult.Failure).error,
    )
  }

  @Test
  fun saleSyncPayload_preservesCurrentWireCodeAndExactMinorUnitsPendingContractApproval() {
    val sale = FinalizedSale(
      saleId = "sale_wire_1",
      idempotencyKey = "idem_wire_1",
      localReference = "KJ-LOC-261221-1234ABCD",
      businessId = bizA,
      cashierId = "CASH-01",
      cashierDisplayName = "Mina",
      sessionSource = SessionSource.OWNER_AUTHENTICATED,
      createdAtEpochMs = fixedNow,
      currencyConfig = CurrencyConfig.ETB,
      subtotalMinor = 2500L,
      discountAmountMinor = 0L,
      discountLabel = null,
      taxableBaseMinor = 2500L,
      taxAmountMinor = 0L,
      taxMode = null,
      taxRateBasisPoints = null,
      taxLabel = null,
      grandTotalMinor = 2500L,
      roundingMode = FinancialRoundingMode.HALF_UP,
      saleStatus = SaleStatus.PENDING_OWNER_SYNC,
      syncStatus = SyncOutboxStatus.PENDING,
      isProvisionalReference = true,
      receiptCreatedAtEpochMs = fixedNow,
      items = listOf(
        FinalizedSaleItem(
          saleItemId = "sale_wire_1-000",
          saleId = "sale_wire_1",
          businessId = bizA,
          productId = "prod_1",
          productNameSnapshot = "Burger",
          productCodeSnapshot = null,
          categoryNameSnapshot = "Food",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = 2500L,
          lineSubtotalMinor = 2500L,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = 2500L,
          isTaxable = true,
        ),
      ),
      payment = FinalizedPayment(
        paymentId = "pay_wire_1",
        saleId = "sale_wire_1",
        businessId = bizA,
        method = PaymentMethod.CASH,
        amountDueMinor = 2500L,
        amountReceivedMinor = 3000L,
        changeDueMinor = 500L,
        currencyCode = "ETB",
        paymentStatus = PaymentStatus.COMPLETED_LOCAL,
        localPaymentReference = "KJ-LOC-261221-1234ABCD-PAY1",
        providerReference = null,
        createdAtEpochMs = fixedNow,
      ),
    )

    val payload = SaleSyncPayload.fromFinalizedSale(outboxId = "outbox_1", sale = sale)
    // Wire code intentionally remains unchanged ("CASH") until formal shared contract approval.
    assertEquals("CASH", payload.paymentMethodCode)
    assertEquals("cash", OwnerPaymentMethodCodec.toOwnerWireCodeOrNull(sale.payment.method))
    assertEquals("ETB", payload.currencyCode)
    assertEquals(2, payload.currencyFractionDigits)
    assertEquals(2500L, payload.grandTotalMinor)
    assertEquals(500L, payload.paymentChangeDueMinor)
    assertNull(payload.items.single().productCodeSnapshot)
  }

  @Test
  fun identifiersRetryPolicyAndPairingRevocation_matchDocumentedInvariants() {
    val ref = LocalTransactionReference.generate(fixedNow)
    assertTrue("Unexpected local reference format: $ref", Regex("^KJ-LOC-\\d{6}-[0-9A-F]{8}$").matches(ref))

    // Cashier ID validator rules (2..24 chars, alphanumeric start)
    assertNull(LoginInputValidator.validateCashierId("CASH-01"))
    assertNull(LoginInputValidator.validateCashierId("a1"))
    assertEquals(LoginValidationError.EMPTY_CASHIER_ID, LoginInputValidator.validateCashierId("   "))
    assertEquals(LoginValidationError.INVALID_CASHIER_ID, LoginInputValidator.validateCashierId("A"))
    assertEquals(LoginValidationError.INVALID_CASHIER_ID, LoginInputValidator.validateCashierId("-BAD"))
    assertEquals(LoginValidationError.INVALID_CASHIER_ID, LoginInputValidator.validateCashierId("A".repeat(25)))

    // Bounded exponential backoff (no floating-point)
    val policy = SyncRetryPolicy()
    assertEquals(5, policy.maxAttempts)
    assertEquals(20, policy.batchSize)
    assertEquals(30_000L, policy.backoffDelayMs(1))
    assertEquals(60_000L, policy.backoffDelayMs(2))
    assertEquals(120_000L, policy.backoffDelayMs(3))
    assertEquals(240_000L, policy.backoffDelayMs(4))
    assertEquals(480_000L, policy.backoffDelayMs(5))
    assertEquals(900_000L, policy.backoffDelayMs(10))
    assertFalse(policy.isRetryAllowed(5))

    // Pairing revocation & business mismatch fail closed
    val session = CashierSession(
      sessionId = "sess_1",
      cashierId = "CASH-01",
      displayName = "Mina",
      businessId = bizA,
      role = "CASHIER",
      source = SessionSource.OWNER_AUTHENTICATED,
      authenticatedAtEpochMs = fixedNow,
      expiresAtEpochMs = fixedNow + 60_000L,
    )
    val revokedPairing = OwnerPairingRecord(
      pairedBusinessId = bizA,
      pairedOwnerId = "owner_1",
      pairedAtEpochMs = fixedNow - 10_000L,
      lastVerifiedEpochMs = fixedNow - 5_000L,
      expiresAtEpochMs = fixedNow + 60_000L,
      verificationStatus = BusinessVerificationStatus.VERIFIED,
      isRevoked = true,
    )
    val revokedCheck = BusinessIdentityVerifier.verifyForSync(session, revokedPairing, fixedNow)
    assertTrue(revokedCheck is BusinessIdentityCheck.Rejected)
    assertEquals(OwnerConnectionStatus.PAIRING_REJECTED, (revokedCheck as BusinessIdentityCheck.Rejected).status)

    val expiredPairing = revokedPairing.copy(isRevoked = false, expiresAtEpochMs = fixedNow)
    val expiredCheck = BusinessIdentityVerifier.verifyForSync(session, expiredPairing, fixedNow)
    assertEquals(OwnerConnectionStatus.AUTH_EXPIRED, (expiredCheck as BusinessIdentityCheck.Rejected).status)

    val wrongBizPairing = revokedPairing.copy(isRevoked = false, pairedBusinessId = "biz_other")
    val mismatchCheck = BusinessIdentityVerifier.verifyForSync(session, wrongBizPairing, fixedNow)
    assertEquals(
      OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      (mismatchCheck as BusinessIdentityCheck.Rejected).status,
    )

    val validPairing = revokedPairing.copy(isRevoked = false)
    val verifiedCheck = BusinessIdentityVerifier.verifyForSync(session, validPairing, fixedNow)
    assertTrue(verifiedCheck is BusinessIdentityCheck.Verified)
  }

  @Test
  fun catalogEntities_preserveIsActiveAndIsTaxableRoundTrip() = runBlocking {
    val dao = database.catalogDao()
    dao.saveCatalogAtomically(
      categories = listOf(
        LocalProductCategoryEntity(
          id = "cat_1",
          businessId = bizA,
          name = "Drinks",
          sortOrder = 1,
          isActive = true,
          updatedAtEpochMs = fixedNow,
        ),
      ),
      products = listOf(
        LocalProductEntity(
          id = "p_taxable",
          businessId = bizA,
          categoryId = "cat_1",
          categoryName = "Drinks",
          name = "Coffee",
          code = "COF-1",
          barcode = null,
          description = null,
          unitPriceMinor = 5000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          isTaxable = true,
          updatedAtEpochMs = fixedNow,
        ),
        LocalProductEntity(
          id = "p_exempt",
          businessId = bizA,
          categoryId = "cat_1",
          categoryName = "Drinks",
          name = "Water",
          code = "WAT-1",
          barcode = null,
          description = null,
          unitPriceMinor = 2000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          isTaxable = false,
          updatedAtEpochMs = fixedNow,
        ),
        LocalProductEntity(
          id = "p_inactive",
          businessId = bizA,
          categoryId = "cat_1",
          categoryName = "Drinks",
          name = "Archived Tea",
          code = "TEA-0",
          barcode = null,
          description = null,
          unitPriceMinor = 1500L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = false,
          trackStock = false,
          stockQuantity = null,
          isTaxable = true,
          updatedAtEpochMs = fixedNow,
        ),
      ),
    )

    val active = dao.observeProducts(
      businessId = bizA,
      categoryId = null,
      query = "",
      availableOnly = false,
      limit = 50,
    ).first()
    assertEquals(2, active.size)
    assertTrue(active.first { it.id == "p_taxable" }.isTaxable)
    assertFalse(active.first { it.id == "p_exempt" }.isTaxable)
  }

  private suspend fun insertSyntheticSale(
    saleId: String,
    localReference: String,
    rawPaymentMethod: String,
    idx: Int,
  ) {
    val saleDao = database.saleDao()
    saleDao.insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem_$saleId",
        localReference = localReference,
        businessId = bizA,
        cashierId = "CASH-01",
        cashierDisplayName = "Mina",
        sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        createdAtEpochMs = fixedNow + idx,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = 1000L,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = 1000L,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = null,
        taxLabel = null,
        grandTotalMinor = 1000L,
        roundingMode = FinancialRoundingMode.HALF_UP.name,
        saleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
        syncStatus = SyncOutboxStatus.PENDING.name,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = fixedNow + idx,
      ),
    )
    saleDao.insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "$saleId-000",
          saleId = saleId,
          businessId = bizA,
          productId = "prod_1",
          productNameSnapshot = "Item $idx",
          productCodeSnapshot = null,
          categoryNameSnapshot = "Food",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = 1000L,
          lineSubtotalMinor = 1000L,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = 1000L,
          isTaxable = true,
        ),
      ),
    )
    saleDao.insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_$saleId",
        saleId = saleId,
        businessId = bizA,
        method = rawPaymentMethod,
        amountDueMinor = 1000L,
        amountReceivedMinor = 1000L,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = PaymentStatus.COMPLETED_LOCAL.name,
        localPaymentReference = "$localReference-PAY1",
        providerReference = null,
        createdAtEpochMs = fixedNow + idx,
      ),
    )
    saleDao.insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "outbox_$saleId",
        businessId = bizA,
        entityType = "SALE",
        entityId = saleId,
        idempotencyKey = "idem_$saleId",
        operationType = "SALE_CREATE",
        payloadSummary = "Synthetic compat test",
        status = SyncOutboxStatus.PENDING.name,
        attemptCount = 0,
        createdAtEpochMs = fixedNow + idx,
        updatedAtEpochMs = fixedNow + idx,
      ),
    )
  }
}

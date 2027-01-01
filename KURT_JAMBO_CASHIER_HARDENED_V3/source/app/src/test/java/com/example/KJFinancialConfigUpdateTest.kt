package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryFinancialConfigStorage
import com.example.data.security.KeystoreFinancialConfigStorage
import com.example.data.security.OwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.SecureFrameEnvelopeDto
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.finance.TaxPolicy
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRunResult
import com.example.ui.checkout.CheckoutViewModel
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFinancialConfigUpdateTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val bizA = "biz_kj_fin_a"
  private val bizB = "biz_kj_fin_b"
  private val fixedNow = 1_766_500_000_000L

  private val ownerSessionA = CashierSession(
    sessionId = "sess_fin_a",
    cashierId = "CASH-01",
    displayName = "Dawit Abebe",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow - 60_000L,
    expiresAtEpochMs = fixedNow + 3_600_000L,
  )

  private class InMemoryPairingStorage(initial: OwnerPairingSnapshot = OwnerPairingSnapshot()) : OwnerPairingStorage {
    private var snapshot = initial
    override fun load(): OwnerPairingSnapshot = snapshot
    override fun save(snapshot: OwnerPairingSnapshot) { this.snapshot = snapshot }
    override fun clearPairingKeepMetadata() {
      snapshot = snapshot.copy(pairingRecord = null, connectionToken = null)
    }
    override fun clearAll() { snapshot = OwnerPairingSnapshot() }
  }

  private fun verifiedPairingSnapshot(businessId: String = bizA): OwnerPairingSnapshot =
    OwnerPairingSnapshot(
      pairingRecord = OwnerPairingRecord(
        pairedBusinessId = businessId,
        pairedBusinessName = "Kurt & Jambo",
        pairedOwnerId = "owner_fin_1",
        pairedAtEpochMs = fixedNow - 10_000L,
        lastVerifiedEpochMs = fixedNow - 5_000L,
        verificationStatus = BusinessVerificationStatus.VERIFIED,
        isRevoked = false,
      ),
      connectionToken = "lan_v2_token",
    )

  private fun baseCatalogJson(
    businessId: String = bizA,
    serverPubKey: String = "pub_key_test",
    taxRate: Double = 0.0,
    currencyCode: String = "ETB",
    currencySymbol: String = "Br",
    productPrice: Double = 400.0,
    extra: JSONObject.() -> Unit = {},
  ): String = JSONObject().apply {
    put("businessId", businessId)
    put("businessNameEnglish", "Kurt & Jambo")
    put("serverPublicKey", serverPubKey)
    put("taxRate", taxRate)
    put("currencyCode", currencyCode)
    put("currencySymbol", currencySymbol)
    put("timestamp", fixedNow)
    put(
      "categories",
      JSONArray().put(
        JSONObject().apply {
          put("id", "cat_food")
          put("englishName", "Food")
          put("displayOrder", 0)
        },
      ),
    )
    put(
      "products",
      JSONArray().put(
        JSONObject().apply {
          put("id", "prod_burger")
          put("nameEnglish", "Burger")
          put("categoryId", "cat_food")
          put("price", productPrice)
          put("stockQty", 25.0)
          put("unit", "PIECE")
          put("isWeightBased", false)
        },
      ),
    )
    extra()
  }.toString()

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  // ---------------------------------------------------------------------------
  // 1. Catalog wire parsing & validation for all 10 Owner financial fields
  // ---------------------------------------------------------------------------

  @Test
  fun parseAllTenOwnerFields_configuredExclusive_success() {
    val json = baseCatalogJson(taxRate = 0.15, currencyCode = "ETB", currencySymbol = "Br") {
      put("taxPolicy", "CONFIGURED")
      put("discountPolicy", "MANUAL_OWNER_ONLY")
      put("roundingMode", "HALF_UP")
      put("currencyFractionDigits", 2)
      put("taxMode", "EXCLUSIVE")
      put("taxRateBasisPoints", 1500)
      put("taxCalculationMode", "AFTER_DISCOUNT")
      put("financialConfigComplete", true)
    }

    val dto = OwnerV2JsonCodec.decodeCatalogResponse(json)
    assertNotNull(dto)
    dto!!
    assertEquals("CONFIGURED", dto.taxPolicy)
    assertEquals("MANUAL_OWNER_ONLY", dto.discountPolicy)
    assertEquals("HALF_UP", dto.roundingMode)
    assertEquals(2, dto.currencyFractionDigits)
    assertEquals("EXCLUSIVE", dto.taxMode)
    assertEquals(1500, dto.taxRateBasisPoints)
    assertEquals("AFTER_DISCOUNT", dto.taxCalculationMode)
    assertEquals(true, dto.financialConfigComplete)
    assertEquals("ETB", dto.currencyCode)
    assertEquals("Br", dto.currencySymbol)

    val config = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = dto.businessId,
      currencyCode = dto.currencyCode,
      currencySymbol = dto.currencySymbol,
      currencyFractionDigits = dto.currencyFractionDigits,
      taxPolicyRaw = dto.taxPolicy,
      discountPolicyRaw = dto.discountPolicy,
      roundingModeRaw = dto.roundingMode,
      taxModeRaw = dto.taxMode,
      taxRateBasisPoints = dto.taxRateBasisPoints,
      taxCalculationModeRaw = dto.taxCalculationMode,
      financialConfigCompleteRaw = dto.financialConfigComplete,
      legacyTaxRate = dto.taxRate,
      updatedAtEpochMs = fixedNow,
    )
    assertNotNull(config)
    assertTrue(config!!.isCompleteForCheckout)
    assertEquals(TaxPolicy.CONFIGURED, config.taxPolicy)
    assertEquals(FinancialRoundingMode.HALF_UP, config.roundingMode)
    assertEquals(CurrencyConfig("ETB", 2), config.currencyConfig)
    val tax = config.toTaxConfiguration() as TaxConfiguration.Configured
    assertEquals(1500, tax.rateBasisPoints)
    assertEquals(TaxMode.EXCLUSIVE, tax.mode)
    assertTrue(tax.applyAfterDiscount)
    assertEquals(FinancialRoundingMode.HALF_UP, tax.roundingMode)
  }

  @Test
  fun parseZeroTaxPolicy_completeTrue_unlocksCheckoutWithZeroRate() {
    val json = baseCatalogJson(taxRate = 0.0, currencyCode = "ETB", currencySymbol = "Br") {
      put("taxPolicy", "ZERO_TAX")
      put("discountPolicy", "NONE")
      put("roundingMode", "HALF_UP")
      put("currencyFractionDigits", 2)
      put("taxMode", JSONObject.NULL)
      put("taxRateBasisPoints", 0)
      put("taxCalculationMode", "NONE")
      put("financialConfigComplete", true)
    }

    val dto = OwnerV2JsonCodec.decodeCatalogResponse(json)!!
    val config = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = dto.businessId,
      currencyCode = dto.currencyCode,
      currencySymbol = dto.currencySymbol,
      currencyFractionDigits = dto.currencyFractionDigits,
      taxPolicyRaw = dto.taxPolicy,
      discountPolicyRaw = dto.discountPolicy,
      roundingModeRaw = dto.roundingMode,
      taxModeRaw = dto.taxMode,
      taxRateBasisPoints = dto.taxRateBasisPoints,
      taxCalculationModeRaw = dto.taxCalculationMode,
      financialConfigCompleteRaw = dto.financialConfigComplete,
      legacyTaxRate = dto.taxRate,
      updatedAtEpochMs = fixedNow,
    )!!

    assertTrue(config.isCompleteForCheckout)
    assertEquals(TaxPolicy.ZERO_TAX, config.taxPolicy)
    assertEquals(TaxConfiguration.ZeroTax, config.toTaxConfiguration())
  }

  @Test
  fun parseLegacyPayloadWithoutNewFields_returnsNull_remainsFailClosed() {
    val json = baseCatalogJson(taxRate = 0.15)
    val dto = OwnerV2JsonCodec.decodeCatalogResponse(json)!!
    val config = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = dto.businessId,
      currencyCode = dto.currencyCode,
      currencySymbol = dto.currencySymbol,
      currencyFractionDigits = dto.currencyFractionDigits,
      taxPolicyRaw = dto.taxPolicy,
      discountPolicyRaw = dto.discountPolicy,
      roundingModeRaw = dto.roundingMode,
      taxModeRaw = dto.taxMode,
      taxRateBasisPoints = dto.taxRateBasisPoints,
      taxCalculationModeRaw = dto.taxCalculationMode,
      financialConfigCompleteRaw = dto.financialConfigComplete,
      legacyTaxRate = dto.taxRate,
      updatedAtEpochMs = fixedNow,
    )
    assertNull(config)
  }

  @Test
  fun parseInvalidOrIncompleteConfigs_alwaysFailClosed() {
    // 1. financialConfigComplete = false
    val incomplete = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "CONFIGURED", discountPolicyRaw = null, roundingModeRaw = "HALF_UP",
      taxModeRaw = "EXCLUSIVE", taxRateBasisPoints = 1500, taxCalculationModeRaw = "AFTER_DISCOUNT",
      financialConfigCompleteRaw = false, legacyTaxRate = 0.15, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(incomplete.isCompleteForCheckout)
    assertEquals(TaxConfiguration.Unconfigured, incomplete.toTaxConfiguration())

    // 2. ZERO_TAX contradicting non-zero legacyTaxRate
    val contradictingZero = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "ZERO_TAX", discountPolicyRaw = null, roundingModeRaw = "HALF_UP",
      taxModeRaw = null, taxRateBasisPoints = 0, taxCalculationModeRaw = null,
      financialConfigCompleteRaw = true, legacyTaxRate = 0.15, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(contradictingZero.isCompleteForCheckout)
    assertEquals(TaxConfiguration.Unconfigured, contradictingZero.toTaxConfiguration())

    // 3. CONFIGURED contradicting taxRate (0.10) vs taxRateBasisPoints (1500)
    val contradictingBps = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "CONFIGURED", discountPolicyRaw = null, roundingModeRaw = "HALF_UP",
      taxModeRaw = "EXCLUSIVE", taxRateBasisPoints = 1500, taxCalculationModeRaw = "AFTER_DISCOUNT",
      financialConfigCompleteRaw = true, legacyTaxRate = 0.10, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(contradictingBps.isCompleteForCheckout)

    // 4. CONFIGURED missing taxMode
    val missingMode = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "CONFIGURED", discountPolicyRaw = null, roundingModeRaw = "HALF_UP",
      taxModeRaw = null, taxRateBasisPoints = 1500, taxCalculationModeRaw = "AFTER_DISCOUNT",
      financialConfigCompleteRaw = true, legacyTaxRate = 0.15, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(missingMode.isCompleteForCheckout)

    // 5. Invalid roundingMode
    val badRounding = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "ZERO_TAX", discountPolicyRaw = null, roundingModeRaw = "UNKNOWN_MODE",
      taxModeRaw = null, taxRateBasisPoints = 0, taxCalculationModeRaw = null,
      financialConfigCompleteRaw = true, legacyTaxRate = 0.0, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(badRounding.isCompleteForCheckout)

    // 6. Unknown taxCalculationMode
    val badCalcMode = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = bizA, currencyCode = "ETB", currencySymbol = "Br", currencyFractionDigits = 2,
      taxPolicyRaw = "CONFIGURED", discountPolicyRaw = null, roundingModeRaw = "HALF_UP",
      taxModeRaw = "EXCLUSIVE", taxRateBasisPoints = 1500, taxCalculationModeRaw = "MYSTERY_MODE",
      financialConfigCompleteRaw = true, legacyTaxRate = 0.15, updatedAtEpochMs = fixedNow,
    )!!
    assertFalse(badCalcMode.isCompleteForCheckout)

    // 7. Out-of-range currencyFractionDigits rejected by JSON codec
    val badFdJson = baseCatalogJson {
      put("currencyFractionDigits", 9)
      put("taxPolicy", "ZERO_TAX")
      put("financialConfigComplete", true)
    }
    assertNull(OwnerV2JsonCodec.decodeCatalogResponse(badFdJson))

    // 8. Non-boolean financialConfigComplete rejected by JSON codec
    val badFlagJson = baseCatalogJson {
      put("taxPolicy", "ZERO_TAX")
      put("financialConfigComplete", "maybe")
    }
    assertNull(OwnerV2JsonCodec.decodeCatalogResponse(badFlagJson))
  }

  // ---------------------------------------------------------------------------
  // 2. Persistence & business isolation
  // ---------------------------------------------------------------------------

  @Test
  fun financialConfigStorage_persistsPerBusinessAndIsolates() {
    val storage = InMemoryFinancialConfigStorage()
    val cfgA = AuthoritativeFinancialConfig(
      businessId = bizA,
      currencyCode = "ETB",
      currencySymbol = "Br",
      currencyFractionDigits = 2,
      taxPolicy = TaxPolicy.ZERO_TAX,
      roundingMode = FinancialRoundingMode.HALF_UP,
      taxRateBasisPoints = 0,
      financialConfigComplete = true,
      updatedAtEpochMs = fixedNow,
    )
    val cfgB = AuthoritativeFinancialConfig(
      businessId = bizB,
      currencyCode = "USD",
      currencySymbol = "$",
      currencyFractionDigits = 2,
      taxPolicy = TaxPolicy.CONFIGURED,
      roundingMode = FinancialRoundingMode.HALF_UP,
      taxMode = TaxMode.INCLUSIVE,
      taxRateBasisPoints = 825,
      taxCalculationMode = "AFTER_DISCOUNT",
      financialConfigComplete = true,
      updatedAtEpochMs = fixedNow,
    )

    storage.save(cfgA)
    storage.save(cfgB)

    assertEquals(cfgA, storage.load(bizA))
    assertEquals(cfgB, storage.load(bizB))
    assertNull(storage.load("biz_other"))

    storage.clear(bizA)
    assertNull(storage.load(bizA))
    assertEquals(cfgB, storage.load(bizB))

    // Also verify KeystoreFinancialConfigStorage gracefully handles Robolectric environment
    val ksStorage = KeystoreFinancialConfigStorage(context)
    ksStorage.clear(bizA)
    assertNull(ksStorage.load(bizA))
  }

  // ---------------------------------------------------------------------------
  // 3. Coordinator sync -> RoomCartRepository unlock, restart persistence, revert
  // ---------------------------------------------------------------------------

  @Test
  fun catalogSync_appliesZeroTax_unlocksCheckout_persistsAcrossRestart_andRevertsWhenIncomplete() = runBlocking {
    val storage = InMemoryFinancialConfigStorage()
    val catalogRepo = RoomCatalogRepository(db.catalogDao())
    val cartRepo = RoomCartRepository(
      cartDao = db.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
      financialConfigStorage = storage,
    )
    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )

    cartRepo.bindBusiness(bizA)
    val product = CatalogProduct(
      id = "prod_burger",
      businessId = bizA,
      categoryId = "cat_food",
      categoryName = "Food",
      name = "Burger",
      unitPriceMinor = 40_000L, // 400.00 ETB
      currencyCode = "ETB",
      isTaxable = true,
    )
    cartRepo.addConfiguredProduct(product, bizA, quantity = 2, selectedOptions = emptyList())
    assertFalse("Should start blocked before Owner config", cartRepo.snapshot.value.canProceedToCheckout)

    val configToReturn = AtomicReference(
      AuthoritativeFinancialConfig(
        businessId = bizA,
        currencyCode = "ETB",
        currencySymbol = "Br",
        currencyFractionDigits = 2,
        taxPolicy = TaxPolicy.ZERO_TAX,
        discountPolicy = "NONE",
        roundingMode = FinancialRoundingMode.HALF_UP,
        taxRateBasisPoints = 0,
        financialConfigComplete = true,
        updatedAtEpochMs = fixedNow,
      ),
    )

    val transport = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.Accepted("ref", fixedNow)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizA,
            categories = listOf(CatalogCategory("cat_food", bizA, "Food", 0, true)),
            products = listOf(product.copy(isTaxable = configToReturn.get().taxPolicy == TaxPolicy.CONFIGURED)),
            serverTimestampEpochMs = fixedNow,
            financialConfig = configToReturn.get(),
          ),
        )
    }

    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = InMemoryPairingStorage(verifiedPairingSnapshot(bizA)),
      syncTransport = transport,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
      financialConfigStorage = storage,
      onFinancialConfigUpdated = { cfg ->
        cartRepo.applyFinancialConfig(
          businessId = cfg.businessId,
          currencyConfig = cfg.currencyConfig,
          taxConfiguration = cfg.toTaxConfiguration(),
          roundingMode = cfg.roundingMode,
          currencySymbol = cfg.currencySymbol,
        )
      },
    )

    // Pre-existing historical sale & pending outbox must survive catalog financial config refresh
    db.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "hist_sale_1",
        idempotencyKey = "idem_hist_1",
        localReference = "KJ-HIST-1",
        businessId = bizA,
        cashierId = "CASH-01",
        cashierDisplayName = "Dawit",
        sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        createdAtEpochMs = fixedNow - 100_000L,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = 10_000L,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = 10_000L,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = 0,
        taxLabel = "Tax",
        grandTotalMinor = 10_000L,
        roundingMode = "HALF_UP",
        saleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
        syncStatus = SyncOutboxStatus.PENDING.name,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = fixedNow - 100_000L,
      ),
    )
    db.saleDao().insertSaleItems(
      listOf(
        com.example.data.local.LocalSaleItemEntity(
          saleItemId = "hist_sale_1-000",
          saleId = "hist_sale_1",
          businessId = bizA,
          productId = "prod_burger",
          productNameSnapshot = "Burger",
          productCodeSnapshot = null,
          categoryNameSnapshot = "Food",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = 10_000L,
          lineSubtotalMinor = 10_000L,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = 10_000L,
          isTaxable = false,
        ),
      ),
    )
    db.saleDao().insertPayment(
      com.example.data.local.LocalPaymentEntity(
        paymentId = "pay_hist_1",
        saleId = "hist_sale_1",
        businessId = bizA,
        method = PaymentMethod.CASH.code,
        amountDueMinor = 10_000L,
        amountReceivedMinor = 10_000L,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = com.example.domain.payment.PaymentStatus.COMPLETED_LOCAL.name,
        localPaymentReference = "KJ-HIST-1-PAY1",
        providerReference = null,
        createdAtEpochMs = fixedNow - 100_000L,
      ),
    )
    db.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "out_hist_1",
        businessId = bizA,
        entityType = "SALE",
        entityId = "hist_sale_1",
        idempotencyKey = "idem_hist_1",
        operationType = "UPLOAD_SALE",
        payloadSummary = "KJ-HIST-1",
        status = SyncOutboxStatus.PENDING.name,
        attemptCount = 0,
        createdAtEpochMs = fixedNow - 100_000L,
        updatedAtEpochMs = fixedNow - 100_000L,
      ),
    )

    val syncRes = coordinator.syncNow(ownerSessionA)
    assertTrue("Expected Completed, got $syncRes", syncRes is SyncRunResult.Completed)

    // Cart unlocked immediately without restart
    assertTrue(cartRepo.snapshot.value.canProceedToCheckout)
    assertEquals(TaxConfiguration.ZeroTax, cartRepo.snapshot.value.taxConfiguration)

    // Simulated restart: new RoomCartRepository loads persisted financial config from storage
    val restartedCartRepo = RoomCartRepository(
      cartDao = db.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
      financialConfigStorage = storage,
    )
    restartedCartRepo.bindBusiness(bizA)
    assertEquals(TaxConfiguration.ZeroTax, restartedCartRepo.snapshot.value.taxConfiguration)
    assertTrue(restartedCartRepo.snapshot.value.canProceedToCheckout)

    // Existing historical sale & outbox row untouched
    assertNotNull(db.saleDao().getSaleById(bizA, "hist_sale_1"))

    // Owner flips financialConfigComplete = false -> cashier reverts to fail-closed
    configToReturn.set(configToReturn.get().copy(financialConfigComplete = false))
    val syncRevert = coordinator.syncNow(ownerSessionA)
    assertTrue(syncRevert is SyncRunResult.Completed)
    assertFalse(cartRepo.snapshot.value.canProceedToCheckout)
    assertEquals(TaxConfiguration.Unconfigured, cartRepo.snapshot.value.taxConfiguration)

    // Business mismatch inside payload.financialConfig is rejected
    configToReturn.set(configToReturn.get().copy(businessId = bizB, financialConfigComplete = true))
    val syncMismatch = coordinator.syncNow(ownerSessionA)
    assertTrue(syncMismatch is SyncRunResult.BusinessVerificationFailed)
  }

  // ---------------------------------------------------------------------------
  // 4. Configured tax (15% EXCLUSIVE / INCLUSIVE), HALF_UP rounding, precision
  // ---------------------------------------------------------------------------

  @Test
  fun configuredTax_exclusiveInclusiveHalfUpAndCurrencyPrecision() = runBlocking {
    val storage = InMemoryFinancialConfigStorage()
    val cartRepo = RoomCartRepository(
      cartDao = db.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
      financialConfigStorage = storage,
    )
    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )

    // 15% EXCLUSIVE with HALF_UP rounding on tie:
    // Unit price = 100 minor (1.00 ETB), qty = 1 -> subtotal = 100, 15% = 15
    // Unit price = 10 minor (0.10 ETB), qty = 1 -> 10 * 1500 / 10000 = 1.5 -> HALF_UP = 2
    val exclusiveCfg = AuthoritativeFinancialConfig(
      businessId = bizA,
      currencyCode = "ETB",
      currencySymbol = "Br",
      currencyFractionDigits = 2,
      taxPolicy = TaxPolicy.CONFIGURED,
      roundingMode = FinancialRoundingMode.HALF_UP,
      taxMode = TaxMode.EXCLUSIVE,
      taxRateBasisPoints = 1500,
      taxCalculationMode = "AFTER_DISCOUNT",
      financialConfigComplete = true,
      updatedAtEpochMs = fixedNow,
    )
    storage.save(exclusiveCfg)
    cartRepo.bindBusiness(bizA)

    val tinyItem = CatalogProduct(
      id = "prod_tiny",
      businessId = bizA,
      categoryId = "cat_misc",
      categoryName = "Misc",
      name = "Mint",
      unitPriceMinor = 10L,
      currencyCode = "ETB",
      isTaxable = true,
    )
    cartRepo.addConfiguredProduct(tinyItem, bizA, quantity = 1, selectedOptions = emptyList())
    val exBreakdown = (cartRepo.snapshot.value.financialResult as FinancialCalculationResult.Success).breakdown
    assertEquals(10L, exBreakdown.subtotalMinor)
    assertEquals(2L, exBreakdown.taxAmountMinor) // 1.5 rounded HALF_UP -> 2
    assertEquals(12L, exBreakdown.grandTotalMinor)
    assertEquals(FinancialRoundingMode.HALF_UP, exBreakdown.roundingModeUsed)

    val finalized = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_tax_ex_1",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = cartRepo.snapshot.value.items,
        currencyConfig = exclusiveCfg.currencyConfig,
        taxConfiguration = exclusiveCfg.toTaxConfiguration(),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 20L,
        expectedBreakdown = exBreakdown,
        roundingMode = exclusiveCfg.roundingMode,
      ),
    )
    assertTrue(finalized is SaleFinalizationResult.Success)
    val exSale = (finalized as SaleFinalizationResult.Success).sale
    assertEquals(1500, exSale.taxRateBasisPoints)
    assertEquals(TaxMode.EXCLUSIVE, exSale.taxMode)
    assertEquals(12L, exSale.grandTotalMinor)
    assertEquals(8L, exSale.payment.changeDueMinor)

    // 15% INCLUSIVE: price 11500 (115.00), qty = 2 -> gross = 23000, tax = 3000, grand total = 23000
    val inclusiveCfg = exclusiveCfg.copy(taxMode = TaxMode.INCLUSIVE)
    val inclusiveCalc = FinancialEngine.calculateOrder(
      lines = listOf(
        com.example.domain.finance.FinancialLineInput("l1", 11_500L, 2, "ETB", isTaxable = true),
      ),
      currencyConfig = inclusiveCfg.currencyConfig,
      taxConfiguration = inclusiveCfg.toTaxConfiguration(),
      defaultRoundingMode = FinancialRoundingMode.HALF_UP,
    ) as FinancialCalculationResult.Success
    assertEquals(23_000L, inclusiveCalc.breakdown.subtotalMinor)
    assertEquals(3_000L, inclusiveCalc.breakdown.taxAmountMinor)
    assertEquals(23_000L, inclusiveCalc.breakdown.grandTotalMinor)

    // Currency precision formatting (0 digits and 3 digits)
    assertEquals("1,250", MoneyFormatter.formatMinorUnits(1250L, currencyConfig = CurrencyConfig("JPY", 0)))
    assertEquals("12.345", MoneyFormatter.formatMinorUnits(12_345L, currencyConfig = CurrencyConfig("BHD", 3)))
  }

  // ---------------------------------------------------------------------------
  // 5. CheckoutViewModel triggers onSaleCompleted exactly once per new sale
  // ---------------------------------------------------------------------------

  @Test
  fun checkoutViewModel_triggersAutoSyncOnNewSale_notOnDuplicateOrUnconfigured() = runTest {
    val testDispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(testDispatcher)
    try {
      val storage = InMemoryFinancialConfigStorage()
      val zeroTaxCfg = AuthoritativeFinancialConfig(
        businessId = bizA,
        currencyCode = "ETB",
        currencySymbol = "Br",
        currencyFractionDigits = 2,
        taxPolicy = TaxPolicy.ZERO_TAX,
        roundingMode = FinancialRoundingMode.HALF_UP,
        taxRateBasisPoints = 0,
        financialConfigComplete = true,
        updatedAtEpochMs = fixedNow,
      )
      storage.save(zeroTaxCfg)

      val cartRepo = RoomCartRepository(
        cartDao = db.cartDao(),
        ioDispatcher = testDispatcher,
        clockMs = { fixedNow },
        financialConfigStorage = storage,
      )
      val saleRepo = RoomSaleRepository(
        saleDao = db.saleDao(),
        cartRepository = cartRepo,
        ioDispatcher = testDispatcher,
        clockMs = { fixedNow },
      )
      cartRepo.bindBusiness(bizA)
      advanceUntilIdle()
      val product = CatalogProduct(
        id = "prod_pizza",
        businessId = bizA,
        categoryId = "cat_food",
        categoryName = "Food",
        name = "Pizza",
        unitPriceMinor = 55_000L,
        currencyCode = "ETB",
        isTaxable = false,
      )
      cartRepo.addConfiguredProduct(product, bizA, quantity = 3, selectedOptions = emptyList())
      advanceUntilIdle()

      val syncTriggers = AtomicInteger(0)
      val vm = CheckoutViewModel(
        cartRepository = cartRepo,
        saleFinalizer = saleRepo,
        activeSession = ownerSessionA,
        onSaleCompleted = { syncTriggers.incrementAndGet() },
      )
      advanceUntilIdle()

      vm.onCashInputChanged("2000")
      assertTrue(vm.uiState.value.canCompleteCashSale)
      vm.onCompleteCashSale()
      val deadline = System.currentTimeMillis() + 5_000L
      while (vm.uiState.value.completedSale == null && vm.uiState.value.finalizationError == null && System.currentTimeMillis() < deadline) {
        advanceUntilIdle()
        Thread.sleep(10)
      }

      val completed = vm.uiState.value.completedSale
      assertNotNull("Expected completed sale, error=${vm.uiState.value.finalizationError}", completed)
      assertEquals(165_000L, completed!!.grandTotalMinor)
      assertEquals(0L, completed.taxAmountMinor)
      assertEquals(35_000L, completed.payment.changeDueMinor)
      assertEquals("Auto-sync must trigger immediately after new sale", 1, syncTriggers.get())

      // Re-invoking on already-completed checkout must not trigger again
      vm.onCompleteCashSale()
      advanceUntilIdle()
      assertEquals(1, syncTriggers.get())

      // Fail-closed test: unconfigured sale finalization rejected
      val uncfgSale = saleRepo.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = "idem_uncfg_1",
          activeSession = ownerSessionA,
          activeBusinessId = bizA,
          cartItems = listOf(
            com.example.domain.cart.CartLineItem(
              lineId = "l_uncfg",
              cartId = "c_uncfg",
              businessId = bizA,
              productId = "prod_pizza",
              productName = "Pizza",
              categoryName = "Food",
              currencyCode = "ETB",
              capturedBasePriceMinor = 55_000L,
              quantity = 1,
            ),
          ),
          currencyConfig = CurrencyConfig.ETB,
          taxConfiguration = TaxConfiguration.Unconfigured,
          paymentMethod = PaymentMethod.CASH,
          cashReceivedMinor = 60_000L,
        ),
      )
      assertTrue(uncfgSale is SaleFinalizationResult.Failure)
      assertEquals(
        SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE,
        (uncfgSale as SaleFinalizationResult.Failure).reason,
      )
    } finally {
      Dispatchers.resetMain()
    }
  }

  // ---------------------------------------------------------------------------
  // 6. Full encrypted Owner v2 loopback: ZERO_TAX catalog -> checkout -> push
  // ---------------------------------------------------------------------------

  @Test
  fun endToEndOwnerV2Loopback_zeroTaxAndConfiguredTaxSync() = runBlocking {
    val serverKeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val serverPubB64 = LanV2SecureChannel.encodePublicKey(serverKeyPair.public)
    val receivedExpectedTaxRates = ConcurrentHashMap<String, Double>()
    val receivedTotals = ConcurrentHashMap<String, Double>()
    val serverTaxPolicy = AtomicReference("ZERO_TAX")
    val serverTaxRate = AtomicReference(0.0)
    val serverTaxBps = AtomicReference(0)
    val serverTaxMode = AtomicReference<String?>(null)

    val server = MiniOwnerV2Server(
      businessId = bizA,
      keyPair = serverKeyPair,
      clockMs = { fixedNow },
      catalogProvider = {
        baseCatalogJson(
          businessId = bizA,
          serverPubKey = serverPubB64,
          taxRate = serverTaxRate.get(),
          currencyCode = "ETB",
          currencySymbol = "Br",
          productPrice = 400.0,
        ) {
          put("taxPolicy", serverTaxPolicy.get())
          put("discountPolicy", "NONE")
          put("roundingMode", "HALF_UP")
          put("currencyFractionDigits", 2)
          if (serverTaxMode.get() != null) put("taxMode", serverTaxMode.get())
          put("taxRateBasisPoints", serverTaxBps.get())
          put("taxCalculationMode", "AFTER_DISCOUNT")
          put("financialConfigComplete", true)
        }
      },
      onTransactionReceived = { tx ->
        val id = tx.getString("id")
        if (tx.has("expectedTaxRate") && !tx.isNull("expectedTaxRate")) {
          receivedExpectedTaxRates[id] = tx.getDouble("expectedTaxRate")
        }
        receivedTotals[id] = tx.getDouble("total")
      },
    )
    server.start()

    try {
      val identityStore = InMemoryOwnerV2IdentityStore(initialDeviceId = "dev_fin_test_01")
      identityStore.saveConfig(
        OwnerV2ConnectionConfig(
          deviceId = "dev_fin_test_01",
          ownerHost = "127.0.0.1",
          ownerPort = server.port,
          businessId = bizA,
          businessName = "Kurt & Jambo",
          trustedOwnerPublicKey = serverPubB64,
          deviceStatus = OwnerV2DeviceStatus.APPROVED,
          lastPairedAtEpochMs = fixedNow,
        ),
      )
      server.registerApprovedDevice(
        "dev_fin_test_01",
        LanV2SecureChannel.encodePublicKey(identityStore.getOrCreateDeviceKeyPair().public),
      )

      val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow })
      val transport = LanV2OwnerSyncTransport(identityStore = identityStore, client = client, clockMs = { fixedNow })
      val storage = InMemoryFinancialConfigStorage()
      val catalogRepo = RoomCatalogRepository(db.catalogDao())
      val cartRepo = RoomCartRepository(
        cartDao = db.cartDao(),
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fixedNow },
        financialConfigStorage = storage,
      )
      val saleRepo = RoomSaleRepository(
        saleDao = db.saleDao(),
        cartRepository = cartRepo,
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fixedNow },
      )
      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = InMemoryPairingStorage(verifiedPairingSnapshot(bizA)),
        syncTransport = transport,
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fixedNow },
        financialConfigStorage = storage,
        onFinancialConfigUpdated = { cfg ->
          cartRepo.applyFinancialConfig(
            cfg.businessId,
            cfg.currencyConfig,
            cfg.toTaxConfiguration(),
            cfg.roundingMode,
            cfg.currencySymbol,
          )
        },
      )

      cartRepo.bindBusiness(bizA)

      // Phase A: Sync ZERO_TAX catalog -> sell qty=2 -> push automatically
      val syncA = coordinator.syncNow(ownerSessionA)
      assertTrue("Sync A failed: $syncA", syncA is SyncRunResult.Completed)
      val syncedProducts = catalogRepo.observeProducts(bizA, null, "", false).first()
      assertEquals(1, syncedProducts.size)
      assertFalse(syncedProducts.first().isTaxable)

      cartRepo.addConfiguredProduct(syncedProducts.first(), bizA, quantity = 2, selectedOptions = emptyList())
      assertTrue(cartRepo.snapshot.value.canProceedToCheckout)
      val saleA = (saleRepo.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = "idem_loop_zero",
          activeSession = ownerSessionA,
          activeBusinessId = bizA,
          cartItems = cartRepo.snapshot.value.items,
          currencyConfig = cartRepo.snapshot.value.currencyConfig,
          taxConfiguration = cartRepo.snapshot.value.taxConfiguration,
          paymentMethod = PaymentMethod.CASH,
          cashReceivedMinor = 100_000L,
          roundingMode = cartRepo.snapshot.value.roundingMode,
        ),
      ) as SaleFinalizationResult.Success).sale

      val pushA = coordinator.syncNow(ownerSessionA) as SyncRunResult.Completed
      assertEquals(1, pushA.acceptedCount)
      assertEquals(0.0, receivedExpectedTaxRates[saleA.saleId]!!, 0.0001)
      assertEquals(800.0, receivedTotals[saleA.saleId]!!, 0.0001)

      // Phase B: Owner updates to CONFIGURED 15% EXCLUSIVE -> sync -> sell qty=2 -> push
      serverTaxPolicy.set("CONFIGURED")
      serverTaxRate.set(0.15)
      serverTaxBps.set(1500)
      serverTaxMode.set("EXCLUSIVE")

      val syncB = coordinator.syncNow(ownerSessionA)
      assertTrue("Sync B failed: $syncB", syncB is SyncRunResult.Completed)
      val syncedProductsB = catalogRepo.observeProducts(bizA, null, "", false).first()
      assertTrue(syncedProductsB.first().isTaxable)

      cartRepo.addConfiguredProduct(syncedProductsB.first(), bizA, quantity = 2, selectedOptions = emptyList())
      val saleB = (saleRepo.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = "idem_loop_15",
          activeSession = ownerSessionA,
          activeBusinessId = bizA,
          cartItems = cartRepo.snapshot.value.items,
          currencyConfig = cartRepo.snapshot.value.currencyConfig,
          taxConfiguration = cartRepo.snapshot.value.taxConfiguration,
          paymentMethod = PaymentMethod.CASH,
          cashReceivedMinor = 100_000L,
          roundingMode = cartRepo.snapshot.value.roundingMode,
        ),
      ) as SaleFinalizationResult.Success).sale

      val pushB = coordinator.syncNow(ownerSessionA) as SyncRunResult.Completed
      assertEquals(1, pushB.acceptedCount)
      assertEquals(0.15, receivedExpectedTaxRates[saleB.saleId]!!, 0.0001)
      assertEquals(920.0, receivedTotals[saleB.saleId]!!, 0.0001)
    } finally {
      server.close()
    }
  }

  // Minimal loopback Owner LAN v2 server for financial-config sync verification
  private class MiniOwnerV2Server(
    val businessId: String,
    val keyPair: java.security.KeyPair,
    val clockMs: () -> Long,
    val catalogProvider: () -> String,
    val onTransactionReceived: (JSONObject) -> Unit,
  ) : AutoCloseable {
    val serverPublicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = serverSocket.localPort
    private val running = AtomicBoolean(true)
    private val executor = Executors.newCachedThreadPool()
    private val challenges = ConcurrentHashMap<String, java.security.KeyPair>()
    private val sessions = ConcurrentHashMap<String, SessionState>()
    private val approvedDevices = ConcurrentHashMap<String, String>()

    private data class SessionState(
      val deviceId: String,
      val keys: LanV2SecureChannel.SessionKeys,
      var nextSeq: Long = 1L,
    )

    fun registerApprovedDevice(deviceId: String, pubKeyB64: String) {
      approvedDevices[deviceId] = pubKeyB64
    }

    fun start() {
      executor.execute {
        while (running.get()) {
          val sock = try {
            serverSocket.accept()
          } catch (_: Exception) {
            break
          }
          executor.execute { handleSocket(sock) }
        }
      }
    }

    private fun handleSocket(socket: Socket) {
      socket.use { s ->
        runCatching {
          val rawIn = BufferedInputStream(s.getInputStream())
          val requestLine = readLineCrLf(rawIn) ?: return
          val path = requestLine.split(" ").getOrNull(1) ?: return
          var contentLength = 0
          while (true) {
            val line = readLineCrLf(rawIn) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
              contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
            }
          }
          val body = if (contentLength > 0) readExactBytes(rawIn, contentLength).toString(Charsets.UTF_8) else ""
          val out = s.getOutputStream()

          when (path) {
            "/api/v2/handshake/init" -> {
              val nonce = java.util.UUID.randomUUID().toString().replace("-", "")
              val eph = LanV2SecureChannel.generateEphemeralEcKeyPair()
              challenges[nonce] = eph
              val ephPubB64 = LanV2SecureChannel.encodePublicKey(eph.public)
              val now = clockMs()
              val sig = LanV2SecureChannel.signWithKey(
                keyPair.private,
                LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, businessId, ephPubB64),
              )
              val resp = JSONObject()
                .put("nonce", nonce)
                .put("serverTimestamp", now)
                .put("serverPublicKey", serverPublicKeyB64)
                .put("businessId", businessId)
                .put("businessName", "Kurt & Jambo")
                .put("serverSignature", sig)
                .put("protocolVersion", 2)
                .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
                .put("serverEphemeralPublicKey", ephPubB64)
                .put("serverEphemeralSignature", sig)
                .toString()
              writeHttpResponse(out, 200, "OK", resp)
            }

            "/api/v2/handshake/complete" -> {
              val req = JSONObject(body)
              val nonce = req.getString("challengeNonce")
              val deviceId = req.getString("deviceId")
              val biz = req.getString("businessId")
              val clientPub = req.getString("clientPublicKey")
              val clientEph = req.getString("clientEphemeralPublicKey")
              val serverEph = challenges.remove(nonce)!!
              val serverEphPub = LanV2SecureChannel.encodePublicKey(serverEph.public)
              val shared = LanV2SecureChannel.computeEcdhSharedSecret(serverEph.private, clientEph)
              val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphPub, clientEph)
              val hsSid = "HS-$nonce"
              val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", hsSid, deviceId, biz)
              val sessionId = "sess_${java.util.UUID.randomUUID().toString().replace("-", "")}"
              val trafficKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "TRAFFIC", sessionId, deviceId, biz)
              sessions[sessionId] = SessionState(deviceId, trafficKeys)
              val replyPlain = JSONObject()
                .put("authorized", true)
                .put("authToken", sessionId)
                .put("message", "Authorized")
                .toString()
              val replyEnv = LanV2SecureChannel.encryptFrame(
                keys = hsKeys,
                direction = LanV2SecureChannel.DIR_S2C,
                sessionId = hsSid,
                deviceId = deviceId,
                businessId = biz,
                endpoint = "/api/v2/handshake/complete",
                seq = 1L,
                plaintextJson = replyPlain,
              )
              writeHttpResponse(out, 200, "OK", OwnerV2JsonCodec.encodeSecureFrame(replyEnv))
            }

            "/api/v2/catalog" -> {
              val env = OwnerV2JsonCodec.decodeSecureFrame(body)!!
              val st = sessions[env.sessionId]!!
              LanV2SecureChannel.decryptFrame(st.keys, LanV2SecureChannel.DIR_C2S, "/api/v2/catalog", env)
              val respEnv = LanV2SecureChannel.encryptFrame(
                keys = st.keys,
                direction = LanV2SecureChannel.DIR_S2C,
                sessionId = env.sessionId,
                deviceId = st.deviceId,
                businessId = env.businessId,
                endpoint = "/api/v2/catalog",
                seq = st.nextSeq++,
                plaintextJson = catalogProvider(),
              )
              writeHttpResponse(out, 200, "OK", OwnerV2JsonCodec.encodeSecureFrame(respEnv))
            }

            "/api/v2/transactions/push" -> {
              val env = OwnerV2JsonCodec.decodeSecureFrame(body)!!
              val st = sessions[env.sessionId]!!
              val plain = LanV2SecureChannel.decryptFrame(
                st.keys,
                LanV2SecureChannel.DIR_C2S,
                "/api/v2/transactions/push",
                env,
              )
              val pushObj = JSONObject(plain)
              val txs = pushObj.getJSONArray("transactions")
              val ackIds = JSONArray()
              for (i in 0 until txs.length()) {
                val tx = txs.getJSONObject(i)
                onTransactionReceived(tx)
                ackIds.put(tx.getString("id"))
              }
              val respJson = JSONObject().apply {
                put("success", true)
                put("acknowledgedIds", ackIds)
                put("rejectedIds", JSONArray())
                put("rejectedReasons", JSONArray())
                put("serverTimestamp", clockMs())
                put("message", "OK")
              }.toString()
              val respEnv = LanV2SecureChannel.encryptFrame(
                keys = st.keys,
                direction = LanV2SecureChannel.DIR_S2C,
                sessionId = env.sessionId,
                deviceId = st.deviceId,
                businessId = env.businessId,
                endpoint = "/api/v2/transactions/push",
                seq = st.nextSeq++,
                plaintextJson = respJson,
              )
              writeHttpResponse(out, 200, "OK", OwnerV2JsonCodec.encodeSecureFrame(respEnv))
            }

            else -> writeHttpResponse(out, 404, "Not Found", "{}")
          }
        }
      }
    }

    private fun readLineCrLf(input: InputStream): String? {
      val buf = ByteArrayOutputStream()
      var prev = -1
      while (true) {
        val b = input.read()
        if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.US_ASCII.name())
        if (b == '\n'.code) {
          val bytes = buf.toByteArray()
          val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
          return String(bytes, 0, end, Charsets.US_ASCII)
        }
        buf.write(b)
        prev = b
      }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
      val out = ByteArray(count)
      var offset = 0
      while (offset < count) {
        val n = input.read(out, offset, count - offset)
        if (n < 0) break
        offset += n
      }
      return out
    }

    private fun writeHttpResponse(out: java.io.OutputStream, code: Int, reason: String, body: String) {
      val bytes = body.toByteArray(Charsets.UTF_8)
      val header = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
      out.write(header.toByteArray(Charsets.US_ASCII))
      out.write(bytes)
      out.flush()
    }

    override fun close() {
      running.set(false)
      runCatching { serverSocket.close() }
      executor.shutdownNow()
    }
  }
}

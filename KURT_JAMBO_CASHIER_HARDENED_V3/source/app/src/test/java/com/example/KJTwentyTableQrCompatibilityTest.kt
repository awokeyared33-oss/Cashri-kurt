package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrOrderingHttpServer
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.qr.WaiterHostConnectionConfig
import com.example.data.qr.WaiterRemoteClient
import com.example.data.qr.WaiterRemoteResult
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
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
import com.example.domain.finance.TaxConfiguration
import com.example.domain.qr.DiningTable
import com.example.domain.qr.QrApiErrorCodes
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.StaffRole
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncRunResult
import com.example.domain.sync.SyncedDiningTable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * End-to-end compatibility test suite for Owner-authoritative permanent TABLE 01..TABLE 20
 * QR synchronization over authenticated encrypted LAN v2, Keystore secret protection,
 * HMAC-SHA256 v1 validation, browser HTTP serving, Waiter table/order visibility,
 * idempotency, version rotation, and persistence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJTwentyTableQrCompatibilityTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tokenStorage: InMemoryQrTokenStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var qrRepo: QrOrderingRepository
  private lateinit var server: QrOrderingHttpServer
  private lateinit var waiterClient: WaiterRemoteClient

  private val bizId = "biz_kj_20tbl_01"
  private val otherBizId = "biz_other_99"
  private var fakeNowMs = 1_760_000_000_000L

  private fun ownerSession(): CashierSession = CashierSession(
    sessionId = "sess_owner_20tbl",
    cashierId = "csh_owner_01",
    displayName = "Owner Paired Cashier",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fakeNowMs,
    expiresAtEpochMs = fakeNowMs + 8 * 60 * 60 * 1000L,
    verifiedAtMs = fakeNowMs,
  )

  private fun verifiedPairing(): OwnerPairingRecord = OwnerPairingRecord(
    pairedBusinessId = bizId,
    pairedBusinessName = "Kurt & Jambo Restaurant",
    pairedOwnerId = "owner_20tbl",
    pairedAtEpochMs = fakeNowMs,
    lastVerifiedEpochMs = fakeNowMs,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )

  private fun buildTwentyOwnerTables(
    businessId: String = bizId,
    secretByTable: (Int) -> String = { idx ->
      QrCryptoHelper.base64UrlEncodeNoPad(ByteArray(32) { b -> ((idx * 17 + b * 31) and 0xFF).toByte() })
    },
    versionByTable: (Int) -> Int = { 1 },
    activeByTable: (Int) -> Boolean = { true },
    waiterByTable: (Int) -> String? = { idx -> if (idx % 2 == 0) "wtr_even" else null },
  ): List<SyncedDiningTable> = (1..20).map { idx ->
    val padded = idx.toString().padStart(2, '0')
    SyncedDiningTable(
      tableId = "tbl_perm_$padded",
      businessId = businessId,
      displayName = "TABLE $padded",
      zoneLabel = if (idx <= 10) "Main Hall" else "Patio",
      qrTokenSecret = secretByTable(idx),
      qrVersion = versionByTable(idx),
      isActive = activeByTable(idx),
      assignedWaiterId = waiterByTable(idx),
      createdAtEpochMs = fakeNowMs,
      updatedAtEpochMs = fakeNowMs,
    )
  }

  private fun tablesToWireJson(tables: List<SyncedDiningTable>): JSONArray {
    val arr = JSONArray()
    tables.forEach { t ->
      arr.put(
        JSONObject().apply {
          put("tableId", t.tableId)
          put("businessId", t.businessId)
          put("displayName", t.displayName)
          put("zoneLabel", t.zoneLabel)
          put("qrTokenSecret", t.qrTokenSecret)
          put("qrVersion", t.qrVersion)
          put("isActive", t.isActive)
          if (t.assignedWaiterId != null) put("assignedWaiterId", t.assignedWaiterId)
          put("createdAtEpochMs", t.createdAtEpochMs)
          put("updatedAtEpochMs", t.updatedAtEpochMs)
        },
      )
    }
    return arr
  }

  @Before
  fun setUp() = runBlocking {
    context = ApplicationProvider.getApplicationContext()
    coreDb = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.inMemoryDatabaseBuilder(context, KjQrOrderingDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    tokenStorage = InMemoryQrTokenStorage()
    catalogRepo = RoomCatalogRepository(coreDb.catalogDao())
    saleRepo = RoomSaleRepository(
      saleDao = coreDb.saleDao(),
      cartRepository = InMemoryCartRepository(taxConfiguration = TaxConfiguration.ZeroTax),
      clockMs = { fakeNowMs },
    )
    qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = tokenStorage,
      clockMs = { fakeNowMs },
    )
    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity(
          id = "cat_food",
          businessId = bizId,
          name = "Main Dishes",
          sortOrder = 1,
          isActive = true,
          updatedAtEpochMs = fakeNowMs,
        ),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "prod_tibs",
          businessId = bizId,
          categoryId = "cat_food",
          categoryName = "Main Dishes",
          name = "Special Tibs",
          code = "TBS-01",
          barcode = null,
          description = "Sizzling beef tibs",
          unitPriceMinor = 45000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = true,
          stockQuantity = 25,
          isTaxable = false,
          updatedAtEpochMs = fakeNowMs,
        ),
      ),
    )
    server = QrOrderingHttpServer(
      repository = qrRepo,
      businessIdProvider = { bizId },
      businessNameProvider = { "Kurt & Jambo Restaurant" to "ኩርት እና ጃምቦ" },
      clockMs = { fakeNowMs },
    )
    server.start(port = 0)
    waiterClient = WaiterRemoteClient(clockMs = { fakeNowMs })
  }

  @After
  fun tearDown() {
    server.stop()
    qrDb.close()
    coreDb.close()
  }

  @Test
  fun fullLanV2SyncReceives20Tables_ValidatesAll20QRs_RejectsInvalid_IdempotentAndWaiterVisible() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val idStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        deviceId = "dev_20tbl",
        ownerHost = "127.0.0.1",
        ownerPort = 0,
        businessId = bizId,
        trustedOwnerPublicKey = ownerPkB64,
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
    val pairingStorage = InMemoryOwnerPairingStorage().apply {
      save(OwnerPairingSnapshot(verifiedPairing(), "tok_v2"))
    }
    val versionStore = InMemoryOwnerV2CatalogVersionStore()
    val ownerTablesV1 = buildTwentyOwnerTables()
    val currentTables = AtomicReference(ownerTablesV1)
    val currentCatalogVer = AtomicReference(10L)
    val currentTablesVer = AtomicReference(1L)
    val ownerMode = AtomicReference("FULL")
    val lastCatalogReq = AtomicReference<JSONObject>()
    val catalogHits = AtomicInteger(0)

    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastNonce = AtomicReference<String>()
    val lastEph = AtomicReference<KeyPair>()
    val s2cSeq = AtomicInteger(0)

    val (mockOwner, ownerThread) = startMockOwnerServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastNonce, lastEph)) {
        if (path == "/api/v2/handshake/complete") s2cSeq.set(0)
        return@startMockOwnerServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      when (path) {
        "/api/v2/sync/state" -> {
          val stateResp = JSONObject().apply {
            put("businessId", bizId)
            put("catalogVersion", currentCatalogVer.get())
            put("productsVersion", 5L)
            put("categoriesVersion", 1L)
            put("imagesVersion", 0L)
            put("settingsVersion", 1L)
            put("tablesVersion", currentTablesVer.get())
            put("recoveryInProgress", false)
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), stateResp)
        }
        "/api/v2/catalog" -> {
          catalogHits.incrementAndGet()
          lastCatalogReq.set(req)
          val includeSecrets = req.optBoolean("includeQrSecrets", false)
          val respTables = if (includeSecrets) currentTables.get() else currentTables.get().map { it.copy(qrTokenSecret = null) }
          val catResp = if (ownerMode.get() == "UP_TO_DATE_TABLES_ONLY") {
            JSONObject().apply {
              put("businessId", bizId)
              put("serverPublicKey", ownerPkB64)
              put("serverTimestamp", fakeNowMs)
              put("catalogVersion", currentCatalogVer.get())
              put("productsVersion", 5L)
              put("categoriesVersion", 1L)
              put("imagesVersion", 0L)
              put("settingsVersion", 1L)
              put("tablesVersion", currentTablesVer.get())
              put("upToDate", true)
              put("tables", tablesToWireJson(respTables))
            }
          } else {
            JSONObject().apply {
              put("businessId", bizId)
              put("serverPublicKey", ownerPkB64)
              put("serverTimestamp", fakeNowMs)
              put("catalogVersion", currentCatalogVer.get())
              put("productsVersion", 5L)
              put("categoriesVersion", 1L)
              put("imagesVersion", 0L)
              put("settingsVersion", 1L)
              put("tablesVersion", currentTablesVer.get())
              put("taxPolicy", "ZERO_TAX")
              put("taxMode", "ZERO_TAX")
              put("taxRateBasisPoints", 0)
              put("taxCalculationMode", "EXCLUSIVE")
              put("discountPolicy", "DISABLED")
              put("roundingMode", "HALF_UP")
              put("currencyCode", "ETB")
              put("currencySymbol", "ETB")
              put("currencyFractionDigits", 2)
              put("financialConfigComplete", true)
              put("categories", JSONArray().put(JSONObject().apply {
                put("id", "cat_food")
                put("englishName", "Main Dishes")
                put("isActive", true)
              }))
              put("products", JSONArray().put(JSONObject().apply {
                put("id", "prod_tibs")
                put("nameEnglish", "Special Tibs")
                put("categoryId", "cat_food")
                put("price", 450.0)
                put("stockQty", 25.0)
                put("unit", "PIECE")
                put("isAvailable", true)
                put("isActive", true)
              }))
              put("tables", tablesToWireJson(respTables))
            }
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catResp)
        }
      }
    }

    try {
      idStore.saveConfig(idStore.loadConfig().copy(ownerPort = mockOwner.localPort))
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(
        identityStore = idStore,
        client = client,
        clockMs = { fakeNowMs },
        catalogVersionStore = versionStore,
        includeQrSecrets = true,
        needsTablesRefresh = { biz -> qrRepo.getTableCount(biz) == 0 },
      )
      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = coreDb.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = pairingStorage,
        pairingGateway = FailClosedOwnerPairingGateway,
        syncTransport = transport,
        catalogVersionStore = versionStore,
        clockMs = { fakeNowMs },
        onTablesSynced = { biz, tables, ts ->
          val res = qrRepo.syncOwnerTables(biz, tables, ts)
          assertTrue("Unexpected table sync rejections: ${res.rejectedReasons}", res.rejectedReasons.isEmpty())
          res.acceptedCount + res.updatedCount
        },
      )

      // 1. Initial encrypted sync receives all 20 tables and requests includeQrSecrets=true
      val sync1 = coordinator.syncNow(ownerSession())
      assertTrue("Expected Completed, got $sync1", sync1 is SyncRunResult.Completed)
      assertTrue("Owner must receive includeQrSecrets=true", lastCatalogReq.get().getBoolean("includeQrSecrets"))
      assertEquals(20, qrRepo.getTableCount(bizId))
      assertEquals(1L, versionStore.load(bizId).tablesVersion)

      // 2. SQLite stores sentinel only; plaintext Owner secrets live strictly in QrTokenStorage
      val rawDbTables = qrDb.qrOrderingDao().getTables(bizId)
      assertEquals(20, rawDbTables.size)
      for (entity in rawDbTables) {
        assertEquals(QrOrderingRepository.KEYSTORE_SECRET_SENTINEL, entity.qrTokenSecret)
        assertTrue(tokenStorage.isOwnerManagedTable(bizId, entity.tableId))
      }

      // 3. All 20 Owner-generated HMAC-SHA256 v1 QR URLs resolve to exact TABLE 01..TABLE 20
      val ownerDomainTables = ownerTablesV1.map {
        DiningTable(
          tableId = it.tableId,
          businessId = it.businessId,
          displayName = it.displayName,
          zoneLabel = it.zoneLabel,
          qrTokenSecret = it.qrTokenSecret!!,
          qrVersion = it.qrVersion,
          isActive = it.isActive,
          assignedWaiterId = it.assignedWaiterId,
          createdAtEpochMs = it.createdAtEpochMs,
          updatedAtEpochMs = it.updatedAtEpochMs,
        )
      }
      val httpPort = server.boundPort
      for (tbl in ownerDomainTables) {
        val url = QrCryptoHelper.buildTableHttpUrl("127.0.0.1", httpPort, tbl)
        assertTrue("Expected plain browser http:// URL", url.startsWith("http://127.0.0.1:$httpPort/menu?v=1&"))
        val pathAndQuery = url.substringAfter("http://127.0.0.1:$httpPort")

        val htmlResp = httpGet(httpPort, pathAndQuery)
        assertEquals("HTML page failed for ${tbl.displayName}", 200, htmlResp.first)
        assertTrue("HTML must show ${tbl.displayName}", htmlResp.second.contains(tbl.displayName))
        assertFalse("HTML must not default missing qv to 1", htmlResp.second.contains("qs.get('qv') || '1'"))

        val menuPath = pathAndQuery.replaceFirst("/menu?", "/api/qr/v1/menu?")
        val jsonResp = httpGet(httpPort, menuPath)
        assertEquals("Menu JSON failed for ${tbl.displayName}", 200, jsonResp.first)
        val menuJson = JSONObject(jsonResp.second)
        assertEquals(tbl.tableId, menuJson.getString("tableId"))
        assertEquals(tbl.displayName, menuJson.getString("tableName"))
        assertEquals(tbl.qrVersion, menuJson.getInt("qrVersion"))
        assertEquals(1, menuJson.getJSONArray("items").length())
      }

      // 4. Reject invalid signatures, tampered tid/qv/biz, unsupported v=2, and unknown tables
      val sampleTbl = ownerDomainTables.first()
      val validSig = QrCryptoHelper.computeTableSignature(sampleTbl.qrTokenSecret, bizId, sampleTbl.tableId, 1)
      val badSig = httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$bizId&tid=${sampleTbl.tableId}&qv=1&sig=BADSIG0000000000000000")
      assertEquals(403, badSig.first)
      val wrongTable = httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$bizId&tid=tbl_perm_02&qv=1&sig=$validSig")
      assertEquals(403, wrongTable.first)
      val wrongBiz = httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$otherBizId&tid=${sampleTbl.tableId}&qv=1&sig=$validSig")
      assertEquals(403, wrongBiz.first)
      val wrongContractVer = httpGet(httpPort, "/menu?v=2&biz=$bizId&tid=${sampleTbl.tableId}&qv=1&sig=$validSig")
      assertEquals(403, wrongContractVer.first)
      val unknownTable = httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$bizId&tid=tbl_perm_99&qv=1&sig=$validSig")
      assertEquals(403, unknownTable.first)

      // 5. Block Cashier local QR rotation on Owner-managed tables
      val rotateBlocked = qrRepo.rotateTableQrSecret(ownerSession(), bizId, sampleTbl.tableId)
      assertTrue(rotateBlocked is QrRepoResult.Error)
      assertEquals(403, (rotateBlocked as QrRepoResult.Error).httpStatus)
      assertEquals(QrApiErrorCodes.FORBIDDEN, rotateBlocked.code)

      // 6. Repeat sync with same versions is idempotent & short-circuits; all 20 stickers still valid
      catalogHits.set(0)
      val syncRepeatNoChange = coordinator.syncNow(ownerSession())
      assertTrue(syncRepeatNoChange is SyncRunResult.Completed)
      assertEquals(0, catalogHits.get())
      assertEquals(20, qrRepo.getTableCount(bizId))

      // Direct repeat syncOwnerTables call produces 20 unchanged and 0 replacements
      val idempRes = qrRepo.syncOwnerTables(bizId, ownerTablesV1, fakeNowMs + 5000)
      assertEquals(0, idempRes.acceptedCount)
      assertEquals(0, idempRes.updatedCount)
      assertEquals(20, idempRes.unchangedCount)
      assertTrue(idempRes.rejectedReasons.isEmpty())

      // 7. Customer order from TABLE 17 retains exact tableId & tableNameSnapshot and Waiter sees both orders + secret-free tables
      val tbl17 = ownerDomainTables[16]
      val tbl17Sig = QrCryptoHelper.computeTableSignature(tbl17.qrTokenSecret, bizId, tbl17.tableId, 1)
      val sessResp = httpPostJson(
        httpPort,
        "/api/qr/v1/session",
        JSONObject().apply {
          put("businessId", bizId)
          put("tableId", tbl17.tableId)
          put("qrVersion", 1)
          put("sig", tbl17Sig)
          put("customerName", "Abebe")
        }.toString(),
      )
      assertEquals(200, sessResp.first)
      val customerToken = JSONObject(sessResp.second).getString("sessionToken")

      val orderResp = httpPostJson(
        httpPort,
        "/api/qr/v1/orders",
        JSONObject().apply {
          put("businessId", bizId)
          put("tableId", tbl17.tableId)
          put("qrVersion", 1)
          put("sig", tbl17Sig)
          put("sessionToken", customerToken)
          put("idempotencyKey", "idemp-tbl17-test-001")
          put("items", JSONArray().put(JSONObject().apply {
            put("productId", "prod_tibs")
            put("quantity", 2)
          }))
        }.toString(),
      )
      assertEquals(201, orderResp.first)
      val createdOrder = JSONObject(orderResp.second)
      assertEquals("tbl_perm_17", createdOrder.getString("tableId"))
      assertEquals("TABLE 17", createdOrder.getString("tableName"))
      assertEquals(1, createdOrder.getInt("qrVersion"))

      // Create Waiter account & verify remote Waiter sees order + all 20 tables WITHOUT any secrets
      val staffToken = qrRepo.getOrCreateStaffToken(bizId)
      val createWaiter = qrRepo.createOrUpdateStaffAccount(
        actorSession = ownerSession(),
        businessId = bizId,
        staffId = "wtr_01",
        displayName = "Selam Waiter",
        role = StaffRole.WAITER,
        pin = "2468".toCharArray(),
      )
      assertTrue(createWaiter is QrRepoResult.Success)
      val loginRes = waiterClient.loginWaiter("127.0.0.1", httpPort, bizId, staffToken, "wtr_01", "2468".toCharArray())
      assertTrue("Waiter login failed: $loginRes", loginRes is WaiterRemoteResult.Success)
      val waiterCfg = WaiterHostConnectionConfig(
        host = "127.0.0.1",
        port = httpPort,
        businessId = bizId,
        staffToken = staffToken,
        staffSessionToken = (loginRes as WaiterRemoteResult.Success).value.second,
      )
      val waiterOrders = waiterClient.listOrders(waiterCfg)
      assertTrue(waiterOrders is WaiterRemoteResult.Success)
      val matchedOrder = (waiterOrders as WaiterRemoteResult.Success).value.single()
      assertEquals("tbl_perm_17", matchedOrder.tableId)
      assertEquals("TABLE 17", matchedOrder.tableNameSnapshot)
      assertEquals(QrOrderStatus.PENDING, matchedOrder.status)

      val waiterTables = waiterClient.listTables(waiterCfg)
      assertTrue(waiterTables is WaiterRemoteResult.Success)
      val wTables = (waiterTables as WaiterRemoteResult.Success).value
      assertEquals(20, wTables.size)
      assertTrue(wTables.all { it.qrTokenSecret.isEmpty() })
      assertTrue(wTables.any { it.tableId == "tbl_perm_17" && it.displayName == "TABLE 17" })

      // Verify raw JSON from /api/qr/v1/staff/tables never leaks qrTokenSecret
      val rawTablesJson = httpGet(
        httpPort,
        "/api/qr/v1/staff/tables",
        mapOf(
          QrOrderingContract.STAFF_TOKEN_HEADER to staffToken,
          QrOrderingContract.STAFF_SESSION_HEADER to waiterCfg.staffSessionToken,
        ),
      )
      assertEquals(200, rawTablesJson.first)
      assertFalse("Must never leak qrTokenSecret to Waiter", rawTablesJson.second.contains("qrTokenSecret"))
      assertFalse(rawTablesJson.second.contains(sampleTbl.qrTokenSecret))

      // 8. Owner bumps tablesVersion=2 & rotates TABLE 05 to v2 -> upToDate=true/tablesOnly preserves products
      val newTbl05Secret = QrCryptoHelper.generateTableSecret()
      val updatedTables = ownerTablesV1.map {
        if (it.tableId == "tbl_perm_05") it.copy(qrVersion = 2, qrTokenSecret = newTbl05Secret, updatedAtEpochMs = fakeNowMs + 10_000)
        else it
      }
      currentTables.set(updatedTables)
      currentTablesVer.set(2L)
      ownerMode.set("UP_TO_DATE_TABLES_ONLY")

      val syncRotation = coordinator.syncNow(ownerSession())
      assertTrue("Expected Completed rotation sync, got $syncRotation", syncRotation is SyncRunResult.Completed)
      assertEquals(2L, versionStore.load(bizId).tablesVersion)
      // Existing products remain completely untouched
      assertEquals(1, catalogRepo.observeProducts(bizId).first().size)

      val oldTbl05Sig = QrCryptoHelper.computeTableSignature(ownerDomainTables[4].qrTokenSecret, bizId, "tbl_perm_05", 1)
      val newTbl05Sig = QrCryptoHelper.computeTableSignature(newTbl05Secret, bizId, "tbl_perm_05", 2)
      assertEquals(403, httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$bizId&tid=tbl_perm_05&qv=1&sig=$oldTbl05Sig").first)
      assertEquals(200, httpGet(httpPort, "/api/qr/v1/menu?v=1&biz=$bizId&tid=tbl_perm_05&qv=2&sig=$newTbl05Sig").first)
    } finally {
      mockOwner.close()
      ownerThread.join(2000)
    }
  }

  @Test
  fun syncOwnerTablesRejectsDowngradeSameVersionConflictAndCrossBusinessCollision() = runBlocking {
    val initial = buildTwentyOwnerTables(versionByTable = { if (it == 1) 2 else 1 })
    val first = qrRepo.syncOwnerTables(bizId, initial, fakeNowMs)
    assertEquals(20, first.acceptedCount)
    assertTrue(first.rejectedReasons.isEmpty())

    // Version downgrade for TABLE 01 (2 -> 1), secret conflict on TABLE 02 (same v1, different secret),
    // and mismatched businessId on TABLE 03
    val conflicting = listOf(
      initial[0].copy(qrVersion = 1, qrTokenSecret = QrCryptoHelper.generateTableSecret()),
      initial[1].copy(qrVersion = 1, qrTokenSecret = QrCryptoHelper.generateTableSecret()),
      initial[2].copy(businessId = otherBizId),
    )
    val res = qrRepo.syncOwnerTables(bizId, conflicting, fakeNowMs + 1000)
    assertEquals(0, res.acceptedCount)
    assertEquals(0, res.updatedCount)
    assertEquals("VERSION_DOWNGRADE_REJECTED", res.rejectedReasons["tbl_perm_01"])
    assertEquals("SECRET_MISMATCH_SAME_VERSION", res.rejectedReasons["tbl_perm_02"])
    assertEquals("BUSINESS_MISMATCH", res.rejectedReasons["tbl_perm_03"])

    // Original secrets & versions remain completely intact
    val t1 = qrRepo.getTable(bizId, "tbl_perm_01")!!
    assertEquals(2, t1.qrVersion)
    assertEquals(initial[0].qrTokenSecret, t1.qrTokenSecret)
    val t2 = qrRepo.getTable(bizId, "tbl_perm_02")!!
    assertEquals(initial[1].qrTokenSecret, t2.qrTokenSecret)

    // Cross-business tableId collision when syncing into another business
    val collision = qrRepo.syncOwnerTables(
      otherBizId,
      listOf(initial[3].copy(businessId = otherBizId, qrTokenSecret = QrCryptoHelper.generateTableSecret())),
      fakeNowMs + 2000,
    )
    assertEquals("CROSS_BUSINESS_TABLE_ID_COLLISION", collision.rejectedReasons["tbl_perm_04"])
    assertNotEquals(otherBizId, qrRepo.getTable(bizId, "tbl_perm_04")?.businessId)
  }

  @Test
  fun tablesAndSecretsPersistAcrossDatabaseReopen() = runBlocking {
    val dbFile = tempFolder.newFile("persist_qr_20.db")
    val sharedTokenStore = InMemoryQrTokenStorage()
    val tables = buildTwentyOwnerTables()

    val db1 = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, dbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    val repo1 = QrOrderingRepository(
      qrDao = db1.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = sharedTokenStore,
      clockMs = { fakeNowMs },
    )
    val res = repo1.syncOwnerTables(bizId, tables, fakeNowMs)
    assertEquals(20, res.acceptedCount)
    db1.close()

    val db2 = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, dbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    try {
      val repo2 = QrOrderingRepository(
        qrDao = db2.qrOrderingDao(),
        catalogDao = coreDb.catalogDao(),
        saleDao = coreDb.saleDao(),
        saleFinalizer = saleRepo,
        tokenStorage = sharedTokenStore,
        clockMs = { fakeNowMs },
      )
      assertEquals(20, repo2.getTableCount(bizId))
      for (t in tables) {
        val sig = QrCryptoHelper.computeTableSignature(t.qrTokenSecret!!, bizId, t.tableId, t.qrVersion)
        val verified = repo2.verifyTableQr(bizId, t.tableId, t.qrVersion, sig)
        assertTrue("Reopened DB failed to verify ${t.displayName}", verified is QrRepoResult.Success)
      }
    } finally {
      db2.close()
    }
  }

  // --- Loopback HTTP helpers ---

  private fun httpGet(
    port: Int,
    pathAndQuery: String,
    headers: Map<String, String> = emptyMap(),
  ): Pair<Int, String> = Socket().use { sock ->
    sock.connect(InetSocketAddress("127.0.0.1", port), 3_000)
    sock.soTimeout = 5_000
    val req = buildString {
      append("GET $pathAndQuery HTTP/1.1\r\n")
      append("Host: 127.0.0.1:$port\r\n")
      append("Connection: close\r\n")
      headers.forEach { (k, v) -> append("$k: $v\r\n") }
      append("\r\n")
    }
    sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
    sock.getOutputStream().flush()
    readRawHttpResponse(sock)
  }

  private fun httpPostJson(
    port: Int,
    path: String,
    jsonBody: String,
    headers: Map<String, String> = emptyMap(),
  ): Pair<Int, String> = Socket().use { sock ->
    sock.connect(InetSocketAddress("127.0.0.1", port), 3_000)
    sock.soTimeout = 5_000
    val bytes = jsonBody.toByteArray(Charsets.UTF_8)
    val req = buildString {
      append("POST $path HTTP/1.1\r\n")
      append("Host: 127.0.0.1:$port\r\n")
      append("Content-Type: application/json; charset=utf-8\r\n")
      append("Content-Length: ${bytes.size}\r\n")
      append("Connection: close\r\n")
      headers.forEach { (k, v) -> append("$k: $v\r\n") }
      append("\r\n")
    }
    val out = sock.getOutputStream()
    out.write(req.toByteArray(Charsets.US_ASCII))
    out.write(bytes)
    out.flush()
    readRawHttpResponse(sock)
  }

  private fun readRawHttpResponse(sock: Socket): Pair<Int, String> {
    val input = BufferedInputStream(sock.getInputStream())
    val headerBuf = ByteArrayOutputStream()
    var state = 0
    while (true) {
      val b = input.read()
      if (b < 0) break
      headerBuf.write(b)
      state = when {
        state == 0 && b == '\r'.code -> 1
        state == 1 && b == '\n'.code -> 2
        state == 2 && b == '\r'.code -> 3
        state == 3 && b == '\n'.code -> break
        else -> 0
      }
    }
    val headerStr = headerBuf.toString("US-ASCII")
    val statusCode = headerStr.lineSequence().firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
    val contentLen = headerStr.lineSequence()
      .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
      ?.substringAfter(':')
      ?.trim()
      ?.toIntOrNull()
      ?: -1
    val bodyOut = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    while (true) {
      val rem = if (contentLen >= 0) contentLen - bodyOut.size() else buf.size
      if (rem <= 0) break
      val n = input.read(buf, 0, minOf(buf.size, rem))
      if (n < 0) break
      bodyOut.write(buf, 0, n)
    }
    return statusCode to bodyOut.toString("UTF-8")
  }

  // --- Loopback encrypted LAN v2 Owner mock helpers ---

  private fun startMockOwnerServer(
    handler: (path: String, body: String, sock: Socket) -> Unit,
  ): Pair<ServerSocket, Thread> {
    val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val t = thread(isDaemon = true) {
      try {
        while (!s.isClosed) {
          val sock = try {
            s.accept()
          } catch (_: Exception) {
            break
          }
          sock.use {
            val (path, body) = readOwnerHttpRequest(it)
            handler(path, body, it)
          }
        }
      } finally {
        runCatching { s.close() }
      }
    }
    return s to t
  }

  private fun readOwnerHttpRequest(sock: Socket): Pair<String, String> {
    val input = sock.getInputStream()
    val headerBuf = ByteArrayOutputStream()
    var state = 0
    while (true) {
      val b = input.read()
      if (b == -1) break
      headerBuf.write(b)
      state = when {
        state == 0 && b == '\r'.code -> 1
        state == 1 && b == '\n'.code -> 2
        state == 2 && b == '\r'.code -> 3
        state == 3 && b == '\n'.code -> break
        else -> 0
      }
    }
    val headers = headerBuf.toString(Charsets.UTF_8.name())
    val path = headers.lineSequence().firstOrNull().orEmpty().split(" ").getOrNull(1).orEmpty()
    val len = headers.lineSequence()
      .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
      ?.substringAfter(":")
      ?.trim()
      ?.toIntOrNull()
      ?: 0
    val bodyBytes = ByteArray(len)
    var read = 0
    while (read < len) {
      val r = input.read(bodyBytes, read, len - read)
      if (r <= 0) break
      read += r
    }
    return path to String(bodyBytes, 0, read, Charsets.UTF_8)
  }

  private fun writeJsonResponse(sock: Socket, code: Int, json: String) {
    val payload = json.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder()
    sb.append("HTTP/1.1 $code OK\r\n")
    sb.append("Content-Type: application/json; charset=utf-8\r\n")
    sb.append("Content-Length: ${payload.size}\r\n")
    sb.append("Connection: close\r\n\r\n")
    val out = DataOutputStream(sock.getOutputStream())
    out.write(sb.toString().toByteArray(Charsets.UTF_8))
    out.write(payload)
    out.flush()
  }

  private fun writeEncryptedReply(
    sock: Socket,
    keys: LanV2SecureChannel.SessionKeys,
    sessionId: String,
    deviceId: String,
    businessId: String,
    endpoint: String,
    seq: Long,
    plainJson: String,
  ) {
    val enc = LanV2SecureChannel.encryptFrame(
      keys = keys,
      direction = LanV2SecureChannel.DIR_S2C,
      sessionId = sessionId,
      deviceId = deviceId,
      businessId = businessId,
      endpoint = endpoint,
      seq = seq,
      plaintextJson = plainJson,
    )
    writeJsonResponse(sock, 200, OwnerV2JsonCodec.encodeSecureFrame(enc))
  }

  private fun decryptIncoming(
    body: String,
    keys: LanV2SecureChannel.SessionKeys,
    endpoint: String,
  ): Pair<SecureFrameEnvelopeDto, String> {
    val env = OwnerV2JsonCodec.decodeSecureFrame(body)!!
    val plain = LanV2SecureChannel.decryptFrame(
      keys = keys,
      expectedDirection = LanV2SecureChannel.DIR_C2S,
      expectedEndpoint = endpoint,
      envelope = env,
    )
    return env to plain
  }

  private fun handleHandshake(
    path: String,
    body: String,
    sock: Socket,
    ownerKp: KeyPair,
    ownerPkB64: String,
    activeSessionId: AtomicReference<String>,
    activeKeys: AtomicReference<LanV2SecureChannel.SessionKeys>,
    lastChallengeNonce: AtomicReference<String>,
    lastServerEphKp: AtomicReference<KeyPair>,
  ): Boolean {
    if (path == "/api/v2/handshake/init") {
      val nonce = "hc_${System.nanoTime()}"
      val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
      lastChallengeNonce.set(nonce)
      lastServerEphKp.set(ephKp)
      val ts = fakeNowMs
      val sig = LanV2SecureChannel.signWithKey(
        ownerKp.private,
        LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, ts, bizId, ephPkB64),
      )
      val resp = """{"nonce":"$nonce","serverTimestamp":$ts,"businessId":"$bizId","serverPublicKey":"$ownerPkB64","serverEphemeralPublicKey":"$ephPkB64","serverEphemeralSignature":"$sig","protocolVersion":2}"""
      writeJsonResponse(sock, 200, resp)
      return true
    }
    if (path == "/api/v2/handshake/complete") {
      val req = JSONObject(body)
      val nonce = req.getString("challengeNonce")
      val deviceId = req.getString("deviceId")
      val clientEph = req.getString("clientEphemeralPublicKey")
      val serverEphKp = lastServerEphKp.get()
      val serverEphB64 = LanV2SecureChannel.encodePublicKey(serverEphKp.public)
      val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
      val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphB64, clientEph)
      val hsKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "HANDSHAKE_REPLY", "HS-$nonce", deviceId, bizId)
      val newSessionId = "sess_${System.nanoTime()}"
      val trafficKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", newSessionId, deviceId, bizId)
      secret.fill(0)
      activeSessionId.set(newSessionId)
      activeKeys.set(trafficKeys)
      val plain = JSONObject().apply {
        put("authorized", true)
        put("authToken", newSessionId)
        put("businessId", bizId)
        put("sessionExpiresAtMs", fakeNowMs + 600_000L)
        put("refreshRecommended", false)
      }.toString()
      writeEncryptedReply(sock, hsKeys, "HS-$nonce", deviceId, bizId, path, 1L, plain)
      hsKeys.wipe()
      return true
    }
    return false
  }
}

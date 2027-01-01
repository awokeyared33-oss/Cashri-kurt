package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.FileQrMenuCmsStore
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrMenuWebPageBuilder
import com.example.data.qr.QrOrderingHttpServer
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2SyncDiagnostics
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.qr.OrderSubmissionItemInput
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrMenuBanner
import com.example.domain.qr.QrMenuCategoryMeta
import com.example.domain.qr.QrMenuCmsSnapshot
import com.example.domain.qr.QrMenuProductMeta
import com.example.domain.qr.QrOrderSubmitRequest
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrPaymentStatus
import com.example.domain.qr.QrSessionHandshakeRequest
import com.example.domain.qr.StaffRole
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRunResult
import com.example.domain.sync.SyncedDiningTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJCmsMenuIntegrationTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tokenStorage: InMemoryQrTokenStorage
  private lateinit var cmsStore: FileQrMenuCmsStore
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var qrRepo: QrOrderingRepository
  private lateinit var server: QrOrderingHttpServer

  private val bizId = "biz_kj_cms_01"
  private val otherBizId = "biz_other_02"
  private val fakeNowMs = 1_760_000_000_000L

  private fun cashierSession() = CashierSession(
    sessionId = "sess_cms_cashier",
    cashierId = "csh01",
    displayName = "Selam Cashier",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fakeNowMs,
    expiresAtEpochMs = fakeNowMs + 8 * 60 * 60 * 1000L,
    verifiedAtMs = fakeNowMs,
  )

  private fun pairingSnapshot() = OwnerPairingSnapshot(
    pairingRecord = OwnerPairingRecord(
      pairedBusinessId = bizId,
      pairedBusinessName = "Kurt & Jambo",
      pairedOwnerId = "owner_01",
      pairedAtEpochMs = fakeNowMs,
      lastVerifiedEpochMs = fakeNowMs,
      expiresAtEpochMs = null,
      verificationStatus = BusinessVerificationStatus.VERIFIED,
      isRevoked = false,
    ),
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    coreDb = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.inMemoryDatabaseBuilder(context, KjQrOrderingDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    tokenStorage = InMemoryQrTokenStorage()
    cmsStore = FileQrMenuCmsStore(tempFolder.newFolder("qr_menu_cms"))
    imageStorage = ProductImageStorage(tempFolder.newFolder("product_images"))
    catalogRepo = RoomCatalogRepository(coreDb.catalogDao(), ioDispatcher = Dispatchers.Unconfined)
    saleRepo = RoomSaleRepository(
      saleDao = coreDb.saleDao(),
      cartRepository = InMemoryCartRepository(),
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fakeNowMs },
    )
    qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = tokenStorage,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fakeNowMs },
      menuCmsStore = cmsStore,
    )
    server = QrOrderingHttpServer(
      repository = qrRepo,
      businessIdProvider = { bizId },
      businessNameProvider = {
        val cached = qrRepo.loadCachedBusinessNames(bizId)
        (cached?.first?.takeIf { it.isNotBlank() } ?: "Kurt & Jambo") to
          (cached?.second?.takeIf { it.isNotBlank() } ?: "ኩርት እና ጃምቦ")
      },
      productImageStorage = imageStorage,
    )
  }

  @After
  fun tearDown() {
    if (::server.isInitialized) server.stop()
    if (::qrDb.isInitialized) qrDb.close()
    if (::coreDb.isInitialized) coreDb.close()
  }

  @Test
  fun decodeCatalogResponse_handlesFullCmsFieldsAndStripsExternalBannerUrls() {
    val json = JSONObject().apply {
      put("businessId", bizId)
      put("businessNameEnglish", "Kurt & Jambo")
      put("businessNameAmharic", "ኩርት እና ጃምቦ")
      put("branch", "Bole")
      put("taxRate", 0.15)
      put("currencyCode", "ETB")
      put("currencySymbol", "ብር")
      put("defaultLanguage", "am")
      put("serverPublicKey", "PUBKEY_TEST")
      put("catalogVersion", 12L)
      put("imagesVersion", 5L)
      put("timestamp", fakeNowMs)
      put("categories", JSONArray().apply {
        put(JSONObject().apply {
          put("id", "cat_trad")
          put("englishName", "Traditional")
          put("amharicName", "ባህላዊ")
          put("emojiIcon", "🍲")
          put("displayOrder", 0)
          put("isActive", true)
        })
      })
      put("products", JSONArray().apply {
        put(JSONObject().apply {
          put("id", "prod_kitfo")
          put("nameEnglish", "Special Kitfo")
          put("nameAmharic", "ልዩ ክትፎ")
          put("descriptionEnglish", "Fresh minced beef with mitmita and ayib")
          put("descriptionAmharic", "ትኩስ የበሬ ስጋ በሚጥሚጣና አይብ")
          put("categoryId", "cat_trad")
          put("price", 450.0)
          put("costPrice", 210.0)
          put("unit", "PLATE")
          put("isWeightBased", false)
          put("stockQty", 25.0)
          put("sku", "KF-01")
          put("emojiIcon", "🥩")
          put("badge", "Chef Pick")
          put("ingredients", "Beef,Mitmita,Ayib,Gomen")
          put("allergens", "Dairy")
          put("prepTimeMinutes", 18)
          put("servingSizeLabel", "1 plate")
          put("caloriesKcal", 620)
          put("rating", 4.8)
          put("isFeatured", true)
          put("displayOrder", 1)
          put("isAvailable", true)
          put("isActive", true)
        })
      })
      put("banners", JSONArray().apply {
        put(JSONObject().apply {
          put("bannerId", "b_safe")
          put("titleAmharic", "እንኳን ደህና መጣችሁ!")
          put("titleEnglish", "Welcome!")
          put("imageProductId", "prod_kitfo")
          put("imageUrl", "https://evil-cdn.example.com/banner.jpg")
        })
        put(JSONObject().apply {
          put("bannerId", "b_rel")
          put("titleAmharic", "ልዩ ቅናሽ")
          put("titleEnglish", "Chef Special")
          put("imageUrl", "/api/qr/v1/menu/image/prod_kitfo?biz=$bizId")
        })
      })
    }.toString()

    val decoded = OwnerV2JsonCodec.decodeCatalogResponse(json)
    assertNotNull(decoded)
    assertEquals("am", decoded!!.defaultLanguage)
    assertTrue(decoded.hasExplicitBanners)
    assertEquals(2, decoded.banners.size)
    // External internet URL MUST be stripped!
    assertNull(decoded.banners[0].imageUrl)
    assertEquals("prod_kitfo", decoded.banners[0].imageProductId)
    assertEquals("/api/qr/v1/menu/image/prod_kitfo?biz=$bizId", decoded.banners[1].imageUrl)

    val p = decoded.products.single()
    assertEquals("ልዩ ክትፎ", p.nameAmharic)
    assertEquals("ትኩስ የበሬ ስጋ በሚጥሚጣና አይብ", p.descriptionAmharic)
    assertEquals("Beef,Mitmita,Ayib,Gomen", p.ingredients)
    assertEquals("Dairy", p.allergens)
    assertEquals(18, p.prepTimeMinutes)
    assertEquals(620, p.caloriesKcal)
    assertEquals(4.8, p.rating!!, 0.001)
    assertTrue(p.isFeatured)
  }

  @Test
  fun decodeCatalogResponse_backwardsCompatibleWithLegacyPayloadWithoutCmsFields() {
    val legacyJson = JSONObject().apply {
      put("businessId", bizId)
      put("serverPublicKey", "PUBKEY_OLD")
      put("categories", JSONArray().apply {
        put(JSONObject().apply {
          put("id", "c1")
          put("englishName", "Drinks")
          put("amharicName", "መጠጦች")
        })
      })
      put("products", JSONArray().apply {
        put(JSONObject().apply {
          put("id", "p1")
          put("nameEnglish", "Buna")
          put("nameAmharic", "ቡና")
          put("categoryId", "c1")
          put("price", 40.0)
          put("unit", "CUP")
        })
      })
    }.toString()

    val decoded = OwnerV2JsonCodec.decodeCatalogResponse(legacyJson)
    assertNotNull(decoded)
    assertEquals("am", decoded!!.defaultLanguage)
    assertFalse(decoded.hasExplicitBanners)
    assertTrue(decoded.banners.isEmpty())
    val prod = decoded.products.single()
    assertNull(prod.rating)
    assertEquals("", prod.ingredients)
    assertEquals("", prod.descriptionAmharic)
  }

  @Test
  fun cmsSyncPersistsOffline_survivesReload_andPreservesPreviousOnBusinessMismatch() = runBlocking {
    val initialCms = QrMenuCmsSnapshot(
      businessId = bizId,
      businessNameEnglish = "Kurt & Jambo",
      businessNameAmharic = "ኩርት እና ጃምቦ",
      currencyCode = "ETB",
      currencySymbol = "ብር",
      defaultLanguage = "am",
      catalogVersion = 3L,
      imagesVersion = 2L,
      updatedAtEpochMs = fakeNowMs,
      banners = listOf(
        QrMenuBanner(
          bannerId = "b1",
          titleAmharic = "እንኳን ደህና መጣችሁ!",
          titleEnglish = "Welcome!",
          subtitleAmharic = "ጥሩ ምግብ፣ ጥሩ አከባቢ!",
          subtitleEnglish = "Good food, warm space!",
          ctaLabelAmharic = "ምናሌ ይጀምሩ",
          ctaLabelEnglish = "Explore Menu",
          imageProductId = "prod_kitfo",
          displayOrder = 0,
        ),
      ),
      hasExplicitBanners = true,
      categories = mapOf(
        "cat_trad" to QrMenuCategoryMeta("cat_trad", "ባህላዊ", "Traditional", "🍲", 0, true),
      ),
      products = mapOf(
        "prod_kitfo" to QrMenuProductMeta(
          productId = "prod_kitfo",
          nameAmharic = "ልዩ ክትፎ",
          nameEnglish = "Special Kitfo",
          descriptionAmharic = "በሚጥሚጣና አይብ የተዘጋጀ",
          descriptionEnglish = "Minced beef with mitmita & ayib",
          unitLabelAmharic = "ሳህን",
          unitLabelEnglish = "plate",
          emojiIcon = "🥩",
          badge = "Popular",
          ingredients = "ስጋ, ሚጥሚጣ, አይብ",
          prepTimeMinutes = 15,
          rating = 4.8,
          isFeatured = true,
          displayOrder = 0,
        ),
      ),
    )

    val pairingStore = InMemoryOwnerPairingStorage(pairingSnapshot())
    var nextPayload = CatalogSyncPayload(
      businessId = bizId,
      categories = listOf(CatalogCategory("cat_trad", bizId, "Traditional", 0, true)),
      products = listOf(
        CatalogProduct(
          id = "prod_kitfo",
          businessId = bizId,
          categoryId = "cat_trad",
          categoryName = "Traditional",
          name = "Special Kitfo",
          code = "KF01",
          unitPriceMinor = 35_000L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
          trackStock = true,
          stockQuantity = 10,
        ),
      ),
      serverTimestampEpochMs = fakeNowMs,
      catalogVersion = 3L,
      imagesVersion = 2L,
      menuCmsSnapshot = initialCms,
    )

    val transport = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.TransientFailure("not used")
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(nextPayload)
    }

    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStore,
      syncTransport = transport,
      diagnostics = OwnerV2SyncDiagnostics(),
      catalogVersionStore = InMemoryOwnerV2CatalogVersionStore(),
      menuCmsStore = cmsStore,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fakeNowMs },
    )

    val firstSync = coordinator.syncNow(cashierSession())
    assertTrue(firstSync is SyncRunResult.Completed)

    // Re-read from disk with a brand-new FileQrMenuCmsStore instance (proves offline persistence!)
    val freshStore = FileQrMenuCmsStore(File(tempFolder.root, "qr_menu_cms"))
    val reloaded = freshStore.load(bizId)
    assertNotNull(reloaded)
    assertEquals("ኩርት እና ጃምቦ", reloaded!!.businessNameAmharic)
    assertEquals("ልዩ ክትፎ", reloaded.products["prod_kitfo"]?.nameAmharic)
    assertEquals(1, reloaded.banners.size)

    // Simulate tampered cross-business CMS payload -> MUST be rejected and preserve previous cache!
    nextPayload = nextPayload.copy(
      businessId = otherBizId,
      menuCmsSnapshot = initialCms.copy(businessId = otherBizId, businessNameAmharic = "WRONG BIZ"),
    )
    val badSync = coordinator.syncNow(cashierSession())
    assertTrue(badSync is SyncRunResult.BusinessVerificationFailed || badSync is SyncRunResult.PartialFailure || badSync is SyncRunResult.Completed)
    assertEquals("ኩርት እና ጃምቦ", freshStore.load(bizId)?.businessNameAmharic)
  }

  @Test
  fun httpMenuServesApprovedDesign_bilingualCms_etagImages_andAll20Tables() = runBlocking {
    // Seed product + image file inside confined ProductImageStorage directory
    val imgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
    val imgFile = File(imageStorage.imagesDir, "prod_kitfo.png").apply {
      parentFile?.mkdirs()
      writeBytes(imgBytes)
    }
    catalogRepo.saveFullCatalogSnapshot(
      businessId = bizId,
      categories = listOf(CatalogCategory("cat_trad", bizId, "Traditional", 0, true)),
      products = listOf(
        CatalogProduct(
          id = "prod_kitfo",
          businessId = bizId,
          categoryId = "cat_trad",
          categoryName = "Traditional",
          name = "Special Kitfo",
          code = "KF01",
          unitPriceMinor = 30_000L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
          trackStock = true,
          stockQuantity = 12,
        ),
      ),
      updatedAtEpochMs = fakeNowMs,
    )
    coreDb.catalogDao().updateProductImageLocalPath(bizId, "prod_kitfo", imgFile.absolutePath, fakeNowMs)

    cmsStore.saveFull(
      QrMenuCmsSnapshot(
        businessId = bizId,
        businessNameEnglish = "Kurt & Jambo",
        businessNameAmharic = "ኩርት እና ጃምቦ",
        currencyCode = "ETB",
        currencySymbol = "ብር",
        defaultLanguage = "am",
        catalogVersion = 9L,
        imagesVersion = 4L,
        updatedAtEpochMs = fakeNowMs,
        hasExplicitBanners = true,
        banners = listOf(
          QrMenuBanner(
            bannerId = "b1",
            titleAmharic = "እንኳን ደህና መጣችሁ!",
            titleEnglish = "Welcome!",
            subtitleAmharic = "ጥሩ ምግብ፣ ጥሩ አከባቢ!",
            subtitleEnglish = "Good food!",
            ctaLabelAmharic = "ምናሌ ይጀምሩ",
            ctaLabelEnglish = "Explore",
            imageProductId = "prod_kitfo",
          ),
        ),
        categories = mapOf(
          "cat_trad" to QrMenuCategoryMeta("cat_trad", "ባህላዊ", "Traditional", "🍲", 0, true),
        ),
        products = mapOf(
          "prod_kitfo" to QrMenuProductMeta(
            productId = "prod_kitfo",
            nameAmharic = "ልዩ ክትፎ",
            nameEnglish = "Special Kitfo",
            descriptionAmharic = "ትኩስ የበሬ ስጋ",
            descriptionEnglish = "Fresh minced beef",
            ingredients = "ስጋ, ሚጥሚጣ, አይብ",
            rating = 4.8,
            isFeatured = true,
            displayOrder = 0,
          ),
        ),
      ),
    )

    // Sync all 20 printed QR tables
    val twentyTables = (1..20).map { i ->
      val pad = i.toString().padStart(2, '0')
      SyncedDiningTable(
        tableId = "tbl_perm_$pad",
        businessId = bizId,
        displayName = "TABLE $pad",
        zoneLabel = if (i <= 10) "Main Hall" else "Patio",
        qrTokenSecret = QrCryptoHelper.base64UrlEncodeNoPad(ByteArray(32) { b -> ((i * 13 + b * 7) and 0xFF).toByte() }),
        qrVersion = 1,
        isActive = true,
      )
    }
    val syncRes = qrRepo.syncOwnerTables(bizId, twentyTables, fakeNowMs)
    assertEquals(20, syncRes.acceptedCount)

    val port = server.start(0).getOrThrow()

    // Check every single one of the 20 printed QR codes returns approved HTML & bilingual JSON
    for (t in twentyTables) {
      val sig = QrCryptoHelper.computeTableSignature(t.qrTokenSecret!!, bizId, t.tableId, t.qrVersion)
      val htmlRes = rawHttp(port, "GET", "/menu?v=1&biz=$bizId&tid=${t.tableId}&qv=1&sig=$sig", null, emptyMap())
      assertEquals("HTML 200 for ${t.displayName}", 200, htmlRes.code)
      assertTrue(htmlRes.body.contains("#FAF6F0"))
      assertTrue(htmlRes.body.contains("#102B16"))
      assertTrue(htmlRes.body.contains("#E5B642"))
      assertTrue(htmlRes.body.contains("lang=\"am\""))
      assertTrue(htmlRes.body.contains(t.displayName))
      assertTrue(htmlRes.body.contains("food-grid"))
      assertTrue(htmlRes.body.contains("bottom-nav"))
      assertTrue(htmlRes.body.contains("detailOverlay"))
      assertTrue(htmlRes.body.contains("localStorage"))
      assertFalse("No external CDN URLs", htmlRes.body.contains("https://"))
      assertFalse("No unsafe innerHTML", htmlRes.body.contains(".innerHTML"))

      val menuRes = rawHttp(port, "GET", "/api/qr/v1/menu?v=1&biz=$bizId&tid=${t.tableId}&qv=1&sig=$sig", null, emptyMap())
      assertEquals(200, menuRes.code)
      assertEquals("no-store", menuRes.headers["cache-control"])
      val obj = JSONObject(menuRes.body)
      assertEquals("ኩርት እና ጃምቦ", obj.getString("businessNameAmharic"))
      assertEquals("am", obj.getString("defaultLanguage"))
      assertEquals("ብር", obj.getString("currencySymbol"))
      assertEquals(1, obj.getJSONArray("categories").length())
      assertEquals(1, obj.getJSONArray("banners").length())
      val itemJson = obj.getJSONArray("items").getJSONObject(0)
      assertEquals("ልዩ ክትፎ", itemJson.getString("nameAmharic"))
      assertEquals("ስጋ, ሚጥሚጣ, አይብ", itemJson.getString("ingredients"))
      assertFalse("costPrice must NEVER leak", itemJson.has("costPrice"))
      assertFalse("private file path must NEVER leak", menuRes.body.contains(imgFile.parent!!))
      assertFalse("QR secret must NEVER leak", menuRes.body.contains(t.qrTokenSecret!!))
    }

    // Image caching: ETag + 304 Not Modified + private cache-control
    val imgRes1 = rawHttp(port, "GET", "/api/qr/v1/menu/image/prod_kitfo?biz=$bizId", null, emptyMap())
    assertEquals(200, imgRes1.code)
    assertEquals("image/png", imgRes1.headers["content-type"])
    assertEquals("private, max-age=3600", imgRes1.headers["cache-control"])
    val etag = imgRes1.headers["etag"]
    assertNotNull(etag)
    val imgRes304 = rawHttp(
      port,
      "GET",
      "/api/qr/v1/menu/image/prod_kitfo?biz=$bizId",
      null,
      mapOf("If-None-Match" to etag!!),
    )
    assertEquals(304, imgRes304.code)

    // Path traversal & business mismatch rejected
    assertEquals(400, rawHttp(port, "GET", "/api/qr/v1/menu/image/..%2Fsecret?biz=$bizId", null, emptyMap()).code)
    assertEquals(403, rawHttp(port, "GET", "/api/qr/v1/menu/image/prod_kitfo?biz=$otherBizId", null, emptyMap()).code)

    // Order reaches Waiter & Cashier; Waiter cannot settle; Cashier alone finalizes payment
    val t1 = twentyTables.first()
    val sig1 = QrCryptoHelper.computeTableSignature(t1.qrTokenSecret!!, bizId, t1.tableId, t1.qrVersion)
    val hs = (qrRepo.handshakeCustomerSession(
      QrSessionHandshakeRequest(bizId, t1.tableId, t1.qrVersion, sig1, customerName = "Biniyam"),
    ) as QrRepoResult.Success).value
    val ord = (qrRepo.submitCustomerOrder(
      QrOrderSubmitRequest(
        businessId = bizId,
        tableId = t1.tableId,
        qrVersion = t1.qrVersion,
        sig = sig1,
        sessionToken = hs.sessionToken,
        idempotencyKey = "cms-order-001",
        items = listOf(OrderSubmissionItemInput("prod_kitfo", 2)),
      ),
    ) as QrRepoResult.Success).value
    assertEquals(60_000L, ord.totalMinor)
    assertEquals(QrPaymentStatus.UNPAID, ord.paymentStatus)

    val staffToken = qrRepo.getOrCreateStaffToken(bizId)
    assertEquals(
      403,
      rawHttp(
        port,
        "POST",
        "/api/qr/v1/staff/orders/settle",
        """{"orderId":"${ord.orderId}"}""",
        mapOf(QrOrderingContract.STAFF_TOKEN_HEADER to staffToken),
      ).code,
    )
    qrRepo.createOrUpdateStaffAccount(cashierSession(), bizId, "wtr_cms", "Hanna", StaffRole.WAITER, "5555".toCharArray())
    val reportRes = qrRepo.reportCollectedPayment(
      businessId = bizId,
      orderId = ord.orderId,
      methodLabel = "CASH",
      amountMinor = 60_000L,
      note = "Waiter reported",
      staffId = "wtr_cms",
      staffName = "Hanna",
      actorRole = StaffRole.WAITER,
    ) as QrRepoResult.Success
    assertEquals(QrPaymentStatus.UNPAID, reportRes.value.paymentStatus)

    val settled = qrRepo.settleOrderAsCashSale(cashierSession(), bizId, ord.orderId, 60_000L) as QrRepoResult.Success
    assertEquals(QrPaymentStatus.PAID, settled.value.order.paymentStatus)
    assertEquals(10, coreDb.catalogDao().getProductById(bizId, "prod_kitfo")?.stockQuantity)
  }

  @Test
  fun htmlBuilderEscapesInjectedBusinessAndTableNames() {
    val html = QrMenuWebPageBuilder.buildHtml(
      businessName = "Bad <script>alert(1)</script> 'Cafe'",
      tableName = "T<img src=x onerror=alert(2)>",
      businessNameAmharic = "ምግብ \"<b>ቤት</b>\"",
      defaultLanguage = "am",
      currencySymbol = "ብር",
    )
    assertFalse(html.contains("<script>alert(1)</script>"))
    assertFalse(html.contains("<img src=x onerror=alert(2)>"))
    assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
  }

  private data class HttpRes(val code: Int, val headers: Map<String, String>, val body: String)

  private fun rawHttp(port: Int, method: String, path: String, body: String?, headers: Map<String, String>): HttpRes {
    val bytes = body?.toByteArray(Charsets.UTF_8)
    Socket().use { sock ->
      sock.connect(InetSocketAddress("127.0.0.1", port), 3000)
      sock.soTimeout = 5000
      val req = buildString {
        append("$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n")
        headers.forEach { (k, v) -> append("$k: $v\r\n") }
        if (bytes != null) {
          append("Content-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n")
        }
        append("\r\n")
      }
      val out = sock.getOutputStream()
      out.write(req.toByteArray(Charsets.US_ASCII))
      if (bytes != null) out.write(bytes)
      out.flush()
      val input = BufferedInputStream(sock.getInputStream())
      val status = readLine(input)!!
      val code = status.split(' ')[1].toInt()
      val respHeaders = HashMap<String, String>()
      var len = -1
      while (true) {
        val h = readLine(input) ?: break
        if (h.isEmpty()) break
        val idx = h.indexOf(':')
        if (idx > 0) {
          val k = h.substring(0, idx).trim().lowercase()
          val v = h.substring(idx + 1).trim()
          respHeaders[k] = v
          if (k == "content-length") len = v.toIntOrNull() ?: -1
        }
      }
      val baos = ByteArrayOutputStream()
      val buf = ByteArray(4096)
      while (len != 0) {
        val rem = if (len > 0) len - baos.size() else buf.size
        if (rem <= 0) break
        val n = input.read(buf, 0, minOf(buf.size, rem))
        if (n < 0) break
        baos.write(buf, 0, n)
      }
      return HttpRes(code, respHeaders, baos.toString("UTF-8"))
    }
  }

  private fun readLine(input: BufferedInputStream): String? {
    val out = ByteArrayOutputStream(128)
    while (true) {
      val b = input.read()
      if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
      if (b == '\n'.code) break
      if (b != '\r'.code) out.write(b)
    }
    return out.toString("US-ASCII")
  }
}

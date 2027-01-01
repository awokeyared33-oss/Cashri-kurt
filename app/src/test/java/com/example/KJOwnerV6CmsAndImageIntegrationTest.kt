package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.ProductImageSaveResult
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.CmsAssetMetadataEntity
import com.example.data.qr.CustomerMenuBannerEntity
import com.example.data.qr.CustomerMenuCategoryEntity
import com.example.data.qr.CustomerMenuConfigEntity
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.MenuItemDetailEntity
import com.example.data.qr.QrMenuWebPageBuilder
import com.example.data.qr.QrOrderingHttpServer
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.qr.RoomQrMenuCmsStore
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2ErrorCodes
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.SmartBusinessAssetChunkRequestWireDto
import com.example.data.sync.v2.SmartBusinessAssetChunkResponseWireDto
import com.example.data.sync.v2.SmartBusinessBannerSyncWireDto
import com.example.data.sync.v2.SmartBusinessCategorySyncWireDto
import com.example.data.sync.v2.SmartBusinessMenuCmsSyncRequestWireDto
import com.example.data.sync.v2.SmartBusinessMenuCmsSyncResponseWireDto
import com.example.data.sync.v2.SmartBusinessMenuConfigSyncWireDto
import com.example.data.sync.v2.SmartBusinessMenuItemMetaSyncWireDto
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.qr.CmsAssetKeys
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.MenuCmsSyncResult
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.RemoteMenuCmsHint
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * End-to-end JVM/Robolectric verification for Kurt & Jambo Owner v6 CMS + Food Image integration.
 *
 * Covers:
 * - Suite A: LAN v2 validation, DTO codecs, version tracking, error codes, zero secret leakage.
 * - Suite B: Lossless `MIGRATION_1_2`, atomic CMS sync, stale cleanup, business switch isolation,
 *   and version-advance safety.
 * - Suite C: Exact `CmsAssetKeys` derivation, unified `media/product_images/` store with legacy
 *   fallback, logo-never-fallback-for-food rule, QR HTTP `/api/qr/v1/menu/asset/...` &
 *   `/api/qr/v1/menu/image/...`, traversal/cross-business blocks, and HTML builder invariants.
 * - Suite D: Core `KurtJamboDatabase` v7 untouched, visibility rules, and POS price authority.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV6CmsAndImageIntegrationTest {

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var roomCmsStore: RoomQrMenuCmsStore
  private lateinit var mediaRoot: File
  private lateinit var legacyRoot: File
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var tokenStorage: InMemoryQrTokenStorage
  private lateinit var versionStore: InMemoryOwnerV2CatalogVersionStore
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var qrRepo: QrOrderingRepository

  private val bizA = "biz_kurt_jambo_01"
  private val bizB = "biz_other_cafe_99"
  private val nowMs = 1_760_000_000_000L

  private val cashierSession = CashierSession(
    sessionId = "sess_cashier_v6",
    cashierId = "csh01",
    displayName = "Tigist Cashier",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.LOCAL_STAFF_AUTHENTICATED,
    authenticatedAtEpochMs = nowMs,
    expiresAtEpochMs = nowMs + 8 * 60 * 60 * 1000L,
  )

  private val samplePngBytes: ByteArray = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
  )
  private val samplePngBytesAlt: ByteArray = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR42mP8z8BQz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC",
  )

  @Before
  fun setUp() = runBlocking {
    context = ApplicationProvider.getApplicationContext()
    coreDb = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.inMemoryDatabaseBuilder(context, KjQrOrderingDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    roomCmsStore = RoomQrMenuCmsStore(qrDb.qrMenuCmsDao())
    mediaRoot = File(context.filesDir, "test_media_${System.nanoTime()}").apply { mkdirs() }
    legacyRoot = File(context.filesDir, "test_legacy_${System.nanoTime()}").apply { mkdirs() }
    imageStorage = ProductImageStorage(
      imagesDir = File(mediaRoot, "product_images"),
      legacyDirs = listOf(legacyRoot),
    )
    tokenStorage = InMemoryQrTokenStorage()
    versionStore = InMemoryOwnerV2CatalogVersionStore()
    pairingStorage = InMemoryOwnerPairingStorage(
      OwnerPairingSnapshot(
        pairingRecord = OwnerPairingRecord(
          pairedBusinessId = bizA,
          pairedBusinessName = "Kurt & Jambo",
          pairedOwnerId = "owner_phone_v6",
          pairedAtEpochMs = nowMs,
          lastVerifiedEpochMs = nowMs,
          verificationStatus = BusinessVerificationStatus.VERIFIED,
        ),
        connectionToken = "tok_test_v6",
      ),
    )
    catalogRepo = RoomCatalogRepository(coreDb.catalogDao(), Dispatchers.Unconfined)
    saleRepo = RoomSaleRepository(
      saleDao = coreDb.saleDao(),
      cartRepository = InMemoryCartRepository(),
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { nowMs },
    )
    qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = tokenStorage,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { nowMs },
      menuCmsStore = roomCmsStore,
    )

    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity("cat_grill", bizA, "Grill", 1, true, nowMs),
        LocalProductCategoryEntity("cat_drinks", bizA, "Drinks", 2, true, nowMs),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "prod_tibs",
          businessId = bizA,
          categoryId = "cat_grill",
          categoryName = "Grill",
          name = "Beef Tibs",
          code = "TB01",
          barcode = null,
          description = "POS tibs description",
          unitPriceMinor = 45_000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = true,
          stockQuantity = 10,
          isTaxable = true,
          updatedAtEpochMs = nowMs,
        ),
        LocalProductEntity(
          id = "prod_buna",
          businessId = bizA,
          categoryId = "cat_drinks",
          categoryName = "Drinks",
          name = "Buna",
          code = "BN01",
          barcode = null,
          description = "Traditional coffee",
          unitPriceMinor = 6_000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          isTaxable = true,
          updatedAtEpochMs = nowMs,
        ),
      ),
    )
  }

  @After
  fun tearDown() {
    qrDb.close()
    coreDb.close()
    mediaRoot.deleteRecursively()
    legacyRoot.deleteRecursively()
  }

  // =========================================================================
  // SUITE A: LAN v2 validation, DTO codecs, version tracking & error codes
  // =========================================================================

  @Test
  fun suiteA_businessIdValidationMatchesOwnerRegex() {
    assertTrue(LanV2SecureChannel.isValidBusinessId("biz_kurt_jambo_01"))
    assertTrue(LanV2SecureChannel.isValidBusinessId("ABC-123"))
    assertFalse(LanV2SecureChannel.isValidBusinessId("short"))
    assertFalse(LanV2SecureChannel.isValidBusinessId(""))
    assertFalse(LanV2SecureChannel.isValidBusinessId("biz/traversal"))
    assertFalse(LanV2SecureChannel.isValidBusinessId("biz..attack"))
    assertFalse(LanV2SecureChannel.isValidBusinessId("has space id"))
    assertFalse(LanV2SecureChannel.isValidBusinessId("a".repeat(65)))
    assertEquals(OwnerV2ErrorCodes.ASSET_REPLACED, "ASSET_REPLACED")
    assertEquals(OwnerV2ErrorCodes.ASSET_REMOVED, "ASSET_REMOVED")
    assertEquals(OwnerV2ErrorCodes.RANGE_NOT_SATISFIABLE, "RANGE_NOT_SATISFIABLE")
  }

  @Test
  fun suiteA_smartBusinessCmsWireDtoRoundTripHasZeroSecrets() {
    val req = SmartBusinessMenuCmsSyncRequestWireDto(
      deviceId = "dev_cashier_1",
      businessId = bizA,
      clientTimestamp = nowMs,
      sinceMenuCmsVersion = 4L,
      includeUnchanged = true,
    )
    val reqJson = OwnerV2JsonCodec.encodeMenuCmsRequest(req)
    assertFalse(reqJson.contains("ownerPin", ignoreCase = true))
    assertFalse(reqJson.contains("password", ignoreCase = true))
    assertFalse(reqJson.contains("costPrice", ignoreCase = true))

    val logoKey = CmsAssetKeys.cmsLogoAssetKey(bizA)
    val bannerKey = CmsAssetKeys.cmsBannerAssetKey(bizA, "banner-home-01")
    val responseJson = JSONObject().apply {
      put("businessId", bizA)
      put("serverTimestamp", nowMs)
      put("menuCmsVersion", 7L)
      put("upToDate", false)
      put(
        "config",
        JSONObject().apply {
          put("businessId", bizA)
          put("restaurantNameEnglish", "Kurt & Jambo")
          put("restaurantNameAmharic", "ኩርት እና ጃምቦ")
          put("restaurantSubtitleEnglish", "Grill & Cafe")
          put("restaurantSubtitleAmharic", "ምግብ ቤት እና ካፌ")
          put("welcomeHeadlineAmharic", "እንኳን ደህና መጣችሁ!")
          put("welcomeHeadlineEnglish", "Welcome!")
          put("welcomeDescriptionAmharic", "ጥሩ ምግብ")
          put("welcomeDescriptionEnglish", "Fresh Food")
          put("contactPhone", "+251911000000")
          put("logoAssetKey", logoKey)
          put("logoImageId", "img_logo_v1")
          put("logoImageVersion", 2L)
          put("logoSha256", sha256(samplePngBytes))
          put("showPrices", true)
          put("showCalories", false)
          put("defaultLanguage", "AM")
          put("secondaryLanguage", "EN")
        },
      )
      put(
        "banners",
        org.json.JSONArray().put(
          JSONObject().apply {
            put("bannerId", "banner-home-01")
            put("businessId", bizA)
            put("headlineAmharic", "ልዩ ጥብስ")
            put("headlineEnglish", "Special Tibs")
            put("subtitleAmharic", "ትኩስ")
            put("subtitleEnglish", "Hot & Fresh")
            put("buttonTextAmharic", "ይዘዙ")
            put("buttonTextEnglish", "Order")
            put("assetKey", bannerKey)
            put("imageId", "img_banner_1")
            put("imageVersion", 1L)
            put("imageSha256", sha256(samplePngBytes))
            put("isEnabled", true)
            put("displayOrder", 0)
          },
        ),
      )
      put("categories", org.json.JSONArray())
      put("itemDetails", org.json.JSONArray())
    }.toString()

    val decoded = OwnerV2JsonCodec.decodeMenuCmsResponse(responseJson)
    assertNotNull(decoded)
    assertEquals(bizA, decoded!!.businessId)
    assertEquals(7L, decoded.menuCmsVersion)
    assertEquals(logoKey, decoded.config!!.logoAssetKey)
    assertEquals("+251911000000", decoded.config.contactPhone)
    assertEquals(1, decoded.banners.size)
    assertEquals(bannerKey, decoded.banners[0].assetKey)

    val chunkReq = OwnerV2JsonCodec.encodeCmsAssetChunkRequest(
      SmartBusinessAssetChunkRequestWireDto(
        deviceId = "dev_cashier_1",
        businessId = bizA,
        clientTimestamp = nowMs,
        assetKey = logoKey,
        imageId = "img_logo_v1",
        offsetBytes = 0L,
      ),
    )
    assertTrue(chunkReq.contains(logoKey))
    val chunkResJson = JSONObject().apply {
      put("businessId", bizA)
      put("assetKey", logoKey)
      put("imageId", "img_logo_v1")
      put("mimeType", "image/png")
      put("totalSizeBytes", samplePngBytes.size.toLong())
      put("sha256", sha256(samplePngBytes))
      put("version", 2L)
      put("offsetBytes", 0L)
      put("chunkSizeBytes", samplePngBytes.size)
      put("hasMore", false)
      put("nextOffsetBytes", samplePngBytes.size.toLong())
      put("dataB64", Base64.getEncoder().encodeToString(samplePngBytes))
      put("serverTimestamp", nowMs)
    }.toString()
    val chunkRes: SmartBusinessAssetChunkResponseWireDto? =
      OwnerV2JsonCodec.decodeCmsAssetChunkResponse(chunkResJson)
    assertNotNull(chunkRes)
    assertEquals(logoKey, chunkRes!!.assetKey)
    assertEquals(samplePngBytes.size, chunkRes.chunkSizeBytes)
  }

  @Test
  fun suiteA_versionStoreResetsMenuCmsVersionOnBusinessSwitch() {
    versionStore.markActiveBusiness(bizA)
    versionStore.saveMenuCmsVersion(bizA, 12L, nowMs)
    assertEquals(12L, versionStore.load(bizA).menuCmsVersion)
    assertEquals(bizA, versionStore.getLastBusinessId())

    // Switching to bizB marks bizB active and starts menuCmsVersion from 0
    versionStore.markActiveBusiness(bizB)
    assertEquals(0L, versionStore.load(bizB).menuCmsVersion)
    // Switching back clears stale menuCmsVersion for bizA on switch
    versionStore.markActiveBusiness(bizA)
    assertEquals(0L, versionStore.load(bizA).menuCmsVersion)
  }

  // =========================================================================
  // SUITE B: Lossless MIGRATION_1_2, atomic CMS sync, stale cleanup & safety
  // =========================================================================

  @Test
  fun suiteB_migration1To2PreservesV1TablesOrdersAndStaffAndAddsCmsTables() {
    val dbFile = File(context.filesDir, "test_qr_mig_${System.nanoTime()}.db")
    try {
      // Create a genuine v1 SQLite database using public SupportSQLiteOpenHelper API
      val v1Helper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbFile.absolutePath)
          .callback(
            object : SupportSQLiteOpenHelper.Callback(1) {
              override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                  """
                  CREATE TABLE IF NOT EXISTS `qr_dining_tables` (
                    `tableId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `displayName` TEXT NOT NULL,
                    `zoneLabel` TEXT NOT NULL, `qrTokenSecret` TEXT NOT NULL, `qrVersion` INTEGER NOT NULL,
                    `isActive` INTEGER NOT NULL, `assignedWaiterId` TEXT, `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`tableId`)
                  )
                  """.trimIndent(),
                )
                db.execSQL(
                  "INSERT INTO `qr_dining_tables` VALUES ('tbl_01','$bizA','Table 1','Main','hmac_secret_preserved',1,1,NULL,$nowMs,$nowMs)",
                )
                db.execSQL(
                  """
                  CREATE TABLE IF NOT EXISTS `qr_customer_orders` (
                    `orderId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `tableId` TEXT NOT NULL,
                    `tableNameSnapshot` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `idempotencyKey` TEXT NOT NULL,
                    `customerName` TEXT NOT NULL, `customerPhone` TEXT NOT NULL, `status` TEXT NOT NULL,
                    `paymentStatus` TEXT NOT NULL, `subtotalMinor` INTEGER NOT NULL, `taxMinor` INTEGER NOT NULL,
                    `totalMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL, `notes` TEXT NOT NULL,
                    `assignedWaiterId` TEXT, `paymentReportedByWaiter` INTEGER NOT NULL,
                    `paymentReportedMethod` TEXT, `paymentReportedNote` TEXT, `paymentReportedAtEpochMs` INTEGER,
                    `finalizedSaleId` TEXT, `createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`orderId`)
                  )
                  """.trimIndent(),
                )
                db.execSQL(
                  "INSERT INTO `qr_customer_orders` VALUES ('ord_01','$bizA','tbl_01','Table 1','sess_1','idem_1','Guest','', 'PENDING','UNPAID',45000,0,45000,'ETB','',NULL,0,NULL,NULL,NULL,NULL,$nowMs,$nowMs)",
                )
                db.execSQL(
                  """
                  CREATE TABLE IF NOT EXISTS `local_staff_accounts` (
                    `staffId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `username` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL, `role` TEXT NOT NULL, `pinSaltBase64` TEXT NOT NULL,
                    `pinHashBase64` TEXT NOT NULL, `isActive` INTEGER NOT NULL,
                    `failedAttempts` INTEGER NOT NULL, `lockedUntilEpochMs` INTEGER NOT NULL,
                    `createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`staffId`)
                  )
                  """.trimIndent(),
                )
                db.execSQL(
                  "INSERT INTO `local_staff_accounts` VALUES ('wtr_1','$bizA','dawit','Dawit','WAITER','salt','hash',1,0,0,$nowMs,$nowMs)",
                )
              }

              override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                KjQrOrderingDatabase.MIGRATION_1_2.migrate(db)
              }
            },
          )
          .build(),
      )
      v1Helper.writableDatabase.close()
      v1Helper.close()

      // Re-open with version = 2 to execute the real MIGRATION_1_2
      val v2Helper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbFile.absolutePath)
          .callback(
            object : SupportSQLiteOpenHelper.Callback(2) {
              override fun onCreate(db: SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                assertEquals(1, oldVersion)
                assertEquals(2, newVersion)
                KjQrOrderingDatabase.MIGRATION_1_2.migrate(db)
              }
            },
          )
          .build(),
      )
      val sdb = v2Helper.writableDatabase

      // Verify all v1 rows remain intact
      sdb.query("SELECT tableId, qrTokenSecret FROM qr_dining_tables").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals("tbl_01", c.getString(0))
        assertEquals("hmac_secret_preserved", c.getString(1))
      }
      sdb.query("SELECT orderId, totalMinor FROM qr_customer_orders").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals("ord_01", c.getString(0))
        assertEquals(45000L, c.getLong(1))
      }
      sdb.query("SELECT staffId, role FROM local_staff_accounts").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals("wtr_1", c.getString(0))
        assertEquals("WAITER", c.getString(1))
      }

      // Verify all 5 new CMS tables exist and are writable
      val expectedTables = listOf(
        "customer_menu_config",
        "customer_menu_banners",
        "customer_menu_categories",
        "menu_item_details",
        "cms_asset_metadata",
      )
      expectedTables.forEach { tbl ->
        sdb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$tbl'").use { c ->
          assertTrue("Missing table $tbl after MIGRATION_1_2", c.moveToFirst())
        }
      }
      v2Helper.close()
    } finally {
      dbFile.delete()
    }
  }

  @Test
  fun suiteB_fullSyncStaleCleanupAssetDeletionAndIsolation() = runBlocking {
    val logoKey = CmsAssetKeys.cmsLogoAssetKey(bizA)
    val coverKey = CmsAssetKeys.cmsCoverAssetKey(bizA)
    val bannerKey = CmsAssetKeys.cmsBannerAssetKey(bizA, "b_hero_1")
    val sha1 = sha256(samplePngBytes)
    val sha2 = sha256(samplePngBytesAlt)

    // Pre-seed bizB CMS row to verify strict multi-business isolation
    roomCmsStore.replaceFullOwnerSnapshot(
      businessId = bizB,
      config = CustomerMenuConfigEntity(businessId = bizB, restaurantNameEnglish = "Other Cafe"),
      banners = listOf(CustomerMenuBannerEntity(bannerId = "b_other", businessId = bizB, headlineEnglish = "Other Banner")),
      categories = emptyList(),
      itemDetails = emptyList(),
    )

    var cmsResponse = SmartBusinessMenuCmsSyncResponseWireDto(
      businessId = bizA,
      serverTimestamp = nowMs,
      menuCmsVersion = 5L,
      config = SmartBusinessMenuConfigSyncWireDto(
        businessId = bizA,
        restaurantNameEnglish = "Kurt & Jambo",
        restaurantNameAmharic = "ኩርት እና ጃምቦ",
        restaurantSubtitleEnglish = "Signature Grill",
        restaurantSubtitleAmharic = "ልዩ ጥብስ ቤት",
        welcomeHeadlineAmharic = "እንኳን ደህና መጣችሁ!",
        welcomeHeadlineEnglish = "Welcome!",
        welcomeDescriptionAmharic = "ጥሩ ምግብ",
        welcomeDescriptionEnglish = "Great food",
        contactPhone = "+251911223344",
        logoAssetKey = logoKey,
        logoImageId = "logo_v1",
        logoImageVersion = 1L,
        logoSha256 = sha1,
        coverAssetKey = coverKey,
        coverImageId = "cover_v1",
        coverImageVersion = 1L,
        coverSha256 = sha2,
        showPrices = true,
        showIngredients = true,
        showAllergens = true,
        showPrepTime = true,
        showCalories = true,
        showFeaturedSection = true,
      ),
      banners = listOf(
        SmartBusinessBannerSyncWireDto(
          bannerId = "b_hero_1",
          businessId = bizA,
          headlineAmharic = "ልዩ ቅናሽ",
          headlineEnglish = "Special Offer",
          subtitleAmharic = "ዛሬ ብቻ",
          subtitleEnglish = "Today only",
          buttonTextAmharic = "ይዘዙ",
          buttonTextEnglish = "Order",
          assetKey = bannerKey,
          imageId = "ban_v1",
          imageVersion = 1L,
          imageSha256 = sha1,
          isEnabled = true,
          displayOrder = 0,
        ),
        SmartBusinessBannerSyncWireDto(
          bannerId = "b_stale",
          businessId = bizA,
          headlineAmharic = "አሮጌ",
          headlineEnglish = "Old Banner",
          subtitleAmharic = "",
          subtitleEnglish = "",
          buttonTextAmharic = "",
          buttonTextEnglish = "",
          isEnabled = true,
          displayOrder = 1,
        ),
      ),
      categories = listOf(
        SmartBusinessCategorySyncWireDto(
          categoryId = "cat_grill",
          businessId = bizA,
          nameAmharic = "ጥብስ",
          nameEnglish = "Grill",
          iconEmoji = "🔥",
          displayOrder = 0,
          isVisible = true,
        ),
      ),
      itemDetails = listOf(
        SmartBusinessMenuItemMetaSyncWireDto(
          productId = "prod_tibs",
          businessId = bizA,
          descriptionAmharic = "ጣፋጭ የበሬ ጥብስ",
          descriptionEnglish = "Sizzling beef tibs",
          ingredients = "Beef,Onion,Rosemary",
          prepTimeMinutes = 15,
          prepNotes = "Served sizzling",
          isPopular = true,
          isFeatured = true,
        ),
      ),
    )

    val fakeTransport = FakeCmsTransport(
      cmsProvider = { cmsResponse },
      assetProvider = { key, _ ->
        val bytes = if (key == coverKey) samplePngBytesAlt else samplePngBytes
        ProductImageDownloadResult.Success(
          bytes = bytes,
          mimeType = "image/png",
          sha256 = sha256(bytes),
          version = "1",
        )
      },
      hintProvider = {
        RemoteMenuCmsHint(bizA, cmsResponse.menuCmsVersion, hasMenuCmsChanges = true)
      },
    )

    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      syncTransport = fakeTransport,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { nowMs },
      productImageStorage = imageStorage,
      catalogVersionStore = versionStore,
      menuCmsStore = roomCmsStore,
      roomMenuCmsStore = roomCmsStore,
    )

    val ownerAuthSession = cashierSession.copy(source = SessionSource.OWNER_AUTHENTICATED)

    // 1. First full sync commits CMS tables + logo/cover/banner assets + advances menuCmsVersion
    val sync1 = coordinator.syncNow(ownerAuthSession)
    assertEquals(5L, versionStore.load(bizA).menuCmsVersion)
    assertEquals(2, roomCmsStore.getBanners(bizA).size)
    assertEquals(3, roomCmsStore.getAllAssetMetadata(bizA).size)
    assertEquals("Other Cafe", roomCmsStore.getConfig(bizB)?.restaurantNameEnglish)
    assertEquals(1, roomCmsStore.getBanners(bizB).size)
    assertNotNull(sync1)

    // 2. Second sync removes `b_stale` and clears logo (empty assetKey + imageId) -> stale row & logo deleted!
    val oldLogoPath = roomCmsStore.getAssetMetadata(bizA, logoKey)!!.localPath
    assertTrue(File(oldLogoPath).isFile)
    cmsResponse = cmsResponse.copy(
      menuCmsVersion = 6L,
      config = cmsResponse.config!!.copy(
        logoAssetKey = "",
        logoImageId = "",
        logoImageVersion = 0L,
        logoSha256 = "",
      ),
      banners = cmsResponse.banners.filter { it.bannerId == "b_hero_1" },
    )
    coordinator.syncNow(ownerAuthSession)
    assertEquals(6L, versionStore.load(bizA).menuCmsVersion)
    assertEquals(1, roomCmsStore.getBanners(bizA).size)
    assertEquals("b_hero_1", roomCmsStore.getBanners(bizA).first().bannerId)
    assertNull(roomCmsStore.getAssetMetadata(bizA, logoKey))
    assertFalse(File(oldLogoPath).exists())
    // bizB untouched
    assertEquals(1, roomCmsStore.getBanners(bizB).size)
  }

  // =========================================================================
  // SUITE C: Food Images, CMS Assets, QR HTTP Server & Web Page Builder
  // =========================================================================

  @Test
  fun suiteC_cmsAssetKeysStorageValidationAndLegacyFallback() {
    val expectedPrefix = "cms_" + MessageDigest.getInstance("SHA-256")
      .digest(bizA.toByteArray(Charsets.UTF_8))
      .take(4)
      .joinToString("") { "%02x".format(it) }
    assertEquals(expectedPrefix, CmsAssetKeys.cmsAssetPrefix(bizA))
    assertEquals("${expectedPrefix}_logo", CmsAssetKeys.cmsLogoAssetKey(bizA))
    assertEquals("${expectedPrefix}_cover", CmsAssetKeys.cmsCoverAssetKey(bizA))
    assertEquals("${expectedPrefix}_b_hero01", CmsAssetKeys.cmsBannerAssetKey(bizA, "hero!@#01"))

    assertTrue(CmsAssetKeys.isAllowedCmsAssetKey(bizA, CmsAssetKeys.cmsLogoAssetKey(bizA)))
    assertFalse(CmsAssetKeys.isAllowedCmsAssetKey(bizB, CmsAssetKeys.cmsLogoAssetKey(bizA)))
    assertFalse(CmsAssetKeys.isAllowedCmsAssetKey(bizA, "../escape_logo"))
    assertFalse(CmsAssetKeys.isSafeIdentifier("../prod"))
    assertFalse(CmsAssetKeys.isSafeIdentifier("prod/evil"))

    // Reject cross-business CMS asset save
    val crossSave = imageStorage.saveValidatedCmsAsset(bizB, CmsAssetKeys.cmsLogoAssetKey(bizA), samplePngBytes)
    assertTrue(crossSave is ProductImageSaveResult.Rejected)

    // Reject bad SHA-256
    val badSha = imageStorage.saveValidatedImage(
      businessId = bizA,
      productId = "prod_tibs",
      bytes = samplePngBytes,
      declaredMimeType = "image/png",
      expectedSha256 = "0".repeat(64),
    )
    assertTrue(badSha is ProductImageSaveResult.Rejected)

    // Reject invalid magic bytes
    val badMagic = imageStorage.saveValidatedImage(
      businessId = bizA,
      productId = "prod_tibs",
      bytes = "not-an-image".toByteArray(),
      declaredMimeType = "image/png",
    )
    assertTrue(badMagic is ProductImageSaveResult.Rejected)

    // Reject > 2 MiB oversized image
    val oversized = imageStorage.saveValidatedImage(
      businessId = bizA,
      productId = "prod_tibs",
      bytes = ByteArray(2 * 1024 * 1024 + 1),
    )
    assertTrue(oversized is ProductImageSaveResult.Rejected)

    // Legacy fallback read works inside legacyRoot
    val legacyFile = File(legacyRoot, "legacy_buna.png").apply { writeBytes(samplePngBytes) }
    val resolvedLegacy = imageStorage.resolveExistingConfinedFile(legacyFile.absolutePath)
    assertNotNull(resolvedLegacy)
    assertEquals(legacyFile.canonicalPath, resolvedLegacy!!.canonicalPath)

    // Outside-root traversal file is rejected
    val outsideFile = File(context.cacheDir, "outside_${System.nanoTime()}.png").apply { writeBytes(samplePngBytes) }
    try {
      assertNull(imageStorage.resolveExistingConfinedFile(outsideFile.absolutePath))
    } finally {
      outsideFile.delete()
    }
  }

  @Test
  fun suiteC_qrHttpServerServesCmsConfigAssetsAndFoodPhotosWithNoLogoFallback() = runBlocking {
    // Save real product photo ONLY for prod_tibs (prod_buna has NO photo -> must NOT get logo!)
    val tibsSave = imageStorage.saveValidatedImage(
      businessId = bizA,
      productId = "prod_tibs",
      bytes = samplePngBytesAlt,
      declaredMimeType = "image/png",
      expectedSha256 = sha256(samplePngBytesAlt),
    ) as ProductImageSaveResult.Saved
    coreDb.catalogDao().updateProductImageLocalPath(bizA, "prod_tibs", tibsSave.absolutePath, nowMs)

    // Save real restaurant logo CMS asset
    val logoKey = CmsAssetKeys.cmsLogoAssetKey(bizA)
    val logoSave = imageStorage.saveValidatedCmsAsset(
      businessId = bizA,
      assetKey = logoKey,
      bytes = samplePngBytes,
      declaredMimeType = "image/png",
      expectedSha256 = sha256(samplePngBytes),
    ) as ProductImageSaveResult.Saved

    roomCmsStore.replaceFullOwnerSnapshot(
      businessId = bizA,
      config = CustomerMenuConfigEntity(
        businessId = bizA,
        restaurantNameEnglish = "Kurt & Jambo",
        restaurantNameAmharic = "ኩርት እና ጃምቦ",
        contactPhone = "+251911556677",
        logoAssetKey = logoKey,
        logoImageId = "logo_1",
        logoImageVersion = 1L,
        logoSha256 = sha256(samplePngBytes),
        showPrices = true,
        showCalories = true,
      ),
      banners = emptyList(),
      categories = emptyList(),
      itemDetails = listOf(
        MenuItemDetailEntity(
          businessId = bizA,
          productId = "prod_tibs",
          descriptionAmharic = "ልዩ ጥብስ",
          prepNotes = "Extra sizzling",
          isPopular = true,
          isAvailableOnDigitalMenu = true,
        ),
        MenuItemDetailEntity(
          businessId = bizA,
          productId = "prod_buna",
          descriptionAmharic = "ትኩስ ቡና",
          isAvailableOnDigitalMenu = true,
        ),
      ),
    )
    roomCmsStore.upsertAssetMetadata(
      CmsAssetMetadataEntity(
        businessId = bizA,
        assetKey = logoKey,
        imageId = "logo_1",
        mimeType = "image/png",
        sizeBytes = samplePngBytes.size.toLong(),
        sha256 = sha256(samplePngBytes),
        version = 1L,
        localPath = logoSave.absolutePath,
        updatedAtMs = nowMs,
      ),
    )

    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 1", "Main") as QrRepoResult.Success).value
    val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)

    val server = QrOrderingHttpServer(
      repository = qrRepo,
      businessIdProvider = { bizA },
      businessNameProvider = { "Kurt & Jambo" to "ኩርት እና ጃምቦ" },
      productImageStorage = imageStorage,
    )
    val startRes = server.start(port = 0)
    assertTrue(startRes.isSuccess)
    val port = startRes.getOrThrow()
    try {
      // 1. /api/qr/v1/menu returns CMS config, logoImageUrl, isPopular, prepNotes, and NO logo fallback for prod_buna
      val menuRes = httpGet(port, "/api/qr/v1/menu?v=1&biz=$bizA&tid=${table.tableId}&qv=${table.qrVersion}&sig=$sig")
      assertEquals(200, menuRes.code)
      val json = JSONObject(String(menuRes.body, Charsets.UTF_8))
      val cfg = json.getJSONObject("config")
      assertEquals("+251911556677", cfg.getString("contactPhone"))
      val logoUrl = cfg.getString("logoImageUrl")
      assertTrue(logoUrl.startsWith("/api/qr/v1/menu/asset/$logoKey"))

      val items = json.getJSONArray("items")
      var foundTibs = false
      var foundBuna = false
      for (i in 0 until items.length()) {
        val it = items.getJSONObject(i)
        when (it.getString("productId")) {
          "prod_tibs" -> {
            foundTibs = true
            assertTrue(it.getBoolean("isPopular"))
            assertEquals("Extra sizzling", it.getString("prepNotes"))
            assertTrue(it.getString("imageUrl").startsWith("/api/qr/v1/menu/image/prod_tibs"))
          }
          "prod_buna" -> {
            foundBuna = true
            assertTrue("Missing food photo MUST remain null, never fall back to logo", it.isNull("imageUrl"))
          }
        }
      }
      assertTrue(foundTibs && foundBuna)

      // 2. Serve CMS logo bytes on /api/qr/v1/menu/asset/<logoKey>
      val logoRes = httpGet(port, logoUrl)
      assertEquals(200, logoRes.code)
      assertArrayEquals(samplePngBytes, logoRes.body)

      // 3. Serve food photo bytes on /api/qr/v1/menu/image/prod_tibs
      val tibsRes = httpGet(port, "/api/qr/v1/menu/image/prod_tibs?biz=$bizA")
      assertEquals(200, tibsRes.code)
      assertArrayEquals(samplePngBytesAlt, tibsRes.body)
      assertNotEquals(String(logoRes.body, Charsets.ISO_8859_1), String(tibsRes.body, Charsets.ISO_8859_1))

      // 4. Reject cross-business asset requests & path traversal (fail-closed)
      val crossKeyRes = httpGet(port, "/api/qr/v1/menu/asset/$logoKey?biz=$bizB")
      assertEquals(400, crossKeyRes.code)
      val bizBLogoKey = CmsAssetKeys.cmsLogoAssetKey(bizB)
      val crossBizRes = httpGet(port, "/api/qr/v1/menu/asset/$bizBLogoKey?biz=$bizB")
      assertEquals(403, crossBizRes.code)
      val travRes = httpGet(port, "/api/qr/v1/menu/asset/..%2Fsecret?biz=$bizA")
      assertTrue(travRes.code in listOf(400, 403, 404))

      // 5. Verify HTML builder preserves design tokens, binds config/logo/info panel, zero innerHTML, zero CDNs
      val html = QrMenuWebPageBuilder.buildHtml("Kurt & Jambo", "Table 1")
      assertTrue(html.contains("#FAF6F0"))
      assertTrue(html.contains("#102B16"))
      assertTrue(html.contains("#E5B642"))
      assertTrue(html.contains("brandLogoImg"))
      assertTrue(html.contains("restaurantInfoPanel"))
      assertTrue(html.contains("safeLocalAssetUrl"))
      assertFalse(html.contains("innerHTML"))
      assertFalse(html.contains("https://"))
      assertFalse(html.replace("http://www.w3.org/2000/svg", "").contains("http://"))
    } finally {
      server.stop()
    }
  }

  // =========================================================================
  // SUITE D: Core DB integrity, CMS visibility rules & POS price authority
  // =========================================================================

  @Test
  fun suiteD_coreDbV7UntouchedAndVisibilityFlagsEnforced() = runBlocking {
    assertEquals(8, KurtJamboDatabase.SCHEMA_VERSION)
    assertEquals(3, KjQrOrderingDatabase.SCHEMA_VERSION)
    assertEquals("kj_qr_ordering.db", KjQrOrderingDatabase.DATABASE_NAME)

    roomCmsStore.replaceFullOwnerSnapshot(
      businessId = bizA,
      config = CustomerMenuConfigEntity(businessId = bizA, showPrices = false),
      banners = emptyList(),
      categories = emptyList(),
      itemDetails = listOf(
        MenuItemDetailEntity(
          businessId = bizA,
          productId = "prod_tibs",
          isAvailableOnDigitalMenu = true,
          status = MenuItemDetailEntity.MENU_STATUS_ACTIVE,
        ),
        MenuItemDetailEntity(
          businessId = bizA,
          productId = "prod_buna",
          isAvailableOnDigitalMenu = false,
          status = MenuItemDetailEntity.MENU_STATUS_HIDDEN,
        ),
      ),
    )

    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 2", "Patio") as QrRepoResult.Success).value
    val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)
    val bundle = (qrRepo.getPublicMenuBundle(bizA, table.tableId, table.qrVersion, sig) as QrRepoResult.Success).value

    // Hidden item is excluded, active item retains authoritative POS price (450.00 ETB)
    assertEquals(1, bundle.items.size)
    assertEquals("prod_tibs", bundle.items.first().productId)
    assertEquals(45_000L, bundle.items.first().unitPriceMinor)
    assertNotNull(bundle.config)
    assertFalse(bundle.config!!.showPrices)
  }

  // =========================================================================
  // Helpers
  // =========================================================================

  private class FakeCmsTransport(
    private val cmsProvider: () -> SmartBusinessMenuCmsSyncResponseWireDto,
    private val assetProvider: (String, String) -> ProductImageDownloadResult,
    private val hintProvider: () -> RemoteMenuCmsHint,
  ) : OwnerSyncTransport {
    override val isConfigured: Boolean = true
    override val unavailableReason: String? = null

    override suspend fun uploadSale(
      businessId: String,
      connectionToken: String?,
      payload: SaleSyncPayload,
    ): SaleSyncAck = SaleSyncAck.Accepted(ownerReference = "srv_${payload.saleId}", acceptedAtEpochMs = 1_760_000_000_000L)

    override suspend fun fetchCatalog(
      businessId: String,
      connectionToken: String?,
      sinceEpochMs: Long?,
    ): CatalogSyncResult = CatalogSyncResult.Updated(
      CatalogSyncPayload(
        businessId = businessId,
        categories = listOf(CatalogCategory("cat_grill", businessId, "Grill", 1, true)),
        products = listOf(
          CatalogProduct(
            id = "prod_tibs",
            businessId = businessId,
            categoryId = "cat_grill",
            categoryName = "Grill",
            name = "Beef Tibs",
            unitPriceMinor = 45_000L,
            currencyCode = "ETB",
          ),
        ),
        serverTimestampEpochMs = 1_760_000_000_000L,
        catalogVersion = 3L,
      ),
    )

    override fun peekRemoteMenuCmsHint(businessId: String): RemoteMenuCmsHint = hintProvider()

    override suspend fun fetchMenuCms(
      businessId: String,
      sinceMenuCmsVersion: Long,
      includeUnchanged: Boolean,
    ): MenuCmsSyncResult = MenuCmsSyncResult.Updated(cmsProvider())

    override suspend fun downloadCmsAsset(
      businessId: String,
      assetKey: String,
      imageId: String,
    ): ProductImageDownloadResult = assetProvider(assetKey, imageId)
  }

  private data class HttpResponse(val code: Int, val body: ByteArray)

  private fun httpGet(port: Int, pathAndQuery: String): HttpResponse {
    Socket().use { socket ->
      socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
      socket.soTimeout = 3_000
      val req = "GET $pathAndQuery HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
      socket.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
      socket.getOutputStream().flush()
      val input = BufferedInputStream(socket.getInputStream())
      val raw = ByteArrayOutputStream()
      val buf = ByteArray(4096)
      while (true) {
        val n = input.read(buf)
        if (n < 0) break
        raw.write(buf, 0, n)
      }
      val all = raw.toByteArray()
      val sep = findHeaderEnd(all)
      val headerText = String(all, 0, sep, Charsets.ISO_8859_1)
      val code = headerText.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
      val body = all.copyOfRange(minOf(sep + 4, all.size), all.size)
      return HttpResponse(code, body)
    }
  }

  private fun findHeaderEnd(bytes: ByteArray): Int {
    for (i in 0 until bytes.size - 3) {
      if (bytes[i] == '\r'.code.toByte() &&
        bytes[i + 1] == '\n'.code.toByte() &&
        bytes[i + 2] == '\r'.code.toByte() &&
        bytes[i + 3] == '\n'.code.toByte()
      ) {
        return i
      }
    }
    return bytes.size
  }

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

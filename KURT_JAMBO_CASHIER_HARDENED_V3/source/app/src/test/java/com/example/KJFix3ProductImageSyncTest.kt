package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.ProductImageSaveResult
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRunResult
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFix3ProductImageSyncTest {

  private lateinit var tempDir: File
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var db: KurtJamboDatabase
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private val bizId = "biz_fix3"

  @Before
  fun setUp() {
    tempDir = Files.createTempDirectory("kj_img_test").toFile()
    imageStorage = ProductImageStorage(File(tempDir, "product_images"))
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(ctx, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    catalogRepo = RoomCatalogRepository(db.catalogDao())
    pairingStorage = InMemoryOwnerPairingStorage()
    pairingStorage.save(
      OwnerPairingSnapshot(
        OwnerPairingRecord(
          pairedBusinessId = bizId,
          pairedBusinessName = "Kurt & Jambo",
          pairedOwnerId = "owner_01",
          pairedAtEpochMs = 1_000L,
          lastVerifiedEpochMs = 1_000L,
          expiresAtEpochMs = null,
          verificationStatus = BusinessVerificationStatus.VERIFIED,
        ),
        "tok_img",
      ),
    )
  }

  @After
  fun tearDown() {
    db.close()
    tempDir.deleteRecursively()
  }

  private fun createPngBytes(color: Int = Color.BLUE): ByteArray {
    val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(color)
    return ByteArrayOutputStream().use { out ->
      bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
      out.toByteArray()
    }
  }

  private fun createJpegBytes(color: Int = Color.RED): ByteArray {
    val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(color)
    return ByteArrayOutputStream().use { out ->
      bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
      out.toByteArray()
    }
  }

  private fun ownerSession(): CashierSession = CashierSession(
    sessionId = "sess_img",
    cashierId = "c_01",
    displayName = "Mina",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = 1_000L,
    expiresAtEpochMs = null,
  )

  @Test
  fun saveReplaceRemoveAndBackupRestoreValidatedImages() {
    val png1 = createPngBytes(Color.BLUE)
    val sha1 = ProductImageStorage.sha256Hex(png1)
    val res1 = imageStorage.saveValidatedImage(
      businessId = bizId,
      productId = "p1",
      bytes = png1,
      declaredMimeType = "image/png",
      expectedSha256 = sha1,
      expectedSizeBytes = png1.size.toLong(),
    )
    assertTrue(res1 is ProductImageSaveResult.Saved)
    val saved1 = res1 as ProductImageSaveResult.Saved
    assertTrue(File(saved1.absolutePath).exists())
    assertTrue(imageStorage.isLocalImageCurrent(saved1.absolutePath, sha1, png1.size.toLong()))

    // Replace with new JPEG
    val jpg2 = createJpegBytes(Color.GREEN)
    val sha2 = ProductImageStorage.sha256Hex(jpg2)
    val res2 = imageStorage.saveValidatedImage(
      businessId = bizId,
      productId = "p1",
      bytes = jpg2,
      declaredMimeType = "image/jpeg",
      expectedSha256 = sha2,
      previousLocalPath = saved1.absolutePath,
    )
    assertTrue(res2 is ProductImageSaveResult.Saved)
    val saved2 = res2 as ProductImageSaveResult.Saved
    assertTrue(File(saved2.absolutePath).exists())
    assertFalse("Old image file should be replaced", File(saved1.absolutePath).exists())

    // Backup listing & restore round-trip
    val listed = imageStorage.listStoredImages()
    assertEquals(1, listed.size)
    assertEquals(sha2, listed.first().sha256)
    assertTrue(imageStorage.removeImageFile(saved2.absolutePath))
    assertFalse(File(saved2.absolutePath).exists())
    val restored = imageStorage.restoreImageFile(listed.first().relativeName, jpg2, sha2)
    assertTrue(restored is ProductImageSaveResult.Saved)
    assertTrue(File((restored as ProductImageSaveResult.Saved).absolutePath).exists())
  }

  @Test
  fun rejectsMalformedOversizedMismatchedHashAndPathTraversal() {
    // Malformed bytes
    val bad = imageStorage.saveValidatedImage(bizId, "p1", "not an image".toByteArray(), "image/png")
    assertTrue(bad is ProductImageSaveResult.Rejected)

    // MIME mismatch (PNG bytes declared as JPEG)
    val png = createPngBytes()
    val mimeMismatch = imageStorage.saveValidatedImage(bizId, "p1", png, "image/jpeg")
    assertTrue(mimeMismatch is ProductImageSaveResult.Rejected)

    // SHA-256 mismatch
    val badSha = imageStorage.saveValidatedImage(bizId, "p1", png, "image/png", expectedSha256 = "0".repeat(64))
    assertTrue(badSha is ProductImageSaveResult.Rejected)

    // Oversized image (> custom limit)
    val smallCapStorage = ProductImageStorage(File(tempDir, "cap"), maxImageBytes = 64)
    val oversized = smallCapStorage.saveValidatedImage(bizId, "p1", png, "image/png")
    assertTrue(oversized is ProductImageSaveResult.Rejected)

    // Path traversal blocked
    assertNull(imageStorage.resolveConfinedFile("../outside.png"))
    assertNull(imageStorage.resolveConfinedFile("/etc/passwd"))
    val badRestore = imageStorage.restoreImageFile("../evil.png", png, ProductImageStorage.sha256Hex(png))
    assertTrue(badRestore is ProductImageSaveResult.Rejected)
  }

  @Test
  fun cleanupInterruptedTempFilesDeletesOnlyTmpFiles() {
    val png = createPngBytes()
    val saved = imageStorage.saveValidatedImage(bizId, "p1", png, "image/png") as ProductImageSaveResult.Saved
    val orphan = File(imageStorage.imagesDir, "orphan.tmp").apply { writeText("partial") }
    assertEquals(1, imageStorage.cleanupInterruptedTempFiles())
    assertFalse(orphan.exists())
    assertTrue(File(saved.absolutePath).exists())
  }

  @Test
  fun catalogSyncDownloadsImagesBestEffortAndPreservesExistingWhenOmitted() = runBlocking {
    val png = createPngBytes(Color.CYAN)
    val sha = ProductImageStorage.sha256Hex(png)
    val cat = CatalogCategory("cat_1", bizId, "Drinks", 1, isActive = true)
    val prod = CatalogProduct(
      id = "p_img_1",
      businessId = bizId,
      categoryId = cat.id,
      categoryName = cat.name,
      name = "Spris",
      unitPriceMinor = 12_000L,
      currencyCode = "ETB",
      isAvailable = true,
    )

    var failImageDownload = false
    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        SaleSyncAck.Accepted(payload.saleId, 2_000L)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(cat),
            products = listOf(prod),
            serverTimestampEpochMs = 2_000L,
            productImageDescriptors = if (failImageDownload) {
              listOf(
                ProductImageDescriptor(
                  productId = prod.id,
                  businessId = bizId,
                  imageId = "img_2",
                  mimeType = "image/png",
                  sizeBytes = 9999L,
                  sha256 = "f".repeat(64),
                ),
              )
            } else {
              listOf(
                ProductImageDescriptor(
                  productId = prod.id,
                  businessId = bizId,
                  imageId = "img_1",
                  mimeType = "image/png",
                  sizeBytes = png.size.toLong(),
                  sha256 = sha,
                ),
              )
            },
          ),
        )
      override suspend fun downloadProductImage(
        businessId: String,
        descriptor: ProductImageDescriptor,
      ): ProductImageDownloadResult = if (failImageDownload) {
        ProductImageDownloadResult.TransientFailure("Image endpoint unavailable")
      } else {
        ProductImageDownloadResult.Success(png, "image/png", sha, "v1")
      }
    }

    val saleRepo = RoomSaleRepository(db.saleDao(), InMemoryCartRepository())
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      productImageStorage = imageStorage,
      clockMs = { 2_000L },
    )

    // 1. Successful catalog + image download
    val res1 = coordinator.syncNow(ownerSession())
    assertTrue(res1 is SyncRunResult.Completed)
    val stored1 = catalogRepo.observeProducts(bizId, null, "", false).first().single()
    assertNotNull(stored1.imageLocalPath)
    assertTrue(File(stored1.imageLocalPath!!).exists())

    // 2. Subsequent catalog sync omits imageLocalPath + image download fails -> catalog still succeeds & old local path kept!
    failImageDownload = true
    val res2 = coordinator.syncNow(ownerSession())
    assertTrue("Catalog sync must not fail due to image download failure", res2 is SyncRunResult.Completed)
    val stored2 = catalogRepo.observeProducts(bizId, null, "", false).first().single()
    assertEquals(stored1.imageLocalPath, stored2.imageLocalPath)
  }

  @Test
  fun protocolCodecDecodesOptionalImageMetadataAndImageResponseSafely() {
    val respJson = """{"businessId":"biz-1","productId":"p1","imageId":"img1","mimeType":"image/png","totalSizeBytes":4,"sha256":"abcd","offsetBytes":0,"chunkSizeBytes":4,"hasMore":false,"nextOffsetBytes":4,"dataB64":"iVBORw==","serverTimestamp":1700000000000}"""
    val decoded = OwnerV2JsonCodec.decodeProductImageResponse(respJson)
    assertNotNull(decoded)
    assertEquals("biz-1", decoded!!.businessId)
    assertEquals("p1", decoded.productId)
    assertEquals("image/png", decoded.mimeType)
    assertEquals(0L, decoded.offsetBytes)
    assertEquals(4, decoded.chunkSizeBytes)
    assertFalse(decoded.hasMore)
    assertEquals(4L, decoded.nextOffsetBytes)
    assertEquals("iVBORw==", decoded.dataB64)
    assertEquals(1700000000000L, decoded.serverTimestamp)

    // Legacy response lacking businessId/offsetBytes/dataB64 must be rejected.
    val legacyJson = """{"productId":"p1","imageId":"img1","mimeType":"image/png","totalSizeBytes":4,"sha256":"abcd","offset":0,"chunkBase64":"iVBORw==","done":true}"""
    assertNull(OwnerV2JsonCodec.decodeProductImageResponse(legacyJson))
  }
}

package com.example.data.qr

import android.content.Context
import com.example.domain.qr.QrMenuBanner
import com.example.domain.qr.QrMenuCategoryMeta
import com.example.domain.qr.QrMenuCmsSnapshot
import com.example.domain.qr.QrMenuProductMeta
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Local offline store for Owner-synced bilingual QR menu CMS configuration, categories,
 * product descriptions/metadata, and optional banners.
 *
 * Kept strictly outside `KurtJamboDatabase` (v7) so core financial tables, migrations,
 * and schema hashes remain 100% untouched.
 */
interface QrMenuCmsStore {
  fun load(businessId: String): QrMenuCmsSnapshot?
  fun saveFull(snapshot: QrMenuCmsSnapshot): Boolean
  fun applyDelta(
    update: QrMenuCmsSnapshot,
    deletedProductIds: List<String> = emptyList(),
    deletedCategoryIds: List<String> = emptyList(),
  ): Boolean
  fun clear(businessId: String)
}

class InMemoryQrMenuCmsStore : QrMenuCmsStore {
  private val snapshots = ConcurrentHashMap<String, QrMenuCmsSnapshot>()

  override fun load(businessId: String): QrMenuCmsSnapshot? {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return null
    return snapshots[cleanBiz]
  }

  override fun saveFull(snapshot: QrMenuCmsSnapshot): Boolean {
    val cleanBiz = snapshot.businessId.trim()
    if (cleanBiz.isEmpty()) return false
    snapshots[cleanBiz] = FileQrMenuCmsStore.sanitizeSnapshot(snapshot.copy(businessId = cleanBiz))
    return true
  }

  override fun applyDelta(
    update: QrMenuCmsSnapshot,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String>,
  ): Boolean {
    val cleanBiz = update.businessId.trim()
    if (cleanBiz.isEmpty()) return false
    val prev = snapshots[cleanBiz]
    val merged = FileQrMenuCmsStore.mergeCmsDelta(prev, update.copy(businessId = cleanBiz), deletedProductIds, deletedCategoryIds)
    snapshots[cleanBiz] = FileQrMenuCmsStore.sanitizeSnapshot(merged)
    return true
  }

  override fun clear(businessId: String) {
    snapshots.remove(businessId.trim())
  }
}

/**
 * Atomic file-backed JSON cache under app-private `filesDir/qr_menu_cms/`.
 * Uses temp file + fsync/rename so power loss or app kill never corrupts the last good menu cache.
 */
class FileQrMenuCmsStore(
  private val rootDir: File,
) : QrMenuCmsStore {

  constructor(context: Context) : this(File(context.applicationContext.filesDir, DIRECTORY_NAME))

  private val lock = Any()
  private val memoryCache = ConcurrentHashMap<String, QrMenuCmsSnapshot>()

  override fun load(businessId: String): QrMenuCmsSnapshot? {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return null
    memoryCache[cleanBiz]?.let { return it }
    synchronized(lock) {
      memoryCache[cleanBiz]?.let { return it }
      val file = fileForBusiness(cleanBiz)
      if (!file.isFile || file.length() <= 0L || file.length() > MAX_CACHE_BYTES) {
        return null
      }
      val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
      val decoded = decodeSnapshot(raw) ?: return null
      if (decoded.businessId != cleanBiz) return null
      memoryCache[cleanBiz] = decoded
      return decoded
    }
  }

  override fun saveFull(snapshot: QrMenuCmsSnapshot): Boolean {
    val cleanBiz = snapshot.businessId.trim()
    if (cleanBiz.isEmpty()) return false
    val clean = sanitizeSnapshot(snapshot.copy(businessId = cleanBiz))
    return writeAtomically(clean)
  }

  override fun applyDelta(
    update: QrMenuCmsSnapshot,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String>,
  ): Boolean {
    val cleanBiz = update.businessId.trim()
    if (cleanBiz.isEmpty()) return false
    synchronized(lock) {
      val prev = load(cleanBiz)
      val merged = sanitizeSnapshot(
        mergeCmsDelta(prev, update.copy(businessId = cleanBiz), deletedProductIds, deletedCategoryIds),
      )
      return writeAtomicallyLocked(merged)
    }
  }

  override fun clear(businessId: String) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return
    synchronized(lock) {
      memoryCache.remove(cleanBiz)
      runCatching { fileForBusiness(cleanBiz).delete() }
    }
  }

  private fun writeAtomically(snapshot: QrMenuCmsSnapshot): Boolean = synchronized(lock) {
    writeAtomicallyLocked(snapshot)
  }

  private fun writeAtomicallyLocked(snapshot: QrMenuCmsSnapshot): Boolean {
    val encoded = encodeSnapshot(snapshot).toByteArray(Charsets.UTF_8)
    if (encoded.size > MAX_CACHE_BYTES) return false
    if (!rootDir.exists() && !rootDir.mkdirs()) return false
    val target = fileForBusiness(snapshot.businessId)
    val tmp = File(rootDir, "${target.name}.tmp")
    return runCatching {
      tmp.outputStream().use { out ->
        out.write(encoded)
        out.flush()
        runCatching { out.fd.sync() }
      }
      if (!tmp.renameTo(target)) {
        target.writeBytes(encoded)
        tmp.delete()
      }
      memoryCache[snapshot.businessId] = snapshot
      true
    }.getOrElse {
      runCatching { tmp.delete() }
      false
    }
  }

  private fun fileForBusiness(businessId: String): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(businessId.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
    return File(rootDir, "cms_$hex.json")
  }

  companion object {
    const val DIRECTORY_NAME = "qr_menu_cms"
    private const val MAX_CACHE_BYTES = 2 * 1024 * 1024 // 2 MB cap for low-RAM devices
    private const val MAX_BANNERS = 12
    private const val MAX_TEXT_SHORT = 120
    private const val MAX_TEXT_LONG = 600

    fun mergeCmsDelta(
      previous: QrMenuCmsSnapshot?,
      update: QrMenuCmsSnapshot,
      deletedProductIds: List<String>,
      deletedCategoryIds: List<String>,
    ): QrMenuCmsSnapshot {
      val base = previous ?: return update
      val nextCategories = LinkedHashMap<String, QrMenuCategoryMeta>(base.categories)
      for (delId in deletedCategoryIds) {
        nextCategories.remove(delId.trim())
      }
      for ((id, cat) in update.categories) {
        nextCategories[id] = cat
      }

      val nextProducts = LinkedHashMap<String, QrMenuProductMeta>(base.products)
      for (delId in deletedProductIds) {
        nextProducts.remove(delId.trim())
      }
      for ((id, prod) in update.products) {
        val old = nextProducts[id]
        nextProducts[id] = if (old == null) prod else mergeProductMeta(old, prod)
      }

      val nextBanners = if (update.hasExplicitBanners) update.banners else base.banners
      return QrMenuCmsSnapshot(
        businessId = update.businessId,
        businessNameEnglish = update.businessNameEnglish.ifBlank { base.businessNameEnglish },
        businessNameAmharic = update.businessNameAmharic.ifBlank { base.businessNameAmharic },
        branch = update.branch.ifBlank { base.branch },
        currencyCode = update.currencyCode.ifBlank { base.currencyCode },
        currencySymbol = update.currencySymbol.ifBlank { base.currencySymbol },
        defaultLanguage = QrMenuCmsSnapshot.normalizeLanguage(
          update.defaultLanguage.ifBlank { base.defaultLanguage },
        ),
        catalogVersion = if (update.catalogVersion > 0L) update.catalogVersion else base.catalogVersion,
        imagesVersion = if (update.imagesVersion > 0L) update.imagesVersion else base.imagesVersion,
        updatedAtEpochMs = maxOf(update.updatedAtEpochMs, base.updatedAtEpochMs),
        banners = nextBanners,
        hasExplicitBanners = update.hasExplicitBanners || base.hasExplicitBanners,
        categories = nextCategories,
        products = nextProducts,
      )
    }

    private fun mergeProductMeta(old: QrMenuProductMeta, incoming: QrMenuProductMeta): QrMenuProductMeta =
      QrMenuProductMeta(
        productId = incoming.productId,
        nameAmharic = incoming.nameAmharic.ifBlank { old.nameAmharic },
        nameEnglish = incoming.nameEnglish.ifBlank { old.nameEnglish },
        descriptionAmharic = incoming.descriptionAmharic.ifBlank { old.descriptionAmharic },
        descriptionEnglish = incoming.descriptionEnglish.ifBlank { old.descriptionEnglish },
        unitLabelAmharic = incoming.unitLabelAmharic.ifBlank { old.unitLabelAmharic },
        unitLabelEnglish = incoming.unitLabelEnglish.ifBlank { old.unitLabelEnglish },
        isWeightBased = incoming.isWeightBased,
        emojiIcon = incoming.emojiIcon.ifBlank { old.emojiIcon },
        badge = incoming.badge ?: old.badge,
        ingredients = incoming.ingredients.ifBlank { old.ingredients },
        allergens = incoming.allergens.ifBlank { old.allergens },
        prepTimeMinutes = incoming.prepTimeMinutes ?: old.prepTimeMinutes,
        servingSizeLabel = incoming.servingSizeLabel.ifBlank { old.servingSizeLabel },
        caloriesKcal = incoming.caloriesKcal ?: old.caloriesKcal,
        proteinGrams = incoming.proteinGrams ?: old.proteinGrams,
        carbsGrams = incoming.carbsGrams ?: old.carbsGrams,
        fatGrams = incoming.fatGrams ?: old.fatGrams,
        nutritionNotes = incoming.nutritionNotes.ifBlank { old.nutritionNotes },
        rating = incoming.rating ?: old.rating,
        isFeatured = incoming.isFeatured,
        displayOrder = incoming.displayOrder ?: old.displayOrder,
      )

    fun sanitizeRelativeImageUrl(raw: String?): String? {
      val trimmed = raw?.trim().orEmpty()
      if (trimmed.isEmpty()) return null
      // Strictly disallow external internet URLs, data/javascript schemes, or traversal
      return if (trimmed.startsWith("/api/qr/v1/menu/image/") && !trimmed.contains("..")) {
        trimmed.take(256)
      } else {
        null
      }
    }

    internal fun sanitizeSnapshot(s: QrMenuCmsSnapshot): QrMenuCmsSnapshot = s.copy(
      businessNameEnglish = s.businessNameEnglish.trim().take(MAX_TEXT_SHORT),
      businessNameAmharic = s.businessNameAmharic.trim().take(MAX_TEXT_SHORT),
      branch = s.branch.trim().take(MAX_TEXT_SHORT),
      currencyCode = s.currencyCode.trim().ifBlank { "ETB" }.take(12),
      currencySymbol = s.currencySymbol.trim().ifBlank { "ETB" }.take(12),
      defaultLanguage = QrMenuCmsSnapshot.normalizeLanguage(s.defaultLanguage),
      banners = s.banners.take(MAX_BANNERS).map { b ->
        b.copy(
          bannerId = b.bannerId.trim().take(64),
          titleAmharic = b.titleAmharic.trim().take(MAX_TEXT_SHORT),
          titleEnglish = b.titleEnglish.trim().take(MAX_TEXT_SHORT),
          subtitleAmharic = b.subtitleAmharic.trim().take(MAX_TEXT_LONG),
          subtitleEnglish = b.subtitleEnglish.trim().take(MAX_TEXT_LONG),
          ctaLabelAmharic = b.ctaLabelAmharic.trim().take(48),
          ctaLabelEnglish = b.ctaLabelEnglish.trim().take(48),
          imageProductId = b.imageProductId?.trim()?.take(80)?.ifEmpty { null },
          imageUrl = sanitizeRelativeImageUrl(b.imageUrl),
          targetCategoryId = b.targetCategoryId?.trim()?.take(80)?.ifEmpty { null },
          targetProductId = b.targetProductId?.trim()?.take(80)?.ifEmpty { null },
        )
      }.filter { it.bannerId.isNotEmpty() },
      categories = s.categories.mapValues { (_, c) ->
        c.copy(
          nameAmharic = c.nameAmharic.trim().take(MAX_TEXT_SHORT),
          nameEnglish = c.nameEnglish.trim().take(MAX_TEXT_SHORT),
          emojiIcon = c.emojiIcon.trim().take(16),
        )
      },
      products = s.products.mapValues { (_, p) ->
        p.copy(
          nameAmharic = p.nameAmharic.trim().take(MAX_TEXT_SHORT),
          nameEnglish = p.nameEnglish.trim().take(MAX_TEXT_SHORT),
          descriptionAmharic = p.descriptionAmharic.trim().take(MAX_TEXT_LONG),
          descriptionEnglish = p.descriptionEnglish.trim().take(MAX_TEXT_LONG),
          unitLabelAmharic = p.unitLabelAmharic.trim().take(32),
          unitLabelEnglish = p.unitLabelEnglish.trim().take(32),
          emojiIcon = p.emojiIcon.trim().take(16),
          badge = p.badge?.trim()?.take(32)?.ifEmpty { null },
          ingredients = p.ingredients.trim().take(MAX_TEXT_LONG),
          allergens = p.allergens.trim().take(MAX_TEXT_SHORT),
          servingSizeLabel = p.servingSizeLabel.trim().take(48),
          nutritionNotes = p.nutritionNotes.trim().take(MAX_TEXT_LONG),
          rating = p.rating?.takeIf { it.isFinite() && it in 0.0..5.0 },
        )
      },
    )

    internal fun encodeSnapshot(s: QrMenuCmsSnapshot): String = JSONObject().apply {
      put("schemaVersion", 1)
      put("businessId", s.businessId)
      put("businessNameEnglish", s.businessNameEnglish)
      put("businessNameAmharic", s.businessNameAmharic)
      put("branch", s.branch)
      put("currencyCode", s.currencyCode)
      put("currencySymbol", s.currencySymbol)
      put("defaultLanguage", s.defaultLanguage)
      put("catalogVersion", s.catalogVersion)
      put("imagesVersion", s.imagesVersion)
      put("updatedAtEpochMs", s.updatedAtEpochMs)
      put("hasExplicitBanners", s.hasExplicitBanners)
      put(
        "banners",
        JSONArray().apply {
          s.banners.forEach { b ->
            put(
              JSONObject().apply {
                put("bannerId", b.bannerId)
                put("titleAmharic", b.titleAmharic)
                put("titleEnglish", b.titleEnglish)
                put("subtitleAmharic", b.subtitleAmharic)
                put("subtitleEnglish", b.subtitleEnglish)
                put("ctaLabelAmharic", b.ctaLabelAmharic)
                put("ctaLabelEnglish", b.ctaLabelEnglish)
                put("imageProductId", b.imageProductId ?: JSONObject.NULL)
                put("imageUrl", b.imageUrl ?: JSONObject.NULL)
                put("targetCategoryId", b.targetCategoryId ?: JSONObject.NULL)
                put("targetProductId", b.targetProductId ?: JSONObject.NULL)
                put("displayOrder", b.displayOrder)
                put("isActive", b.isActive)
              },
            )
          }
        },
      )
      put(
        "categories",
        JSONArray().apply {
          s.categories.values.forEach { c ->
            put(
              JSONObject().apply {
                put("categoryId", c.categoryId)
                put("nameAmharic", c.nameAmharic)
                put("nameEnglish", c.nameEnglish)
                put("emojiIcon", c.emojiIcon)
                put("displayOrder", c.displayOrder)
                put("isActive", c.isActive)
              },
            )
          }
        },
      )
      put(
        "products",
        JSONArray().apply {
          s.products.values.forEach { p ->
            put(
              JSONObject().apply {
                put("productId", p.productId)
                put("nameAmharic", p.nameAmharic)
                put("nameEnglish", p.nameEnglish)
                put("descriptionAmharic", p.descriptionAmharic)
                put("descriptionEnglish", p.descriptionEnglish)
                put("unitLabelAmharic", p.unitLabelAmharic)
                put("unitLabelEnglish", p.unitLabelEnglish)
                put("isWeightBased", p.isWeightBased)
                put("emojiIcon", p.emojiIcon)
                put("badge", p.badge ?: JSONObject.NULL)
                put("ingredients", p.ingredients)
                put("allergens", p.allergens)
                put("prepTimeMinutes", p.prepTimeMinutes ?: JSONObject.NULL)
                put("servingSizeLabel", p.servingSizeLabel)
                put("caloriesKcal", p.caloriesKcal ?: JSONObject.NULL)
                put("proteinGrams", p.proteinGrams ?: JSONObject.NULL)
                put("carbsGrams", p.carbsGrams ?: JSONObject.NULL)
                put("fatGrams", p.fatGrams ?: JSONObject.NULL)
                put("nutritionNotes", p.nutritionNotes)
                put("rating", p.rating ?: JSONObject.NULL)
                put("isFeatured", p.isFeatured)
                put("displayOrder", p.displayOrder ?: JSONObject.NULL)
              },
            )
          }
        },
      )
    }.toString()

    internal fun decodeSnapshot(raw: String): QrMenuCmsSnapshot? = runCatching {
      val o = JSONObject(raw)
      val biz = o.optString("businessId", "").trim()
      if (biz.isEmpty()) return@runCatching null

      val bannersArr = o.optJSONArray("banners") ?: JSONArray()
      val banners = ArrayList<QrMenuBanner>(bannersArr.length())
      for (i in 0 until bannersArr.length()) {
        val b = bannersArr.optJSONObject(i) ?: continue
        val id = b.optString("bannerId", "").trim()
        if (id.isEmpty()) continue
        banners.add(
          QrMenuBanner(
            bannerId = id,
            titleAmharic = b.optString("titleAmharic", ""),
            titleEnglish = b.optString("titleEnglish", ""),
            subtitleAmharic = b.optString("subtitleAmharic", ""),
            subtitleEnglish = b.optString("subtitleEnglish", ""),
            ctaLabelAmharic = b.optString("ctaLabelAmharic", ""),
            ctaLabelEnglish = b.optString("ctaLabelEnglish", ""),
            imageProductId = b.optCleanNullable("imageProductId"),
            imageUrl = sanitizeRelativeImageUrl(b.optCleanNullable("imageUrl")),
            targetCategoryId = b.optCleanNullable("targetCategoryId"),
            targetProductId = b.optCleanNullable("targetProductId"),
            displayOrder = b.optInt("displayOrder", i),
            isActive = b.optBoolean("isActive", true),
          ),
        )
      }

      val catsArr = o.optJSONArray("categories") ?: JSONArray()
      val cats = LinkedHashMap<String, QrMenuCategoryMeta>(catsArr.length())
      for (i in 0 until catsArr.length()) {
        val c = catsArr.optJSONObject(i) ?: continue
        val id = c.optString("categoryId", "").trim()
        if (id.isEmpty()) continue
        cats[id] = QrMenuCategoryMeta(
          categoryId = id,
          nameAmharic = c.optString("nameAmharic", ""),
          nameEnglish = c.optString("nameEnglish", ""),
          emojiIcon = c.optString("emojiIcon", ""),
          displayOrder = c.optInt("displayOrder", i),
          isActive = c.optBoolean("isActive", true),
        )
      }

      val prodsArr = o.optJSONArray("products") ?: JSONArray()
      val prods = LinkedHashMap<String, QrMenuProductMeta>(prodsArr.length())
      for (i in 0 until prodsArr.length()) {
        val p = prodsArr.optJSONObject(i) ?: continue
        val id = p.optString("productId", "").trim()
        if (id.isEmpty()) continue
        prods[id] = QrMenuProductMeta(
          productId = id,
          nameAmharic = p.optString("nameAmharic", ""),
          nameEnglish = p.optString("nameEnglish", ""),
          descriptionAmharic = p.optString("descriptionAmharic", ""),
          descriptionEnglish = p.optString("descriptionEnglish", ""),
          unitLabelAmharic = p.optString("unitLabelAmharic", ""),
          unitLabelEnglish = p.optString("unitLabelEnglish", ""),
          isWeightBased = p.optBoolean("isWeightBased", false),
          emojiIcon = p.optString("emojiIcon", ""),
          badge = p.optCleanNullable("badge"),
          ingredients = p.optString("ingredients", ""),
          allergens = p.optString("allergens", ""),
          prepTimeMinutes = if (p.has("prepTimeMinutes") && !p.isNull("prepTimeMinutes")) {
            p.optInt("prepTimeMinutes", 0).takeIf { it > 0 }
          } else null,
          servingSizeLabel = p.optString("servingSizeLabel", ""),
          caloriesKcal = if (p.has("caloriesKcal") && !p.isNull("caloriesKcal")) {
            p.optInt("caloriesKcal", -1).takeIf { it >= 0 }
          } else null,
          proteinGrams = p.optPositiveDouble("proteinGrams"),
          carbsGrams = p.optPositiveDouble("carbsGrams"),
          fatGrams = p.optPositiveDouble("fatGrams"),
          nutritionNotes = p.optString("nutritionNotes", ""),
          rating = p.optPositiveDouble("rating")?.takeIf { it in 0.0..5.0 },
          isFeatured = p.optBoolean("isFeatured", false),
          displayOrder = if (p.has("displayOrder") && !p.isNull("displayOrder")) {
            p.optInt("displayOrder", 0)
          } else null,
        )
      }

      QrMenuCmsSnapshot(
        businessId = biz,
        businessNameEnglish = o.optString("businessNameEnglish", ""),
        businessNameAmharic = o.optString("businessNameAmharic", ""),
        branch = o.optString("branch", ""),
        currencyCode = o.optString("currencyCode", "ETB"),
        currencySymbol = o.optString("currencySymbol", "ETB"),
        defaultLanguage = QrMenuCmsSnapshot.normalizeLanguage(o.optString("defaultLanguage", "am")),
        catalogVersion = o.optLong("catalogVersion", 0L).coerceAtLeast(0L),
        imagesVersion = o.optLong("imagesVersion", 0L).coerceAtLeast(0L),
        updatedAtEpochMs = o.optLong("updatedAtEpochMs", 0L).coerceAtLeast(0L),
        banners = banners,
        hasExplicitBanners = o.optBoolean("hasExplicitBanners", banners.isNotEmpty()),
        categories = cats,
        products = prods,
      )
    }.getOrNull()

    private fun JSONObject.optCleanNullable(key: String): String? =
      if (!has(key) || isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

    private fun JSONObject.optPositiveDouble(key: String): Double? =
      if (!has(key) || isNull(key)) null else optDouble(key, Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
  }
}

package com.example.data.sync.v2

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Persisted Owner catalog version counters for incremental LAN v2 synchronization.
 * Stored outside Room so Room v7 schema, identityHash, and migrations remain untouched.
 */
data class CatalogVersionSnapshot(
  val catalogVersion: Long = 0L,
  val productsVersion: Long = 0L,
  val categoriesVersion: Long = 0L,
  val imagesVersion: Long = 0L,
  val settingsVersion: Long = 0L,
  val updatedAtEpochMs: Long = 0L,
  val tablesVersion: Long = 0L,
  val menuCmsVersion: Long = 0L,
) {
  fun matches(other: CatalogVersionSnapshot): Boolean =
    catalogVersion > 0L &&
      catalogVersion == other.catalogVersion &&
      productsVersion == other.productsVersion &&
      categoriesVersion == other.categoriesVersion &&
      imagesVersion == other.imagesVersion &&
      settingsVersion == other.settingsVersion &&
      (other.tablesVersion <= 0L || tablesVersion == other.tablesVersion) &&
      (other.menuCmsVersion <= 0L || menuCmsVersion == other.menuCmsVersion)
}

interface OwnerV2CatalogVersionStore {
  fun load(businessId: String): CatalogVersionSnapshot
  fun save(businessId: String, snapshot: CatalogVersionSnapshot)
  fun saveMenuCmsVersion(businessId: String, menuCmsVersion: Long, updatedAtEpochMs: Long = 0L) {
    val existing = load(businessId)
    save(
      businessId,
      existing.copy(
        menuCmsVersion = menuCmsVersion.coerceAtLeast(0L),
        updatedAtEpochMs = maxOf(existing.updatedAtEpochMs, updatedAtEpochMs.coerceAtLeast(0L)),
      ),
    )
  }
  fun getLastBusinessId(): String? = null
  fun markActiveBusiness(businessId: String) {}
  fun getImageUpdatedAtMs(businessId: String, productId: String): Long?
  fun saveImageUpdatedAtMs(businessId: String, productId: String, imageUpdatedAtMs: Long)
  fun clearImageUpdatedAtMs(businessId: String, productId: String)
  fun clear(businessId: String)
}

class InMemoryOwnerV2CatalogVersionStore : OwnerV2CatalogVersionStore {
  private val versionsByBusiness = LinkedHashMap<String, CatalogVersionSnapshot>()
  private val imageTimestampsByBusiness = LinkedHashMap<String, MutableMap<String, Long>>()
  private var lastBusinessId: String? = null

  @Synchronized
  override fun load(businessId: String): CatalogVersionSnapshot =
    versionsByBusiness[businessId.trim()] ?: CatalogVersionSnapshot()

  @Synchronized
  override fun save(businessId: String, snapshot: CatalogVersionSnapshot) {
    val key = businessId.trim()
    if (key.isEmpty()) return
    versionsByBusiness[key] = snapshot
    lastBusinessId = key
  }

  @Synchronized
  override fun getLastBusinessId(): String? = lastBusinessId

  @Synchronized
  override fun markActiveBusiness(businessId: String) {
    val key = businessId.trim()
    if (key.isEmpty()) return
    if (lastBusinessId != null && lastBusinessId != key) {
      versionsByBusiness[key] = (versionsByBusiness[key] ?: CatalogVersionSnapshot()).copy(menuCmsVersion = 0L)
    }
    lastBusinessId = key
  }

  @Synchronized
  override fun getImageUpdatedAtMs(businessId: String, productId: String): Long? =
    imageTimestampsByBusiness[businessId.trim()]?.get(productId.trim())

  @Synchronized
  override fun saveImageUpdatedAtMs(businessId: String, productId: String, imageUpdatedAtMs: Long) {
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty() || imageUpdatedAtMs <= 0L) return
    imageTimestampsByBusiness.getOrPut(biz) { LinkedHashMap() }[pid] = imageUpdatedAtMs
  }

  @Synchronized
  override fun clearImageUpdatedAtMs(businessId: String, productId: String) {
    imageTimestampsByBusiness[businessId.trim()]?.remove(productId.trim())
  }

  @Synchronized
  override fun clear(businessId: String) {
    val key = businessId.trim()
    versionsByBusiness.remove(key)
    imageTimestampsByBusiness.remove(key)
  }
}

/**
 * SharedPreferences-backed per-business catalog version & image timestamp store.
 * Preserves Room v7 schema identity while persisting incremental sync state across restarts.
 */
class SharedPreferencesOwnerV2CatalogVersionStore(
  private val prefs: SharedPreferences,
) : OwnerV2CatalogVersionStore {

  constructor(context: Context) : this(
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
  )

  @Synchronized
  override fun load(businessId: String): CatalogVersionSnapshot {
    val key = businessId.trim()
    if (key.isEmpty()) return CatalogVersionSnapshot()
    val raw = prefs.getString(versionsKey(key), null) ?: return CatalogVersionSnapshot()
    return runCatching {
      val o = JSONObject(raw)
      CatalogVersionSnapshot(
        catalogVersion = o.optLong("catalogVersion", 0L).coerceAtLeast(0L),
        productsVersion = o.optLong("productsVersion", 0L).coerceAtLeast(0L),
        categoriesVersion = o.optLong("categoriesVersion", 0L).coerceAtLeast(0L),
        imagesVersion = o.optLong("imagesVersion", 0L).coerceAtLeast(0L),
        settingsVersion = o.optLong("settingsVersion", 0L).coerceAtLeast(0L),
        updatedAtEpochMs = o.optLong("updatedAtEpochMs", 0L).coerceAtLeast(0L),
        tablesVersion = o.optLong("tablesVersion", 0L).coerceAtLeast(0L),
        menuCmsVersion = o.optLong("menuCmsVersion", 0L).coerceAtLeast(0L),
      )
    }.getOrDefault(CatalogVersionSnapshot())
  }

  @Synchronized
  override fun save(businessId: String, snapshot: CatalogVersionSnapshot) {
    val key = businessId.trim()
    if (key.isEmpty()) return
    val json = JSONObject().apply {
      put("catalogVersion", snapshot.catalogVersion.coerceAtLeast(0L))
      put("productsVersion", snapshot.productsVersion.coerceAtLeast(0L))
      put("categoriesVersion", snapshot.categoriesVersion.coerceAtLeast(0L))
      put("imagesVersion", snapshot.imagesVersion.coerceAtLeast(0L))
      put("settingsVersion", snapshot.settingsVersion.coerceAtLeast(0L))
      put("updatedAtEpochMs", snapshot.updatedAtEpochMs.coerceAtLeast(0L))
      put("tablesVersion", snapshot.tablesVersion.coerceAtLeast(0L))
      put("menuCmsVersion", snapshot.menuCmsVersion.coerceAtLeast(0L))
    }.toString()
    prefs.edit()
      .putString(versionsKey(key), json)
      .putString(KEY_LAST_BUSINESS_ID, key)
      .apply()
  }

  @Synchronized
  override fun getLastBusinessId(): String? =
    prefs.getString(KEY_LAST_BUSINESS_ID, null)?.trim()?.takeIf { it.isNotEmpty() }

  @Synchronized
  override fun markActiveBusiness(businessId: String) {
    val key = businessId.trim()
    if (key.isEmpty()) return
    val prev = getLastBusinessId()
    if (prev != null && prev != key) {
      // Owner menuCmsVersion is a single global counter on Owner; reset cached version on business switch.
      val existing = load(key)
      save(key, existing.copy(menuCmsVersion = 0L))
    } else if (prev == null) {
      prefs.edit().putString(KEY_LAST_BUSINESS_ID, key).apply()
    }
  }

  @Synchronized
  override fun getImageUpdatedAtMs(businessId: String, productId: String): Long? {
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty()) return null
    val map = loadImageTimestampMap(biz)
    return map[pid]
  }

  @Synchronized
  override fun saveImageUpdatedAtMs(businessId: String, productId: String, imageUpdatedAtMs: Long) {
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty() || imageUpdatedAtMs <= 0L) return
    val map = loadImageTimestampMap(biz)
    if (map[pid] == imageUpdatedAtMs) return
    map[pid] = imageUpdatedAtMs
    saveImageTimestampMap(biz, map)
  }

  @Synchronized
  override fun clearImageUpdatedAtMs(businessId: String, productId: String) {
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty()) return
    val map = loadImageTimestampMap(biz)
    if (map.remove(pid) != null) {
      saveImageTimestampMap(biz, map)
    }
  }

  @Synchronized
  override fun clear(businessId: String) {
    val key = businessId.trim()
    if (key.isEmpty()) return
    prefs.edit()
      .remove(versionsKey(key))
      .remove(imageTsKey(key))
      .apply()
  }

  private fun loadImageTimestampMap(businessId: String): MutableMap<String, Long> {
    val raw = prefs.getString(imageTsKey(businessId), null) ?: return LinkedHashMap()
    return runCatching {
      val o = JSONObject(raw)
      val out = LinkedHashMap<String, Long>()
      val keys = o.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val v = o.optLong(k, 0L)
        if (k.isNotBlank() && v > 0L) out[k] = v
      }
      out
    }.getOrDefault(LinkedHashMap())
  }

  private fun saveImageTimestampMap(businessId: String, map: Map<String, Long>) {
    val o = JSONObject()
    for ((k, v) in map) {
      if (k.isNotBlank() && v > 0L) o.put(k, v)
    }
    prefs.edit().putString(imageTsKey(businessId), o.toString()).apply()
  }

  private fun versionsKey(businessId: String): String = "ver_$businessId"
  private fun imageTsKey(businessId: String): String = "img_ts_$businessId"

  internal fun drainImageTimestampsForMigration(businessId: String): Map<String, Long> {
    val biz = businessId.trim()
    if (biz.isEmpty()) return emptyMap()
    val map = loadImageTimestampMap(biz)
    return map
  }

  internal fun listAllBusinessesWithImageTimestamps(): List<String> =
    prefs.all.keys
      .filter { it.startsWith("img_ts_") }
      .map { it.removePrefix("img_ts_") }
      .filter { it.isNotBlank() }

  companion object {
    const val PREFS_NAME = "kj_owner_v2_catalog_versions"
    private const val KEY_LAST_BUSINESS_ID = "last_active_business_id"
  }
}

/**
 * Room-backed image timestamp store (`product_image_sync_meta`) paired with
 * SharedPreferences catalog version counters, eliminating unbounded JSON map growth
 * inside SharedPreferences for multi-year catalogs with 10,000+ SKUs.
 * Performs a one-time idempotent migration of legacy image timestamps from SharedPreferences.
 */
class RoomOwnerV2CatalogVersionStore(
  private val syncMetadataDao: com.example.data.local.SyncMetadataDao,
  private val legacyPrefsStore: SharedPreferencesOwnerV2CatalogVersionStore,
  private val migrationFlagPrefs: SharedPreferences? = null,
) : OwnerV2CatalogVersionStore {

  constructor(
    context: Context,
    syncMetadataDao: com.example.data.local.SyncMetadataDao,
  ) : this(
    syncMetadataDao = syncMetadataDao,
    legacyPrefsStore = SharedPreferencesOwnerV2CatalogVersionStore(context),
    migrationFlagPrefs = context.applicationContext.getSharedPreferences(
      SharedPreferencesOwnerV2CatalogVersionStore.PREFS_NAME,
      Context.MODE_PRIVATE,
    ),
  )

  @Volatile
  private var migrated = false

  private fun ensureMigrated() {
    if (migrated) return
    synchronized(this) {
      if (migrated) return
      if (migrationFlagPrefs?.getBoolean(KEY_IMAGE_META_MIGRATED, false) == true) {
        migrated = true
        return
      }
      runCatching {
        val now = System.currentTimeMillis()
        val businesses = legacyPrefsStore.listAllBusinessesWithImageTimestamps()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
          for (biz in businesses) {
            val map = legacyPrefsStore.drainImageTimestampsForMigration(biz)
            if (map.isNotEmpty()) {
              val entities = map.entries.map { (pid, ts) ->
                com.example.data.local.ProductImageSyncMetaEntity(
                  businessId = biz,
                  productId = pid,
                  imageUpdatedAtMs = ts,
                  updatedAtMs = now,
                )
              }
              for (chunk in entities.chunked(250)) {
                syncMetadataDao.upsertImageSyncMetaBatch(chunk)
              }
            }
          }
        }
        migrationFlagPrefs?.edit()?.putBoolean(KEY_IMAGE_META_MIGRATED, true)?.apply()
      }
      migrated = true
    }
  }

  override fun load(businessId: String): CatalogVersionSnapshot = legacyPrefsStore.load(businessId)

  override fun save(businessId: String, snapshot: CatalogVersionSnapshot) = legacyPrefsStore.save(businessId, snapshot)

  override fun getLastBusinessId(): String? = legacyPrefsStore.getLastBusinessId()

  override fun markActiveBusiness(businessId: String) = legacyPrefsStore.markActiveBusiness(businessId)

  override fun getImageUpdatedAtMs(businessId: String, productId: String): Long? {
    ensureMigrated()
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty()) return null
    val fromRoom = runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        syncMetadataDao.getImageUpdatedAtMs(biz, pid)
      }
    }.getOrNull()
    return fromRoom ?: legacyPrefsStore.getImageUpdatedAtMs(biz, pid)
  }

  override fun saveImageUpdatedAtMs(businessId: String, productId: String, imageUpdatedAtMs: Long) {
    ensureMigrated()
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty() || imageUpdatedAtMs <= 0L) return
    val ok = runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        syncMetadataDao.upsertImageSyncMeta(
          com.example.data.local.ProductImageSyncMetaEntity(
            businessId = biz,
            productId = pid,
            imageUpdatedAtMs = imageUpdatedAtMs,
            updatedAtMs = System.currentTimeMillis(),
          ),
        )
      }
      true
    }.getOrDefault(false)
    if (!ok) {
      legacyPrefsStore.saveImageUpdatedAtMs(biz, pid, imageUpdatedAtMs)
    }
  }

  override fun clearImageUpdatedAtMs(businessId: String, productId: String) {
    ensureMigrated()
    val biz = businessId.trim()
    val pid = productId.trim()
    if (biz.isEmpty() || pid.isEmpty()) return
    runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        syncMetadataDao.deleteImageSyncMeta(biz, pid)
      }
    }
    legacyPrefsStore.clearImageUpdatedAtMs(biz, pid)
  }

  override fun clear(businessId: String) {
    ensureMigrated()
    val biz = businessId.trim()
    if (biz.isEmpty()) return
    runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        syncMetadataDao.clearImageSyncMeta(biz)
      }
    }
    legacyPrefsStore.clear(biz)
  }

  companion object {
    private const val KEY_IMAGE_META_MIGRATED = "room_image_meta_migrated_v1"
  }
}


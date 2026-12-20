package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CartDao {

  @Query(
    """
    SELECT * FROM cart_headers
    WHERE businessId = :businessId
    LIMIT 1
    """,
  )
  suspend fun getHeaderForBusiness(businessId: String): LocalCartHeaderEntity?

  @Query(
    """
    SELECT * FROM cart_items
    WHERE businessId = :businessId AND cartId = :cartId
    ORDER BY createdAtEpochMs ASC, lineId ASC
    LIMIT :limit
    """,
  )
  fun observeItemsForCart(
    businessId: String,
    cartId: String,
    limit: Int = MAX_CART_LINES,
  ): Flow<List<LocalCartItemEntity>>

  @Query(
    """
    SELECT * FROM cart_items
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs ASC, lineId ASC
    LIMIT :limit
    """,
  )
  suspend fun getItemsForBusiness(
    businessId: String,
    limit: Int = MAX_CART_LINES,
  ): List<LocalCartItemEntity>

  @Query(
    """
    SELECT * FROM cart_items
    WHERE businessId = :businessId AND lineId = :lineId
    LIMIT 1
    """,
  )
  suspend fun getItemById(businessId: String, lineId: String): LocalCartItemEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertHeader(header: LocalCartHeaderEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertItem(item: LocalCartItemEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertItems(items: List<LocalCartItemEntity>)

  @Query("DELETE FROM cart_items WHERE businessId = :businessId AND lineId = :lineId")
  suspend fun deleteItem(businessId: String, lineId: String)

  @Query("DELETE FROM cart_items WHERE businessId = :businessId")
  suspend fun deleteAllItemsForBusiness(businessId: String)

  @Query("DELETE FROM cart_headers WHERE businessId = :businessId")
  suspend fun deleteHeaderForBusiness(businessId: String)

  @Transaction
  suspend fun upsertHeaderAndItem(
    header: LocalCartHeaderEntity,
    item: LocalCartItemEntity,
  ) {
    upsertHeader(header)
    upsertItem(item)
  }

  @Transaction
  suspend fun replaceLineConfiguration(
    businessId: String,
    oldLineId: String,
    header: LocalCartHeaderEntity,
    newItem: LocalCartItemEntity,
  ) {
    upsertHeader(header)
    if (oldLineId != newItem.lineId) {
      deleteItem(businessId, oldLineId)
    }
    upsertItem(newItem)
  }

  @Transaction
  suspend fun clearBusinessCart(businessId: String) {
    deleteAllItemsForBusiness(businessId)
    deleteHeaderForBusiness(businessId)
  }

  companion object {
    const val MAX_CART_LINES: Int = 200
  }
}

package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Lightweight local staff profile scoped strictly to [businessId].
 * Composite primary key `(businessId, staffId)` prevents cross-business collisions or leakage.
 * Zero PINs, passwords, tokens, or fabricated Owner accounts are stored here.
 */
@Entity(
  tableName = "staff_profiles",
  primaryKeys = ["businessId", "staffId"],
  indices = [
    Index(value = ["businessId", "isActive"]),
  ],
)
data class LocalStaffProfileEntity(
  val businessId: String,
  val staffId: String,
  val displayName: String,
  val roleLabel: String,
  val isActive: Boolean,
  val lastSeenAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

/**
 * Local cashier shift record (Room v4).
 * [cashierDisplayNameSnapshot] preserves the cashier's identity immutably as captured at shift start.
 * Financial opening float, expected drawer balance, and cash count policies are omitted until
 * Owner contracts define them (`KJ-BLK-001`).
 */
@Entity(
  tableName = "cashier_shifts",
  indices = [
    Index(value = ["localReference"], unique = true),
    Index(value = ["businessId", "status", "startedAtEpochMs"]),
    Index(value = ["businessId", "cashierId", "startedAtEpochMs"]),
  ],
)
data class LocalShiftEntity(
  @PrimaryKey val shiftId: String,
  val localReference: String,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val sessionSource: String,
  val status: String,
  val startedAtEpochMs: Long,
  val endedAtEpochMs: Long?,
  val updatedAtEpochMs: Long,
)

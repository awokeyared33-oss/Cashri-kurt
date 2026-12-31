package com.example.data.staff

import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.LocalShiftEntity
import com.example.data.local.LocalStaffProfileEntity
import com.example.data.local.ShiftSummaryQueryRow
import com.example.data.local.StaffShiftDao
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.staff.CashierShift
import com.example.domain.staff.LocalShiftReference
import com.example.domain.staff.ShiftActionError
import com.example.domain.staff.ShiftActionResult
import com.example.domain.staff.ShiftStatus
import com.example.domain.staff.ShiftSummary
import com.example.domain.staff.StaffProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Contract for lightweight local staff identity records, offline-first shift lifecycle,
 * and authoritative SQLite shift sales summaries.
 */
interface StaffAndShiftRepository {
  suspend fun recordAuthenticatedStaff(session: CashierSession)
  fun observeStaffForBusiness(businessId: String, limit: Int = 50): Flow<List<StaffProfile>>
  fun observeActiveShift(session: CashierSession?): Flow<CashierShift?>
  fun observeActiveShiftSummary(session: CashierSession?): Flow<ShiftSummary?>
  fun observeRecentShiftSummaries(session: CashierSession?, limit: Int = 10): Flow<List<ShiftSummary>>
  suspend fun getActiveShift(session: CashierSession?): CashierShift?
  suspend fun startShift(session: CashierSession?): ShiftActionResult
  suspend fun endShift(session: CashierSession?, shiftId: String): ShiftActionResult
}

/**
 * Room-backed implementation guaranteeing:
 * - Strictly zero fabricated Owner staff records (ignores `DEBUG_PREVIEW` for `staff_profiles`).
 * - Business-isolated staff and shift queries.
 * - Mutex + Room `@Transaction` preventing duplicate open shifts or double closes.
 * - Process-death and restart recovery directly from SQLite `cashier_shifts`.
 * - Authoritative minor-unit integer shift summaries without mutating finalized sales.
 */
class RoomStaffAndShiftRepository(
  private val dao: StaffShiftDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val referenceGenerator: (Long) -> String = { LocalShiftReference.generate(it) },
  private val recoveryGate: DatabaseRecoveryGate = DatabaseRecoveryGate,
) : StaffAndShiftRepository {

  private val shiftMutex = Mutex()

  override suspend fun recordAuthenticatedStaff(session: CashierSession) = withContext(ioDispatcher) {
    if (session.source != SessionSource.OWNER_AUTHENTICATED) return@withContext
    val businessId = session.businessId?.trim().orEmpty()
    val staffId = session.cashierId.trim()
    if (businessId.isBlank() || staffId.isBlank()) return@withContext

    val now = clockMs()
    recoveryGate.runWithWriteAccess {
      dao.upsertStaffProfile(
        LocalStaffProfileEntity(
          businessId = businessId,
          staffId = staffId,
          displayName = session.displayName.trim().ifBlank { staffId },
          roleLabel = session.role.trim().ifBlank { "Cashier" },
          isActive = true,
          lastSeenAtEpochMs = now,
          updatedAtEpochMs = now,
        ),
      )
    }
    Unit
  }

  override fun observeStaffForBusiness(businessId: String, limit: Int): Flow<List<StaffProfile>> {
    val cleanId = businessId.trim()
    if (cleanId.isBlank()) return flowOf(emptyList())
    return dao.observeStaffForBusiness(cleanId, limit.coerceIn(1, 100))
      .map { rows -> rows.map { it.toDomain() } }
      .flowOn(ioDispatcher)
  }

  override fun observeActiveShift(session: CashierSession?): Flow<CashierShift?> {
    val scope = resolveShiftScope(session) ?: return flowOf(null)
    return dao.observeActiveShift(scope.businessId, scope.cashierId, scope.sessionSource.name)
      .map { entity -> entity?.toDomainOrNull() }
      .flowOn(ioDispatcher)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun observeActiveShiftSummary(session: CashierSession?): Flow<ShiftSummary?> {
    val scope = resolveShiftScope(session) ?: return flowOf(null)
    val includeDebug = scope.sessionSource == SessionSource.DEBUG_PREVIEW
    return observeActiveShift(session)
      .flatMapLatest { activeShift ->
        if (activeShift == null) {
          flowOf(null)
        } else {
          dao.observeShiftSalesSummary(
            businessId = activeShift.businessId,
            cashierId = activeShift.cashierId,
            sessionSource = activeShift.sessionSource.name,
            startedAtEpochMs = activeShift.startedAtEpochMs,
            endedAtEpochMs = activeShift.endedAtEpochMs,
            includeDebugPreview = includeDebug,
          ).map { agg ->
            ShiftSummary(
              shift = activeShift,
              transactionCount = agg.transactionCount,
              cashSalesMinor = agg.cashSalesMinor,
              totalSalesMinor = agg.totalSalesMinor,
              pendingSyncCount = agg.pendingSyncCount,
              syncedCount = agg.syncedCount,
            )
          }
        }
      }
      .flowOn(ioDispatcher)
  }

  override fun observeRecentShiftSummaries(
    session: CashierSession?,
    limit: Int,
  ): Flow<List<ShiftSummary>> {
    val scope = resolveShiftScope(session) ?: return flowOf(emptyList())
    val includeDebug = scope.sessionSource == SessionSource.DEBUG_PREVIEW
    return dao.observeRecentShiftSummaries(
      businessId = scope.businessId,
      includeDebugPreview = includeDebug,
      limit = limit.coerceIn(1, 50),
    ).map { rows ->
      rows.mapNotNull { it.toShiftSummaryOrNull() }
    }.flowOn(ioDispatcher)
  }

  override suspend fun getActiveShift(session: CashierSession?): CashierShift? =
    withContext(ioDispatcher) {
      val scope = resolveShiftScope(session) ?: return@withContext null
      dao.getActiveShift(scope.businessId, scope.cashierId, scope.sessionSource.name)
        ?.toDomainOrNull()
    }

  override suspend fun startShift(session: CashierSession?): ShiftActionResult =
    shiftMutex.withLock {
      withContext(ioDispatcher) {
        val now = clockMs()
        if (session == null || session.sessionId.isBlank() || session.cashierId.isBlank()) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.INVALID_SESSION,
            "Sign in with a valid cashier session before starting a shift.",
          )
        }
        if (session.expiresAtEpochMs != null && now >= session.expiresAtEpochMs) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.EXPIRED_SESSION,
            "Your cashier session has expired. Please sign in again.",
          )
        }
        val scope = resolveShiftScope(session)
          ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.MISSING_BUSINESS_ID,
            "Active cashier session is missing a verified business ID.",
          )

        val entity = LocalShiftEntity(
          shiftId = UUID.randomUUID().toString(),
          localReference = referenceGenerator(now),
          businessId = scope.businessId,
          cashierId = scope.cashierId,
          cashierDisplayNameSnapshot = session.displayName.trim().ifBlank { scope.cashierId },
          sessionSource = scope.sessionSource.name,
          status = ShiftStatus.OPEN.name,
          startedAtEpochMs = now,
          endedAtEpochMs = null,
          updatedAtEpochMs = now,
        )

        val inserted = try {
          recoveryGate.runWithWriteAccess {
            dao.startShiftAtomically(entity)
          } ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            "Database is temporarily busy with maintenance or recovery. Please retry.",
          )
        } catch (e: Exception) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            e.message ?: "Unable to start shift right now.",
          )
        }

        if (!inserted) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.SHIFT_ALREADY_OPEN,
            "A shift is already open for this cashier.",
          )
        }

        val domainShift = entity.toDomainOrNull()
          ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            "Unable to start shift right now.",
          )
        ShiftActionResult.Success(domainShift)
      }
    }

  override suspend fun endShift(session: CashierSession?, shiftId: String): ShiftActionResult =
    shiftMutex.withLock {
      withContext(ioDispatcher) {
        val now = clockMs()
        if (session == null || session.sessionId.isBlank() || session.cashierId.isBlank()) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.INVALID_SESSION,
            "Sign in with a valid cashier session before ending a shift.",
          )
        }
        if (session.expiresAtEpochMs != null && now >= session.expiresAtEpochMs) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.EXPIRED_SESSION,
            "Your cashier session has expired. Please sign in again.",
          )
        }
        val scope = resolveShiftScope(session)
          ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.MISSING_BUSINESS_ID,
            "Active cashier session is missing a verified business ID.",
          )
        val existing = dao.getShiftById(scope.businessId, shiftId.trim())
          ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.NO_ACTIVE_SHIFT,
            "No matching shift was found for this business.",
          )
        if (existing.cashierId != scope.cashierId || existing.sessionSource != scope.sessionSource.name) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.BUSINESS_MISMATCH,
            "You can only close a shift belonging to your active cashier session.",
          )
        }
        if (existing.status != ShiftStatus.OPEN.name) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.SHIFT_ALREADY_CLOSED,
            "This shift has already been closed.",
          )
        }

        val endTs = maxOf(now, existing.startedAtEpochMs)
        val updatedRows = try {
          recoveryGate.runWithWriteAccess {
            dao.closeShiftRow(
              businessId = scope.businessId,
              shiftId = existing.shiftId,
              endedAtEpochMs = endTs,
              updatedAtEpochMs = endTs,
            )
          } ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            "Database is temporarily busy with maintenance or recovery. Please retry.",
          )
        } catch (e: Exception) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            e.message ?: "Unable to close shift right now.",
          )
        }

        if (updatedRows == 0) {
          return@withContext ShiftActionResult.Failure(
            ShiftActionError.SHIFT_ALREADY_CLOSED,
            "This shift has already been closed.",
          )
        }

        val closedShift = existing.copy(
          status = ShiftStatus.CLOSED.name,
          endedAtEpochMs = endTs,
          updatedAtEpochMs = endTs,
        ).toDomainOrNull()
          ?: return@withContext ShiftActionResult.Failure(
            ShiftActionError.PERSISTENCE_FAILED,
            "Unable to close shift right now.",
          )
        ShiftActionResult.Success(closedShift)
      }
    }

  private data class ShiftScope(
    val businessId: String,
    val cashierId: String,
    val sessionSource: SessionSource,
  )

  private fun resolveShiftScope(session: CashierSession?): ShiftScope? {
    if (session == null || session.cashierId.isBlank()) return null
    val businessId = when (session.source) {
      SessionSource.OWNER_AUTHENTICATED,
      SessionSource.LOCAL_STAFF_AUTHENTICATED,
      -> session.businessId?.trim().takeIf { !it.isNullOrBlank() }
        ?: return null
      SessionSource.DEBUG_PREVIEW -> session.businessId?.trim().takeIf { !it.isNullOrBlank() }
        ?: DEBUG_SHIFT_BUSINESS_SCOPE
    }
    return ShiftScope(
      businessId = businessId,
      cashierId = session.cashierId.trim(),
      sessionSource = session.source,
    )
  }

  private fun LocalStaffProfileEntity.toDomain() = StaffProfile(
    staffId = staffId,
    businessId = businessId,
    displayName = displayName,
    roleLabel = roleLabel,
    isActive = isActive,
    lastSeenAtEpochMs = lastSeenAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun LocalShiftEntity.toDomainOrNull(): CashierShift? {
    val parsedSource = SessionSource.entries.firstOrNull { it.name == sessionSource } ?: return null
    val parsedStatus = ShiftStatus.entries.firstOrNull { it.name == status } ?: return null
    return CashierShift(
      shiftId = shiftId,
      localReference = localReference,
      businessId = businessId,
      cashierId = cashierId,
      cashierDisplayNameSnapshot = cashierDisplayNameSnapshot,
      sessionSource = parsedSource,
      status = parsedStatus,
      startedAtEpochMs = startedAtEpochMs,
      endedAtEpochMs = endedAtEpochMs,
      updatedAtEpochMs = updatedAtEpochMs,
    )
  }

  private fun ShiftSummaryQueryRow.toShiftSummaryOrNull(): ShiftSummary? {
    val parsedSource = SessionSource.entries.firstOrNull { it.name == sessionSource } ?: return null
    val parsedStatus = ShiftStatus.entries.firstOrNull { it.name == status } ?: return null
    return ShiftSummary(
      shift = CashierShift(
        shiftId = shiftId,
        localReference = localReference,
        businessId = businessId,
        cashierId = cashierId,
        cashierDisplayNameSnapshot = cashierDisplayNameSnapshot,
        sessionSource = parsedSource,
        status = parsedStatus,
        startedAtEpochMs = startedAtEpochMs,
        endedAtEpochMs = endedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
      ),
      transactionCount = transactionCount,
      cashSalesMinor = cashSalesMinor,
      totalSalesMinor = totalSalesMinor,
      pendingSyncCount = pendingSyncCount,
      syncedCount = syncedCount,
    )
  }

  companion object {
    const val DEBUG_SHIFT_BUSINESS_SCOPE = "debug-preview-local"
  }
}

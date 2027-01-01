package com.example.domain.sync

import com.example.domain.payment.PaymentMethod

/**
 * Explicit lowercase wire payment identifiers reported as supported by Owner O1–O5.
 *
 * Kept strictly separate from local Cashier [PaymentMethod] persisted codes so no unapproved
 * breaking database or wire change is introduced before joint contract sign-off.
 */
enum class OwnerPaymentMethod(val wireCode: String) {
  CASH("cash"),
  TELEBIRR("telebirr"),
  CBE("cbe"),
  CREDIT("credit"),
  SPLIT("split"),
  ;

  companion object {
    /**
     * Exact, case-sensitive fail-closed parser for Owner wire identifiers.
     * Rejects uppercase/mixed-case variants, whitespace, blanks, legacy Cashier names
     * (e.g., `CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`), and unknown identifiers.
     */
    fun fromWireCodeOrNull(raw: String?): OwnerPaymentMethod? {
      if (raw.isNullOrEmpty()) return null
      return entries.firstOrNull { it.wireCode == raw }
    }
  }
}

/**
 * Explicit outcome of translating between Cashier [PaymentMethod] and Owner [OwnerPaymentMethod].
 * Ambiguous or unapproved mappings always fail closed instead of guessing.
 */
sealed class PaymentMethodMappingResult {
  data class Mapped(val ownerMethod: OwnerPaymentMethod) : PaymentMethodMappingResult()

  data class Unmapped(
    val cashierMethod: PaymentMethod,
    val reason: String,
  ) : PaymentMethodMappingResult()
}

/**
 * Conservative, fail-closed payment identifier codec preparing Cashier for Owner O1–O5.
 *
 * Only unambiguous 1:1 identifiers map automatically:
 * - [PaymentMethod.CASH] <-> [OwnerPaymentMethod.CASH] (`"cash"`)
 * - [PaymentMethod.CREDIT] <-> [OwnerPaymentMethod.CREDIT] (`"credit"`, checkout still disabled)
 *
 * Ambiguous or unsupported identifiers fail closed until formal contract approval:
 * - [PaymentMethod.CARD]: absent from Owner's 5 identifiers
 * - [PaymentMethod.MOBILE_MONEY]: ambiguous (cannot assume every wallet is `"telebirr"`)
 * - [PaymentMethod.BANK_TRANSFER]: ambiguous (cannot assume every bank transfer is `"cbe"`)
 * - [OwnerPaymentMethod.SPLIT]: missing from Cashier `PaymentMethod` & single-payment payload
 */
object OwnerPaymentMethodCodec {

  fun mapCashierToOwner(method: PaymentMethod): PaymentMethodMappingResult = when (method) {
    PaymentMethod.CASH -> PaymentMethodMappingResult.Mapped(OwnerPaymentMethod.CASH)
    PaymentMethod.CREDIT -> PaymentMethodMappingResult.Mapped(OwnerPaymentMethod.CREDIT)
    PaymentMethod.CARD -> PaymentMethodMappingResult.Unmapped(
      cashierMethod = method,
      reason = "Owner O1-O5 does not define a 'card' payment identifier.",
    )
    PaymentMethod.MOBILE_MONEY -> PaymentMethodMappingResult.Unmapped(
      cashierMethod = method,
      reason = "Generic MOBILE_MONEY cannot be assumed to equal 'telebirr' without an approved contract.",
    )
    PaymentMethod.BANK_TRANSFER -> PaymentMethodMappingResult.Unmapped(
      cashierMethod = method,
      reason = "Generic BANK_TRANSFER cannot be assumed to equal 'cbe' without an approved contract.",
    )
  }

  fun toOwnerWireCodeOrNull(method: PaymentMethod): String? =
    (mapCashierToOwner(method) as? PaymentMethodMappingResult.Mapped)?.ownerMethod?.wireCode

  fun mapOwnerWireCodeToCashierOrNull(rawWireCode: String?): PaymentMethod? =
    when (OwnerPaymentMethod.fromWireCodeOrNull(rawWireCode)) {
      OwnerPaymentMethod.CASH -> PaymentMethod.CASH
      OwnerPaymentMethod.CREDIT -> PaymentMethod.CREDIT
      OwnerPaymentMethod.TELEBIRR,
      OwnerPaymentMethod.CBE,
      OwnerPaymentMethod.SPLIT,
      null,
      -> null
    }
}

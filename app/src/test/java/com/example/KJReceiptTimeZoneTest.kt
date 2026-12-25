package com.example

import com.example.domain.auth.SessionSource
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.payment.FinalizedPayment
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.FinalizedSaleItem
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentStatus
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class KJReceiptTimeZoneTest {

  // 2026-12-24T22:30:00Z -> UTC: 2026-12-24 22:30 | Africa/Addis_Ababa (UTC+03:00): 2026-12-25 01:30
  private val nearMidnightEpochMs = 1798151400000L

  private fun sampleSale(createdAtEpochMs: Long = nearMidnightEpochMs): FinalizedSale =
    FinalizedSale(
      saleId = "sale-tz-001",
      idempotencyKey = "idem-tz-001",
      localReference = "KJ-LOC-261224-00000001",
      businessId = "biz-test",
      cashierId = "cashier01",
      cashierDisplayName = "Test Cashier",
      sessionSource = SessionSource.OWNER_AUTHENTICATED,
      createdAtEpochMs = createdAtEpochMs,
      currencyConfig = CurrencyConfig.ETB,
      subtotalMinor = 15000L,
      discountAmountMinor = 0L,
      discountLabel = null,
      taxableBaseMinor = 15000L,
      taxAmountMinor = 0L,
      taxMode = TaxMode.EXCLUSIVE,
      taxRateBasisPoints = 0,
      taxLabel = "VAT",
      grandTotalMinor = 15000L,
      roundingMode = FinancialRoundingMode.HALF_UP,
      saleStatus = SaleStatus.COMPLETED_LOCAL,
      syncStatus = SyncOutboxStatus.PENDING,
      isProvisionalReference = true,
      receiptCreatedAtEpochMs = createdAtEpochMs,
      items = listOf(
        FinalizedSaleItem(
          saleItemId = "item-1",
          saleId = "sale-tz-001",
          businessId = "biz-test",
          productId = "prod-1",
          productNameSnapshot = "Special Burger",
          categoryNameSnapshot = "Food",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = 15000L,
          lineSubtotalMinor = 15000L,
          finalLineTotalMinor = 15000L,
          isTaxable = true,
        ),
      ),
      payment = FinalizedPayment(
        paymentId = "pay-1",
        saleId = "sale-tz-001",
        businessId = "biz-test",
        method = PaymentMethod.CASH,
        amountDueMinor = 15000L,
        amountReceivedMinor = 20000L,
        changeDueMinor = 5000L,
        currencyCode = "ETB",
        paymentStatus = PaymentStatus.COMPLETED_LOCAL,
        localPaymentReference = "PAY-LOC-1",
        createdAtEpochMs = createdAtEpochMs,
      ),
    )

  @Test
  fun defaultBehavior_usesDeviceTimeZoneUnchanged() {
    val previousDefault = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
      val sale = sampleSale()
      val receipt = ReceiptDocument.fromFinalizedSale(sale)

      assertNull(receipt.timeZoneId)
      assertEquals(nearMidnightEpochMs, receipt.timestampEpochMs)

      val expected = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("America/Los_Angeles")
      }.format(Date(nearMidnightEpochMs))

      assertEquals(expected, receipt.formattedTimestamp)
      assertTrue(ReceiptFormatter.formatPlainText(receipt).contains("Date: $expected"))
    } finally {
      TimeZone.setDefault(previousDefault)
    }
  }

  @Test
  fun explicitUtc_formatsDeterministicallyRegardlessOfDeviceTimeZone() {
    val previousDefault = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
      val utc = TimeZone.getTimeZone("UTC")
      val receipt = ReceiptDocument.fromFinalizedSale(sampleSale(), timeZone = utc)

      assertEquals("UTC", receipt.timeZoneId)
      assertEquals(nearMidnightEpochMs, receipt.timestampEpochMs)
      assertEquals("2026-12-24 22:30", receipt.formattedTimestamp)
      assertTrue(ReceiptFormatter.formatPlainText(receipt).contains("Date: 2026-12-24 22:30"))
    } finally {
      TimeZone.setDefault(previousDefault)
    }
  }

  @Test
  fun explicitAddisAbaba_formatsLocalEatDateAndTime() {
    val previousDefault = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
      val eat = TimeZone.getTimeZone("Africa/Addis_Ababa")
      val receipt = ReceiptDocument.fromFinalizedSale(sampleSale(), timeZone = eat)

      assertEquals("Africa/Addis_Ababa", receipt.timeZoneId)
      assertEquals(nearMidnightEpochMs, receipt.timestampEpochMs)
      assertEquals("2026-12-25 01:30", receipt.formattedTimestamp)
      assertTrue(ReceiptFormatter.formatPlainText(receipt).contains("Date: 2026-12-25 01:30"))
    } finally {
      TimeZone.setDefault(previousDefault)
    }
  }

  @Test
  fun nearMidnight_sameEpochProducesDifferentDatesByTimeZone() {
    val receipt = ReceiptDocument.fromFinalizedSale(sampleSale())
    val utcFormatted = receipt.formatTimestamp(TimeZone.getTimeZone("UTC"))
    val eatFormatted = receipt.formatTimestamp(TimeZone.getTimeZone("Africa/Addis_Ababa"))

    assertEquals("2026-12-24 22:30", utcFormatted)
    assertEquals("2026-12-25 01:30", eatFormatted)

    val utcText = ReceiptFormatter.formatPlainText(receipt, timeZone = TimeZone.getTimeZone("UTC"))
    val eatText = ReceiptFormatter.formatPlainText(receipt, timeZone = TimeZone.getTimeZone("Africa/Addis_Ababa"))
    assertTrue(utcText.contains("Date: 2026-12-24 22:30"))
    assertTrue(eatText.contains("Date: 2026-12-25 01:30"))
    assertEquals(nearMidnightEpochMs, receipt.timestampEpochMs)
  }
}

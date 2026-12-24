package com.example.core.util

import com.example.core.model.BusinessDto
import com.example.core.model.InvoiceDto
import com.example.core.model.InvoiceLineItemDto
import com.example.core.model.ProductDto
import com.example.core.model.SaleDto
import com.example.core.model.SaleItemDto

/**
 * Shared helpers to keep sales invoice lists and counts consistent across
 * Dashboard, Invoices, POS daily banner, and Sales Report — including Web sales
 * that may not yet have a corresponding row in `public.invoices`.
 */
object InvoiceSyncUtils {

    private fun normalizedKey(raw: String?): String = raw.orEmpty().trim().lowercase()

    /**
     * Builds a deduplicated list of sales invoices combining server `invoices` rows with
     * synthesized invoices for any `sales` rows missing an invoice record (e.g., Web sales).
     * When `saleItemsBySaleId` is provided, populates real sold product lines instead of generic labels.
     */
    fun buildUnifiedSalesInvoices(
        invoices: List<InvoiceDto>,
        sales: List<SaleDto>,
        business: BusinessDto?,
        isBn: Boolean,
        fallbackBrandName: String,
        saleItemsBySaleId: Map<String, List<SaleItemDto>> = emptyMap(),
        products: List<ProductDto> = emptyList()
    ): List<InvoiceDto> {
        val productUnitById = products.associate { it.id to it.unit.ifBlank { "Pcs" } }
        val saleById = sales.filter { it.id.isNotBlank() }.associateBy { it.id }

        val existing = invoices
            .distinctBy { inv ->
                when {
                    inv.id.isNotBlank() -> "id:${inv.id}"
                    inv.saleId.isNotBlank() -> "sale:${normalizedKey(inv.saleId)}"
                    inv.invoiceNumber.isNotBlank() -> "no:${normalizedKey(inv.invoiceNumber)}"
                    else -> "obj:${inv.hashCode()}"
                }
            }
            .map { inv ->
                val resolvedSaleId = inv.saleId.ifBlank {
                    sales.firstOrNull {
                        inv.invoiceNumber.isNotBlank() &&
                            normalizedKey(it.invoiceNumber) == normalizedKey(inv.invoiceNumber)
                    }?.id.orEmpty()
                }
                val needsItems = inv.itemsSnapshot.isEmpty() ||
                    (inv.itemsSnapshot.size == 1 &&
                        (inv.itemsSnapshot.first().productName.startsWith("বিক্রি (") ||
                            inv.itemsSnapshot.first().productName.startsWith("Sale (")))
                val fetchedItems = if (resolvedSaleId.isNotBlank()) {
                    saleItemsBySaleId[resolvedSaleId].orEmpty()
                } else emptyList()
                val enrichedSnapshot = if (needsItems && fetchedItems.isNotEmpty()) {
                    fetchedItems.map { si ->
                        InvoiceLineItemDto(
                            productName = si.productName.ifBlank { if (isBn) "পণ্য" else "Item" },
                            quantity = si.quantity,
                            unit = productUnitById[si.productId] ?: "Pcs",
                            unitPrice = si.unitPrice,
                            discount = si.discountAmount,
                            lineTotal = if (si.lineTotal > 0.0) si.lineTotal else (si.quantity * si.unitPrice - si.discountAmount).coerceAtLeast(0.0)
                        )
                    }
                } else {
                    inv.itemsSnapshot
                }
                val linkedSale = if (resolvedSaleId.isNotBlank()) saleById[resolvedSaleId] else null
                inv.copy(
                    saleId = resolvedSaleId,
                    itemsSnapshot = enrichedSnapshot,
                    issuedAt = inv.issuedAt?.takeIf { it.isNotBlank() } ?: linkedSale?.createdAt
                )
            }

        val existingSaleIds = existing.map { normalizedKey(it.saleId) }.filter { it.isNotBlank() }.toSet()
        val existingInvNos = existing.map { normalizedKey(it.invoiceNumber) }.filter { it.isNotBlank() }.toSet()

        val synthetic = sales
            .distinctBy { it.id.ifBlank { it.invoiceNumber } }
            .filter { s ->
                val sid = normalizedKey(s.id)
                val ino = normalizedKey(s.invoiceNumber)
                (sid.isBlank() || sid !in existingSaleIds) && (ino.isBlank() || ino !in existingInvNos)
            }
            .map { s ->
                val fetchedItems = saleItemsBySaleId[s.id].orEmpty()
                val snapshot = if (fetchedItems.isNotEmpty()) {
                    fetchedItems.map { si ->
                        InvoiceLineItemDto(
                            productName = si.productName.ifBlank { if (isBn) "পণ্য" else "Item" },
                            quantity = si.quantity,
                            unit = productUnitById[si.productId] ?: "Pcs",
                            unitPrice = si.unitPrice,
                            discount = si.discountAmount,
                            lineTotal = if (si.lineTotal > 0.0) si.lineTotal else (si.quantity * si.unitPrice - si.discountAmount).coerceAtLeast(0.0)
                        )
                    }
                } else {
                    listOf(
                        InvoiceLineItemDto(
                            productName = if (isBn) "বিক্রি (${s.invoiceNumber})" else "Sale (${s.invoiceNumber})",
                            quantity = 1.0,
                            unit = "Pcs",
                            unitPrice = s.grandTotal,
                            discount = s.overallDiscount,
                            lineTotal = s.grandTotal
                        )
                    )
                }
                InvoiceDto(
                    id = "synth-${s.id.ifBlank { s.invoiceNumber }}",
                    businessId = s.businessId,
                    saleId = s.id,
                    invoiceNumber = s.invoiceNumber,
                    businessName = business?.name ?: fallbackBrandName,
                    businessAddress = business?.address.orEmpty(),
                    businessPhone = business?.phone.orEmpty(),
                    businessLogoUrl = business?.logoUrl,
                    customerName = s.customerName,
                    customerPhone = s.customerPhone,
                    itemsSnapshot = snapshot,
                    subtotal = s.subtotal,
                    discountTotal = s.overallDiscount,
                    vatAmount = s.vatAmount,
                    grandTotal = s.grandTotal,
                    paidAmount = s.paidAmount,
                    dueAmount = s.dueAmount,
                    paymentMethod = s.paymentMethod,
                    issuedAt = s.createdAt
                )
            }

        return (existing + synthetic).sortedByDescending { it.issuedAt.orEmpty() }
    }

    /**
     * Exact total count of unique sales invoices (server invoices + sales missing an invoice row).
     */
    fun countUnifiedSalesInvoices(
        invoices: List<InvoiceDto>,
        sales: List<SaleDto>
    ): Int {
        val uniqueInvoices = invoices.distinctBy { it.id.ifBlank { "${it.saleId}|${it.invoiceNumber}" } }
        val existingSaleIds = uniqueInvoices.map { normalizedKey(it.saleId) }.filter { it.isNotBlank() }.toSet()
        val existingInvNos = uniqueInvoices.map { normalizedKey(it.invoiceNumber) }.filter { it.isNotBlank() }.toSet()
        val extraSalesCount = sales
            .distinctBy { it.id.ifBlank { it.invoiceNumber } }
            .count { s ->
                val sid = normalizedKey(s.id)
                val ino = normalizedKey(s.invoiceNumber)
                (sid.isBlank() || sid !in existingSaleIds) && (ino.isBlank() || ino !in existingInvNos)
            }
        return uniqueInvoices.size + extraSalesCount
    }

    /**
     * Exact count of unique sales invoices matching a date predicate (e.g., today or current month).
     */
    fun countUnifiedSalesInvoicesMatching(
        invoices: List<InvoiceDto>,
        sales: List<SaleDto>,
        dateMatches: (String?) -> Boolean
    ): Int {
        val uniqueInvoices = invoices
            .distinctBy { it.id.ifBlank { "${it.saleId}|${it.invoiceNumber}" } }
            .filter { dateMatches(it.issuedAt) }
        val existingSaleIds = uniqueInvoices.map { normalizedKey(it.saleId) }.filter { it.isNotBlank() }.toSet()
        val existingInvNos = uniqueInvoices.map { normalizedKey(it.invoiceNumber) }.filter { it.isNotBlank() }.toSet()
        val extraSalesCount = sales
            .distinctBy { it.id.ifBlank { it.invoiceNumber } }
            .count { s ->
                if (!dateMatches(s.createdAt)) return@count false
                val sid = normalizedKey(s.id)
                val ino = normalizedKey(s.invoiceNumber)
                (sid.isBlank() || sid !in existingSaleIds) && (ino.isBlank() || ino !in existingInvNos)
            }
        return uniqueInvoices.size + extraSalesCount
    }
}

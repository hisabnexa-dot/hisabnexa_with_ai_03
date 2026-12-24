package com.example.ui.screens.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.R
import com.example.core.export.ExportShareHelper
import com.example.core.model.BusinessDto
import com.example.core.model.InvoiceDto
import com.example.core.model.InvoiceLineItemDto
import com.example.core.model.SaleItemDto
import com.example.core.util.CurrencyFormatter
import com.example.core.util.DateUtils
import com.example.core.util.InvoiceSyncUtils
import com.example.core.util.L10n
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.HisabNexaUiState
import com.example.ui.viewmodel.HisabNexaViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SoldItemSummaryRow(
    val productName: String,
    val unit: String,
    val totalQty: Double,
    val totalAmount: Double,
    val billCount: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesReportScreen(
    vm: HisabNexaViewModel,
    state: HisabNexaUiState,
    languageCode: String = "bn",
    onBack: () -> Unit,
    onGoToPos: () -> Unit
) {
    val isBn = languageCode == "bn"
    val t = L10n.of(languageCode)
    val todayKey = DateUtils.todayKey()
    val yesterdayKey = DateUtils.shiftDate(todayKey, -1)

    var reportDateKey by remember(state.selectedDateKey) { mutableStateOf(state.selectedDateKey) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showAllInvoicesPdfDialog by remember { mutableStateOf(false) }
    var selectedSingleInvoice by remember { mutableStateOf<InvoiceDto?>(null) }

    // Gather all sales & invoices on reportDateKey (synthesize fallback invoice for any sale missing one)
    val dateSales = remember(state.sales, reportDateKey) {
        state.sales.filter { DateUtils.isSameLocalDate(it.createdAt, reportDateKey) }
    }

    var saleItemsBySaleId by remember(reportDateKey) { mutableStateOf<Map<String, List<SaleItemDto>>>(emptyMap()) }
    val dateInvoiceRows = remember(state.invoices, reportDateKey) {
        state.invoices.filter { DateUtils.isSameLocalDate(it.issuedAt, reportDateKey) }
    }
    val dateSaleIdsNeedingItems = remember(dateInvoiceRows, dateSales) {
        val invBySaleId = dateInvoiceRows.filter { it.saleId.isNotBlank() }.associateBy { it.saleId }
        val invByNo = dateInvoiceRows.filter { it.invoiceNumber.isNotBlank() }.associateBy { it.invoiceNumber.trim().lowercase() }
        val missingFromSales = dateSales
            .filter { s ->
                s.id.isNotBlank() && !s.id.startsWith("local-") && run {
                    val matchedInv = invBySaleId[s.id] ?: invByNo[s.invoiceNumber.trim().lowercase()]
                    matchedInv == null || matchedInv.itemsSnapshot.isEmpty()
                }
            }
            .map { it.id }
        val emptyInvIds = dateInvoiceRows
            .filter { it.itemsSnapshot.isEmpty() && it.saleId.isNotBlank() && !it.saleId.startsWith("local-") }
            .map { it.saleId }
        (missingFromSales + emptyInvIds).distinct()
    }
    LaunchedEffect(dateSaleIdsNeedingItems) {
        val toFetch = dateSaleIdsNeedingItems.filter { it !in saleItemsBySaleId }
        if (toFetch.isNotEmpty()) {
            val fetched = runCatching { vm.fetchSaleItemsForSales(toFetch) }.getOrDefault(emptyList())
            if (fetched.isNotEmpty()) {
                saleItemsBySaleId = saleItemsBySaleId + fetched.groupBy { it.saleId }
            }
        }
    }

    val dateInvoices = remember(
        dateInvoiceRows,
        dateSales,
        state.activeBusiness,
        state.products,
        saleItemsBySaleId,
        isBn,
        t.brandShort
    ) {
        InvoiceSyncUtils.buildUnifiedSalesInvoices(
            invoices = dateInvoiceRows,
            sales = dateSales,
            business = state.activeBusiness,
            isBn = isBn,
            fallbackBrandName = t.brandShort,
            saleItemsBySaleId = saleItemsBySaleId,
            products = state.products
        )
    }

    val totalSalesAmount = remember(dateSales, dateInvoices) {
        if (dateSales.isNotEmpty()) dateSales.sumOf { it.grandTotal }
        else dateInvoices.sumOf { it.grandTotal }
    }
    val totalPaidAmount = remember(dateSales, dateInvoices) {
        if (dateSales.isNotEmpty()) dateSales.sumOf { it.paidAmount }
        else dateInvoices.sumOf { it.paidAmount }
    }
    val totalDueAmount = remember(dateSales, dateInvoices) {
        if (dateSales.isNotEmpty()) dateSales.sumOf { it.dueAmount }
        else dateInvoices.sumOf { it.dueAmount }
    }
    val totalProfitAmount = remember(dateSales) {
        dateSales.sumOf { com.example.core.util.FinanceMetricsHelper.effectiveSaleProfit(it) }
    }

    val aggregatedItems = remember(dateInvoices) {
        data class Acc(val name: String, val unit: String, var qty: Double = 0.0, var total: Double = 0.0, val bills: MutableSet<String> = mutableSetOf())
        val map = linkedMapOf<String, Acc>()
        dateInvoices.forEach { inv ->
            inv.itemsSnapshot.forEach { line ->
                val key = "${line.productName.trim().lowercase()}|${line.unit.trim().lowercase()}"
                val acc = map.getOrPut(key) { Acc(line.productName, line.unit) }
                acc.qty += line.quantity
                acc.total += line.lineTotal
                acc.bills.add(inv.invoiceNumber)
            }
        }
        map.values.map {
            SoldItemSummaryRow(
                productName = it.name,
                unit = it.unit,
                totalQty = it.qty,
                totalAmount = it.total,
                billCount = it.bills.size
            )
        }.sortedByDescending { it.totalAmount }
    }

    val totalUnitsSold = remember(aggregatedItems) { aggregatedItems.sumOf { it.totalQty } }

    val dateHeaderTitle = when (reportDateKey) {
        todayKey -> if (isBn) "আজকের মোট বিক্রি" else "Today's Total Sales"
        yesterdayKey -> if (isBn) "গতকালের মোট বিক্রি" else "Yesterday's Total Sales"
        else -> if (isBn) "${DateUtils.displayDate(reportDateKey, languageCode)} এর বিক্রি" else "Sales • ${DateUtils.displayDate(reportDateKey, languageCode)}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        // Top Report Header Bar with Back + PDF Invoices Button
        Surface(
            color = Color.White,
            shadowElevation = 2.dp,
            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("sales_report_back_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = t.back, tint = PrimaryBlue)
                    }
                    Column {
                        Text(
                            text = if (isBn) "বিক্রির সামারি ও রিপোর্ট" else "Sales Summary & Report",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = DeepNavy
                        )
                        Text(
                            text = DateUtils.displayDate(reportDateKey, languageCode),
                            style = MaterialTheme.typography.labelMedium,
                            color = PrimaryBlue,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Prominent PDF button to view all invoices sequentially
                Button(
                    onClick = { showAllInvoicesPdfDialog = true },
                    enabled = dateInvoices.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryBlue,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.testTag("sales_report_pdf_btn")
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = "PDF", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isBn) "PDF ইনভয়েস" else "PDF Invoices",
                        fontWeight = FontWeight.ExtraBold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Date Switcher Bar (Today / Yesterday / Calendar + < Date >)
            item {
                HisabNexaCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    borderColor = BorderLight,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = reportDateKey == todayKey,
                            onClick = { reportDateKey = todayKey },
                            label = {
                                Text(
                                    if (isBn) "আজকের বিক্রি" else "Today",
                                    fontWeight = FontWeight.ExtraBold
                                )
                            },
                            colors = hisabBlueChipColors()
                        )
                        FilterChip(
                            selected = reportDateKey == yesterdayKey,
                            onClick = { reportDateKey = yesterdayKey },
                            label = {
                                Text(
                                    if (isBn) "কালকের বিক্রি" else "Yesterday",
                                    fontWeight = FontWeight.ExtraBold
                                )
                            },
                            colors = hisabBlueChipColors()
                        )
                        FilterChip(
                            selected = reportDateKey != todayKey && reportDateKey != yesterdayKey,
                            onClick = { showDatePicker = true },
                            leadingIcon = { Icon(Icons.Rounded.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = {
                                Text(
                                    if (isBn) "তারিখ" else "Pick Date",
                                    fontWeight = FontWeight.ExtraBold
                                )
                            },
                            colors = hisabBlueChipColors()
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { reportDateKey = DateUtils.shiftDate(reportDateKey, -1) },
                            modifier = Modifier.testTag("sales_report_prev_date")
                        ) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = t.back, tint = PrimaryBlue)
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .border(1.dp, BorderLight, RoundedCornerShape(10.dp))
                                .clickable { showDatePicker = true }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.DateRange, contentDescription = null, tint = PrimaryBlue, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = DateUtils.displayDate(reportDateKey, languageCode),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = PrimaryBlue
                            )
                        }
                        IconButton(
                            onClick = { reportDateKey = DateUtils.shiftDate(reportDateKey, 1) },
                            modifier = Modifier.testTag("sales_report_next_date")
                        ) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = t.next, tint = PrimaryBlue)
                        }
                    }
                }
            }

            // 2. Top Total Sales Invoice-Style Summary Card
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(listOf(DeepNavy, PrimaryBlue, RoyalBlue)))
                        .padding(18.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = dateHeaderTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = CyanAccent,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = Color.White.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = if (isBn) "${dateInvoices.size}টি ইনভয়েস" else "${dateInvoices.size} Invoices",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Text(
                            text = CurrencyFormatter.bdt(totalSalesAmount),
                            style = MaterialTheme.typography.displaySmall,
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold
                        )

                        HorizontalDivider(color = Color.White.copy(alpha = 0.22f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    if (isBn) "নগদ / আদায়" else "Paid",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    CurrencyFormatter.bdt(totalPaidAmount),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color(0xFF86EFAC),
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    if (isBn) "বাকি" else "Due",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    CurrencyFormatter.bdt(totalDueAmount),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (totalDueAmount > 0) Color(0xFFFCA5A5) else Color.White,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    if (isBn) "মোট পণ্য" else "Items Sold",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${if (totalUnitsSold % 1.0 == 0.0) totalUnitsSold.toInt() else totalUnitsSold} ${if (isBn) "পিস" else "pcs"}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = CyanAccent,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }

                        if (state.capabilities.canViewProfit && dateSales.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        if (isBn) "এই দিনের সম্ভাব্য লাভ" else "Estimated Profit",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        CurrencyFormatter.bdt(totalProfitAmount),
                                        color = Color(0xFF86EFAC),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                            }
                        }

                        if (dateInvoices.isNotEmpty()) {
                            Button(
                                onClick = { showAllInvoicesPdfDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.White,
                                    contentColor = DeepNavy
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().height(46.dp)
                            ) {
                                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = PrimaryBlue, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isBn)
                                        "সবগুলো ইনভয়েস PDF আকারে দেখুন (${dateInvoices.size}টি)"
                                    else
                                        "View All Invoices as PDF (${dateInvoices.size})",
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy
                                )
                            }
                        }
                    }
                }
            }

            // 3. Invoice-Style Itemized "What Was Sold" Summary Table
            item {
                SectionHeader(
                    title = if (isBn) "কী কী বিক্রি হয়েছে (${aggregatedItems.size}টি পণ্য)" else "Items Sold Breakdown (${aggregatedItems.size})",
                    actionText = if (isBn) "+ নতুন বিক্রি" else "+ New Sale",
                    onAction = onGoToPos
                )
            }

            if (aggregatedItems.isEmpty()) {
                item {
                    EmptyStateView(
                        title = if (isBn) "এই তারিখে কোনো বিক্রি নেই" else "No Sales on This Date",
                        subtitle = if (isBn)
                            "উপর থেকে 'আজকের বিক্রি', 'কালকের বিক্রি' বা অন্য তারিখ বেছে নিন।"
                        else
                            "Pick Today, Yesterday, or another date above to view sales.",
                        actionLabel = if (isBn) "বিক্রি করুন" else "Go to POS",
                        onAction = onGoToPos
                    )
                }
            } else {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFFFFEFA),
                        border = BorderStroke(1.2.dp, BorderLight),
                        shadowElevation = 2.dp
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Table Header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFFFEE2E2))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy,
                                    modifier = Modifier.width(26.dp)
                                )
                                Text(
                                    text = if (isBn) "পণ্যের বিবরণ" else "Item",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy,
                                    modifier = Modifier.weight(1.6f)
                                )
                                Text(
                                    text = if (isBn) "পরিমাণ" else "Qty",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(0.75f)
                                )
                                Text(
                                    text = if (isBn) "মোট" else "Total",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            aggregatedItems.forEachIndexed { idx, row ->
                                val qtyTxt = if (row.totalQty % 1.0 == 0.0) row.totalQty.toInt().toString() else row.totalQty.toString()
                                val rowBg = if (idx % 2 == 1) Color(0xFFFFF8F8) else Color.Transparent
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(rowBg)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = SecondaryTextSlate,
                                        modifier = Modifier.width(26.dp)
                                    )
                                    Column(modifier = Modifier.weight(1.6f)) {
                                        Text(
                                            text = row.productName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = DeepNavy
                                        )
                                        Text(
                                            text = if (isBn) "${row.billCount}টি বিলে বিক্রি" else "In ${row.billCount} bill(s)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SecondaryTextSlate
                                        )
                                    }
                                    Text(
                                        text = "$qtyTxt ${row.unit}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = PrimaryBlue,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.weight(0.75f)
                                    )
                                    Text(
                                        text = CurrencyFormatter.bdt(row.totalAmount),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = DeepNavy,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                HorizontalDivider(color = Color(0xFFE2E8F0))
                            }

                            // Grand Total Footer
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFFFEF2F2))
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isBn) "সর্বমোট বিক্রি" else "Grand Total",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = PrimaryBlue,
                                    modifier = Modifier.weight(1.6f)
                                )
                                Text(
                                    text = "${if (totalUnitsSold % 1.0 == 0.0) totalUnitsSold.toInt() else totalUnitsSold} ${if (isBn) "পিস" else "pcs"}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = PrimaryBlue,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(0.75f)
                                )
                                Text(
                                    text = CurrencyFormatter.bdt(totalSalesAmount),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // 4. Individual Invoices List for this Date (one-tap Cash Memo open)
            if (dateInvoices.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = if (isBn) "বিক্রির ইনভয়েসসমূহ (${dateInvoices.size}টি)" else "Invoices (${dateInvoices.size})",
                        actionText = if (isBn) "সব PDF দেখুন" else "All PDF"
                    ) { showAllInvoicesPdfDialog = true }
                }

                itemsIndexed(dateInvoices, key = { idx, inv -> "${inv.id}_$idx" }) { idx, inv ->
                    HisabNexaCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MaterialTheme.colorScheme.surface,
                        borderColor = BorderLight,
                        onClick = { selectedSingleInvoice = inv }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "#${idx + 1} • ${inv.invoiceNumber}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = PrimaryBlue
                                )
                                Text(
                                    text = "${inv.customerName}${if (inv.customerPhone.isNotBlank()) " (${inv.customerPhone})" else ""}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = DeepNavy
                                )
                                val itemsPreview = inv.itemsSnapshot.joinToString(", ") {
                                    val q = if (it.quantity % 1.0 == 0.0) it.quantity.toInt().toString() else it.quantity.toString()
                                    "${it.productName} ($q)"
                                }
                                if (itemsPreview.isNotBlank()) {
                                    Text(
                                        text = itemsPreview,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = SecondaryTextSlate,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = CurrencyFormatter.bdt(inv.grandTotal),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DeepNavy
                                )
                                Text(
                                    text = if (inv.dueAmount > 0) "${t.due}: ${CurrencyFormatter.bdt(inv.dueAmount)}" else t.paid,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (inv.dueAmount > 0) ErrorRed else SuccessGreen
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        BusinessDatePickerDialog(
            initialDateKey = reportDateKey,
            confirmLabel = t.done,
            cancelLabel = t.cancel,
            onDateSelected = { reportDateKey = it },
            onDismiss = { showDatePicker = false }
        )
    }

    selectedSingleInvoice?.let { inv ->
        FullScreenInvoiceDialog(
            invoice = inv,
            languageCode = languageCode,
            fallbackLogoUrl = state.activeBusiness?.logoUrl,
            products = state.products,
            onDismiss = { selectedSingleInvoice = null }
        )
    }

    if (showAllInvoicesPdfDialog) {
        FullScreenDateSalesInvoicesPdfDialog(
            business = state.activeBusiness,
            dateKey = reportDateKey,
            totalSales = totalSalesAmount,
            totalPaid = totalPaidAmount,
            totalDue = totalDueAmount,
            invoices = dateInvoices,
            languageCode = languageCode,
            onOpenSingleInvoice = { inv ->
                showAllInvoicesPdfDialog = false
                selectedSingleInvoice = inv
            },
            onDismiss = { showAllInvoicesPdfDialog = false }
        )
    }
}

@Composable
fun FullScreenDateSalesInvoicesPdfDialog(
    business: BusinessDto?,
    dateKey: String,
    totalSales: Double,
    totalPaid: Double,
    totalDue: Double,
    invoices: List<InvoiceDto>,
    languageCode: String = "bn",
    onOpenSingleInvoice: (InvoiceDto) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = L10n.of(languageCode)
    val isBn = languageCode == "bn"
    val effectiveBizLogoUrl = remember(business?.logoUrl, invoices) {
        ExportShareHelper.resolveRenderableLogoUrl(
            preferredUrl = business?.logoUrl,
            secondaryUrl = invoices.firstOrNull { !it.businessLogoUrl.isNullOrBlank() }?.businessLogoUrl
        )
    }

    val shareText = "${business?.name ?: t.brandShort} — $dateKey (${invoices.size} ${t.invoices})\n${t.totalSales}: ${CurrencyFormatter.bdt(totalSales)} | ${t.paid}: ${CurrencyFormatter.bdt(totalPaid)} | ${t.due}: ${CurrencyFormatter.bdt(totalDue)}"

    suspend fun buildReportPdf(): java.io.File = withContext(Dispatchers.IO) {
        val logoBmp = ExportShareHelper.loadLogoBitmap(context, effectiveBizLogoUrl)
        ExportShareHelper.generateDateSalesReportPdf(
            context = context,
            businessName = business?.name.orEmpty().ifBlank { t.brandShort },
            businessPhone = business?.phone.orEmpty(),
            businessAddress = business?.address.orEmpty(),
            dateKey = dateKey,
            totalSales = totalSales,
            totalPaid = totalPaid,
            totalDue = totalDue,
            invoices = invoices,
            shopLogoBitmap = logoBmp
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color(0xFFDCE5F0),
            topBar = {
                Surface(color = DeepNavy, contentColor = Color.White, shadowElevation = 4.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("close_sales_all_invoices_pdf")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = t.close, tint = Color.White)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isBn) "সব ইনভয়েস PDF (${invoices.size}টি)" else "All Invoices PDF (${invoices.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = DateUtils.displayDate(dateKey, languageCode),
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanAccent
                            )
                        }
                    }
                }
            },
            bottomBar = {
                Surface(color = Color.White, shadowElevation = 10.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val pdf = buildReportPdf()
                                        ExportShareHelper.shareToWhatsApp(context, shareText, pdf)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(Icons.Rounded.Chat, contentDescription = t.whatsapp, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(t.whatsapp, maxLines = 1, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val pdf = buildReportPdf()
                                        ExportShareHelper.shareFile(context, pdf, "application/pdf", "Sales_Invoices_$dateKey")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("share_sales_report_pdf_btn")
                        ) {
                            Icon(Icons.Rounded.PictureAsPdf, contentDescription = t.share, modifier = Modifier.size(18.dp), tint = PrimaryBlue)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                if (isBn) "PDF শেয়ার" else "Share PDF",
                                maxLines = 1,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val pdf = buildReportPdf()
                                        ExportShareHelper.printPdf(context, pdf, "Sales_$dateKey")
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue, contentColor = Color.White),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("print_sales_report_pdf_btn")
                        ) {
                            Icon(Icons.Rounded.Print, contentDescription = t.print, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(t.print, maxLines = 1, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top Shop Summary Sheet
                Surface(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFFFEFA),
                    border = BorderStroke(1.2.dp, Color(0xFF94A3B8)),
                    shadowElevation = 6.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(PrimaryBlue)
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White),
                                contentAlignment = Alignment.Center
                            ) {
                                if (effectiveBizLogoUrl != null) {
                                    AsyncImage(
                                        model = effectiveBizLogoUrl,
                                        contentDescription = business?.name ?: t.brandShort,
                                        placeholder = painterResource(id = R.drawable.img_hisabnexa_logo),
                                        error = painterResource(id = R.drawable.img_hisabnexa_logo),
                                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Image(
                                        painter = painterResource(id = R.drawable.img_hisabnexa_logo),
                                        contentDescription = business?.name ?: t.brandShort,
                                        modifier = Modifier.fillMaxSize().padding(4.dp),
                                        contentScale = ContentScale.Fit
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    business?.name?.ifBlank { t.brandShort } ?: t.brandShort,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                                Text(
                                    if (isBn)
                                        "তারিখ অনুযায়ী সকল ইনভয়েস (${DateUtils.displayDate(dateKey, languageCode)})"
                                    else
                                        "All Sequential Invoices (${DateUtils.displayDate(dateKey, languageCode)})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyanAccent,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFFEF2F2))
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(if (isBn) "মোট বিক্রি" else "Total Sales", style = MaterialTheme.typography.labelSmall, color = SecondaryTextSlate, fontWeight = FontWeight.Bold)
                                Text(CurrencyFormatter.bdt(totalSales), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = PrimaryBlue)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(t.paid, style = MaterialTheme.typography.labelSmall, color = SecondaryTextSlate, fontWeight = FontWeight.Bold)
                                Text(CurrencyFormatter.bdt(totalPaid), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = SuccessGreen)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(t.due, style = MaterialTheme.typography.labelSmall, color = SecondaryTextSlate, fontWeight = FontWeight.Bold)
                                Text(CurrencyFormatter.bdt(totalDue), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = if (totalDue > 0) ErrorRed else SuccessGreen)
                            }
                        }
                    }
                }

                // Every Invoice rendered one-after-another like Cash Memo sheets
                invoices.forEachIndexed { idx, inv ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 640.dp)
                            .clickable { onOpenSingleInvoice(inv) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFFFFEFA),
                        border = BorderStroke(1.1.dp, Color(0xFF94A3B8)),
                        shadowElevation = 5.dp
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(PrimaryBlue)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#${idx + 1} • ${inv.invoiceNumber}",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "${DateUtils.shortDate(inv.issuedAt)} • ${inv.paymentMethod.uppercase()}",
                                    color = CyanAccent,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${if (isBn) "কাস্টমার" else "Customer"}: ${inv.customerName}${if (inv.customerPhone.isNotBlank()) " (${inv.customerPhone})" else ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = DeepNavy
                                    )
                                }

                                // Invoice Item Table
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(6.dp))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Color(0xFFFEE2E2))
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text(if (isBn) "পণ্য" else "Item", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold, color = PrimaryBlue, modifier = Modifier.weight(1.5f))
                                        Text(if (isBn) "সংখ্যা" else "Qty", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold, color = PrimaryBlue, textAlign = TextAlign.Center, modifier = Modifier.weight(0.7f))
                                        Text(if (isBn) "দর" else "Rate", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold, color = PrimaryBlue, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                        Text(if (isBn) "মোট" else "Total", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold, color = PrimaryBlue, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f))
                                    }
                                    inv.itemsSnapshot.forEach { item ->
                                        val qTxt = if (item.quantity % 1.0 == 0.0) item.quantity.toInt().toString() else item.quantity.toString()
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(item.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = DeepNavy, modifier = Modifier.weight(1.5f))
                                            Text("$qTxt ${item.unit}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = PrimaryBlue, textAlign = TextAlign.Center, modifier = Modifier.weight(0.7f))
                                            Text(CurrencyFormatter.bdt(item.unitPrice), style = MaterialTheme.typography.bodySmall, color = SecondaryTextSlate, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                            Text(CurrencyFormatter.bdt(item.lineTotal), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = DeepNavy, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f))
                                        }
                                        HorizontalDivider(color = Color(0xFFF1F5F9))
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${t.paid}: ${CurrencyFormatter.bdt(inv.paidAmount)} | ${t.due}: ${CurrencyFormatter.bdt(inv.dueAmount)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (inv.dueAmount > 0) ErrorRed else SuccessGreen
                                    )
                                    Text(
                                        text = "${t.grandTotalLabel}: ${CurrencyFormatter.bdt(inv.grandTotal)}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = PrimaryBlue
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

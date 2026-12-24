package com.example.ui.screens.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.core.data.CashCalculator
import com.example.core.data.CashDepositChannel
import com.example.core.data.CashLedgerPeriod
import com.example.core.data.CashLedgerRow
import com.example.core.data.CashManualEntry
import com.example.core.util.CurrencyFormatter
import com.example.core.util.DateUtils
import com.example.ui.components.EmptyStateView
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.PrimaryBlue
import com.example.ui.theme.SecondaryTextSlate
import com.example.ui.theme.SuccessGreen
import com.example.ui.viewmodel.HisabNexaUiState
import com.example.ui.viewmodel.HisabNexaViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import kotlinx.coroutines.delay

@Composable
fun CashLedgerScreen(
    vm: HisabNexaViewModel,
    state: HisabNexaUiState,
    languageCode: String = "bn",
    onBack: () -> Unit = {}
) {
    val isBn = languageCode == "bn"
    val cashEntries by vm.cashEntries.collectAsState()
    val isCashSyncing by vm.isCashSyncing.collectAsState()
    val cashSyncTableMissing by vm.cashSyncTableMissing.collectAsState()

    // Live sync with Web/Supabase whenever Cash Ledger opens and every 10s while visible
    LaunchedEffect(state.activeBusiness?.id) {
        while (true) {
            vm.refreshCashEntriesSilently()
            delay(10_000L)
        }
    }

    var selectedPeriod by remember { mutableStateOf(CashLedgerPeriod.TODAY) }
    var filterKey by remember { mutableStateOf("all") } // "all", "sale", "expense", "cash_in", "deposit"
    var showAddCashSheet by remember { mutableStateOf(false) }
    var showDepositSheet by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<CashManualEntry?>(null) }
    var previewReceiptEntry by remember { mutableStateOf<CashManualEntry?>(null) }
    var invoiceTarget by remember { mutableStateOf<CashManualEntry?>(null) }

    val todayKey = DateUtils.todayKey()
    val summary = remember(state.sales, state.payments, state.expenses, cashEntries, selectedPeriod, todayKey) {
        CashCalculator.computeSummary(
            sales = state.sales,
            payments = state.payments,
            expenses = state.expenses,
            manualEntries = cashEntries,
            period = selectedPeriod,
            anchorDateKey = todayKey
        )
    }

    val allRows = remember(state.sales, state.payments, state.expenses, cashEntries, selectedPeriod, todayKey) {
        CashCalculator.buildRows(
            sales = state.sales,
            payments = state.payments,
            expenses = state.expenses,
            manualEntries = cashEntries,
            period = selectedPeriod,
            anchorDateKey = todayKey
        )
    }

    val filteredRows = remember(allRows, filterKey) {
        if (filterKey == "all") allRows else allRows.filter { it.filterKey == filterKey }
    }

    val onTheme = if (PrimaryBlue.luminance() > 0.55f) Color(0xFF1C1917) else Color.White
    val onThemeMuted = onTheme.copy(alpha = 0.8f)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 14.dp, top = 8.dp, end = 14.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Compact Header Bar
        item(key = "cash_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("cash_ledger_back_btn")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = if (isBn) "পেছনে" else "Back",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isBn) "এখন ক্যাশ হিসাব" else "Cash Register",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = DateUtils.displayDatePretty(todayKey, languageCode),
                        fontSize = 11.sp,
                        color = SecondaryTextSlate,
                        maxLines = 1
                    )
                }
                IconButton(
                    onClick = { vm.refreshCashEntriesSilently() },
                    enabled = !isCashSyncing,
                    modifier = Modifier.testTag("cash_ledger_sync_btn")
                ) {
                    if (isCashSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = PrimaryBlue
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Sync,
                            contentDescription = if (isBn) "সিঙ্ক করুন" else "Sync",
                            tint = PrimaryBlue
                        )
                    }
                }
            }
        }

        if (cashSyncTableMissing) {
            item(key = "cash_table_missing_notice") {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFEF3C7),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Info,
                            contentDescription = null,
                            tint = Color(0xFFB45309),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (isBn) {
                                "ওয়েবের সাথে ক্যাশ/ব্যাংক জমা সিঙ্ক চালু করতে Supabase-এ আপডেট schema.sql (cash_entries) রান করুন।"
                            } else {
                                "Run updated schema.sql (cash_entries) in Supabase to enable live Web cash/bank deposit sync."
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF92400E),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 2. Uniform Theme Hero Card with Crystal-Clear Cash Breakdown
        item(key = "cash_hero_summary") {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = PrimaryBlue,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cash_hero_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = when (selectedPeriod) {
                                    CashLedgerPeriod.TODAY -> if (isBn) "আজকের ক্যাশে আছে" else "Cash in Hand Today"
                                    CashLedgerPeriod.MONTH -> if (isBn) "এই মাসে ক্যাশ ব্যালেন্স" else "Cash Balance (Month)"
                                    CashLedgerPeriod.ALL -> if (isBn) "মোট ক্যাশ ব্যালেন্স" else "Total Cash Balance"
                                },
                                fontSize = 11.5.sp,
                                color = onThemeMuted,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = CurrencyFormatter.bdtLocalized(summary.closingCash, languageCode),
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = onTheme,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(onTheme.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.AccountBalanceWallet,
                                contentDescription = null,
                                tint = onTheme,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Period Selector Pills inside hero card
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            CashLedgerPeriod.TODAY to if (isBn) "আজকে" else "Today",
                            CashLedgerPeriod.MONTH to if (isBn) "এই মাস" else "Month",
                            CashLedgerPeriod.ALL to if (isBn) "সব সময়" else "All Time"
                        ).forEach { (period, label) ->
                            val active = selectedPeriod == period
                            Surface(
                                onClick = { selectedPeriod = period },
                                shape = RoundedCornerShape(50),
                                color = if (active) onTheme else onTheme.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("cash_period_${period.key}")
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) PrimaryBlue else onTheme,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.8.dp, color = onTheme.copy(alpha = 0.2f))

                    // Crystal-clear cash equation breakdown (compact 2-column grid)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (selectedPeriod != CashLedgerPeriod.ALL) {
                            CashBreakdownRow(
                                label = if (isBn) "আগের ক্যাশ জের" else "Opening Cash",
                                value = CurrencyFormatter.bdtLocalized(summary.openingCash, languageCode),
                                valueColor = onTheme,
                                labelColor = onThemeMuted
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CashMiniBreakdownBox(
                                label = if (isBn) "+ বিক্রি নগদ" else "+ Sales Cash",
                                value = CurrencyFormatter.bdtLocalized(summary.salesPaidIn, languageCode),
                                subNote = if (summary.salesGrossTotal > summary.salesPaidIn + 0.5) {
                                    if (isBn) "মোট ${CurrencyFormatter.bdtLocalized(summary.salesGrossTotal, languageCode)}"
                                    else "Gross ${CurrencyFormatter.bdt(summary.salesGrossTotal)}"
                                } else null,
                                containerColor = onTheme.copy(alpha = 0.12f),
                                labelColor = onThemeMuted,
                                valueColor = onTheme,
                                modifier = Modifier.weight(1f)
                            )
                            CashMiniBreakdownBox(
                                label = if (isBn) "+ ক্যাশ যোগ" else "+ Cash In",
                                value = CurrencyFormatter.bdtLocalized(summary.manualCashIn, languageCode),
                                subNote = if (summary.dueCollectedIn > 0.0) {
                                    if (isBn) "বাকি আদায় ${CurrencyFormatter.bdtLocalized(summary.dueCollectedIn, languageCode)}"
                                    else "Due ${CurrencyFormatter.bdt(summary.dueCollectedIn)}"
                                } else null,
                                containerColor = onTheme.copy(alpha = 0.12f),
                                labelColor = onThemeMuted,
                                valueColor = onTheme,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CashMiniBreakdownBox(
                                label = if (isBn) "− খরচ" else "− Expenses",
                                value = CurrencyFormatter.bdtLocalized(summary.expenseOut, languageCode),
                                subNote = null,
                                containerColor = onTheme.copy(alpha = 0.12f),
                                labelColor = onThemeMuted,
                                valueColor = onTheme,
                                modifier = Modifier.weight(1f)
                            )
                            CashMiniBreakdownBox(
                                label = if (isBn) "− ক্যাশ জমা" else "− Deposited",
                                value = CurrencyFormatter.bdtLocalized(summary.depositOut, languageCode),
                                subNote = null,
                                containerColor = onTheme.copy(alpha = 0.12f),
                                labelColor = onThemeMuted,
                                valueColor = onTheme,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // 3. Action Buttons: ক্যাশ যোগ করুন | ক্যাশ জমা দিন
        item(key = "cash_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { showAddCashSheet = true },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SuccessGreen,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("cash_ledger_add_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isBn) "ক্যাশ যোগ করুন" else "Add Cash",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = { showDepositSheet = true },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryBlue,
                        contentColor = onTheme
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("cash_ledger_deposit_btn")
                ) {
                    Icon(Icons.Rounded.AccountBalance, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isBn) "ক্যাশ জমা দিন" else "Deposit Cash",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // 4. Filter Pills
        item(key = "cash_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "all" to (if (isBn) "সব" else "All"),
                    "sale" to (if (isBn) "বিক্রি" else "Sales"),
                    "expense" to (if (isBn) "খরচ" else "Expenses"),
                    "cash_in" to (if (isBn) "ক্যাশ যোগ" else "Cash In"),
                    "deposit" to (if (isBn) "ক্যাশ জমা" else "Deposits")
                ).forEach { (key, label) ->
                    val selected = filterKey == key
                    FilterChip(
                        selected = selected,
                        onClick = { filterKey = key },
                        label = {
                            Text(
                                text = label,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryBlue,
                            selectedLabelColor = onTheme
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = MaterialTheme.colorScheme.outline,
                            selectedBorderColor = PrimaryBlue
                        ),
                        modifier = Modifier.testTag("cash_filter_$key")
                    )
                }
            }
        }

        // 5. Section Header
        item(key = "cash_list_label") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isBn) "লেনদেনের বিবরণ" else "Cash Transactions",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "${DateUtils.localizeDigits(filteredRows.size.toString(), languageCode)} ${if (isBn) "টি" else "items"}",
                    fontSize = 11.sp,
                    color = SecondaryTextSlate,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // 6. Ledger Rows
        if (filteredRows.isEmpty()) {
            item(key = "cash_empty") {
                EmptyStateView(
                    title = if (isBn) "কোনো ক্যাশ লেনদেন নেই" else "No cash entries yet",
                    subtitle = if (isBn) "বিক্রি, খরচ, ক্যাশ যোগ বা জমা এখানে স্বয়ংক্রিয়ভাবে দেখাবে" else "Sales, expenses, cash-in, and deposits will appear here"
                )
            }
        } else {
            items(filteredRows, key = { it.id }) { row ->
                CashLedgerItemCard(
                    row = row,
                    languageCode = languageCode,
                    onOpenInvoice = { invoiceTarget = it },
                    onPreviewReceipt = { previewReceiptEntry = it },
                    onDeleteManual = { deleteTarget = it }
                )
            }
        }
    }

    if (showAddCashSheet) {
        AddCashInSheet(
            currentCashBalance = summary.allTimeCurrentCash,
            languageCode = languageCode,
            onSave = { amount, note, dateKey ->
                vm.addCashIn(
                    amount = amount,
                    note = note,
                    dateKey = dateKey,
                    onCreated = { created -> invoiceTarget = created }
                )
                showAddCashSheet = false
            },
            onDismiss = { showAddCashSheet = false }
        )
    }

    if (showDepositSheet) {
        CashDepositSheet(
            currentCashBalance = summary.allTimeCurrentCash,
            languageCode = languageCode,
            onSave = { channel, account, amount, txId, note, receiptUri, dateKey ->
                vm.addCashDeposit(
                    channel = channel,
                    accountNameOrNumber = account,
                    amount = amount,
                    transactionId = txId,
                    note = note,
                    receiptUri = receiptUri,
                    dateKey = dateKey,
                    onCreated = { created -> invoiceTarget = created }
                )
                showDepositSheet = false
            },
            onDismiss = { showDepositSheet = false }
        )
    }

    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = {
                Text(
                    if (isBn) "এন্ট্রি মুছে ফেলবেন?" else "Delete Cash Entry?",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                val label = if (entry.kind == CashManualEntry.KIND_CASH_IN) {
                    if (isBn) "ক্যাশ যোগ" else "Cash In"
                } else {
                    CashDepositChannel.fromKey(entry.channel).label(isBn)
                }
                Text(
                    text = "$label • ${CurrencyFormatter.bdtLocalized(entry.amount, languageCode)}",
                    fontSize = 13.sp,
                    color = SecondaryTextSlate
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteCashEntry(entry.id)
                        deleteTarget = null
                    }
                ) {
                    Text(
                        if (isBn) "মুছুন" else "Delete",
                        color = ErrorRed,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(if (isBn) "বাতিল" else "Cancel")
                }
            }
        )
    }

    invoiceTarget?.let { entry ->
        val freshEntry = cashEntries.firstOrNull {
            it.id == entry.id ||
                (entry.invoiceNumber.isNotBlank() && it.invoiceNumber.equals(entry.invoiceNumber, ignoreCase = true))
        } ?: entry
        CashDepositInvoiceDialog(
            entry = freshEntry,
            business = state.activeBusiness,
            languageCode = languageCode,
            cashBalanceAfter = summary.allTimeCurrentCash,
            onPreviewImage = { previewReceiptEntry = freshEntry },
            onDismiss = { invoiceTarget = null }
        )
    }

    previewReceiptEntry?.let { entry ->
        val localValid = entry.receiptLocalPath?.takeIf { it.isNotBlank() && File(it).exists() }
        val previewPath = localValid ?: entry.receiptRemoteUrl?.takeIf { it.isNotBlank() }
        if (!previewPath.isNullOrBlank()) {
            val ch = CashDepositChannel.fromKey(entry.channel)
            val sub = buildString {
                if (entry.invoiceNumber.isNotBlank()) append(entry.invoiceNumber)
                if (entry.accountNameOrNumber.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append(entry.accountNameOrNumber)
                }
                if (entry.transactionId.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append("TxID: ${entry.transactionId}")
                }
            }
            CashReceiptPreviewDialog(
                imagePath = previewPath,
                title = "${ch.label(isBn)} • ${CurrencyFormatter.bdtLocalized(entry.amount, languageCode)}",
                subtitle = sub,
                languageCode = languageCode,
                onDismiss = { previewReceiptEntry = null }
            )
        }
    }
}

@Composable
private fun CashBreakdownRow(
    label: String,
    value: String,
    valueColor: Color,
    labelColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 11.sp, color = labelColor, fontWeight = FontWeight.Medium)
        Text(text = value, fontSize = 12.sp, color = valueColor, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CashMiniBreakdownBox(
    label: String,
    value: String,
    subNote: String?,
    containerColor: Color,
    labelColor: Color,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(text = label, fontSize = 10.5.sp, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = value, fontSize = 13.sp, color = valueColor, fontWeight = FontWeight.Bold, maxLines = 1)
        if (!subNote.isNullOrBlank()) {
            Text(text = subNote, fontSize = 9.5.sp, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CashLedgerItemCard(
    row: CashLedgerRow,
    languageCode: String,
    onOpenInvoice: (CashManualEntry) -> Unit,
    onPreviewReceipt: (CashManualEntry) -> Unit,
    onDeleteManual: (CashManualEntry) -> Unit
) {
    val isBn = languageCode == "bn"
    val isPositive = row.signedAmount >= 0.0
    val amountColor = if (isPositive) SuccessGreen else ErrorRed
    val signPrefix = if (isPositive) "+" else "−"
    val absAmount = kotlin.math.abs(row.signedAmount)

    val timeLabel = remember(row.dateKey, row.sortTimeMs, languageCode) {
        val datePretty = DateUtils.displayDatePretty(row.dateKey, languageCode)
        if (row.sortTimeMs > 0L) {
            val sdf = SimpleDateFormat("hh:mm a", Locale.US)
            "$datePretty • ${sdf.format(Date(row.sortTimeMs))}"
        } else {
            datePretty
        }
    }

    val title: String
    val subtitle: String
    val icon = when (row) {
        is CashLedgerRow.SaleRow -> {
            title = if (row.sale.customerName.isNotBlank()) {
                if (isBn) "বিক্রি • ${row.sale.customerName}" else "Sale • ${row.sale.customerName}"
            } else {
                if (isBn) "পণ্য বিক্রি" else "Product Sale"
            }
            val invPart = if (row.sale.invoiceNumber.isNotBlank()) row.sale.invoiceNumber else ""
            val autoTag = if (isBn) "অটো" else "Auto"
            subtitle = listOf(invPart, autoTag).filter { it.isNotBlank() }.joinToString(" • ")
            Icons.Rounded.PointOfSale
        }
        is CashLedgerRow.DuePaymentRow -> {
            title = if (row.payment.partyName.isNotBlank()) {
                if (isBn) "বাকি আদায় • ${row.payment.partyName}" else "Due Collected • ${row.payment.partyName}"
            } else {
                if (isBn) "বাকি আদায়" else "Due Collection"
            }
            subtitle = row.payment.paymentMethod.uppercase(Locale.US)
            Icons.Rounded.Payments
        }
        is CashLedgerRow.ExpenseRow -> {
            title = row.expense.category.ifBlank { if (isBn) "দোকানের খরচ" else "Expense" }
            subtitle = row.expense.description.ifBlank { if (isBn) "খরচ (অটো)" else "Expense (Auto)" }
            Icons.Rounded.ReceiptLong
        }
        is CashLedgerRow.ManualRow -> {
            val e = row.entry
            if (e.kind == CashManualEntry.KIND_CASH_IN) {
                title = if (isBn) "ক্যাশ যোগ" else "Cash Added"
                subtitle = e.note.ifBlank { if (isBn) "সরাসরি ক্যাশ ইনপুট" else "Direct cash in" }
                Icons.Rounded.AddCard
            } else {
                val ch = CashDepositChannel.fromKey(e.channel)
                title = if (isBn) "${ch.labelBn} জমা" else "${ch.labelEn} Deposit"
                subtitle = buildString {
                    if (e.accountNameOrNumber.isNotBlank()) append(e.accountNameOrNumber)
                    if (e.transactionId.isNotBlank()) {
                        if (isNotEmpty()) append(" • ")
                        append("TxID: ${e.transactionId}")
                    }
                    if (e.note.isNotBlank()) {
                        if (isNotEmpty()) append(" • ")
                        append(e.note)
                    }
                }.ifBlank { if (isBn) "ক্যাশ জমা" else "Cash deposit" }
                depositChannelIcon(ch)
            }
        }
    }

    val iconTint = if (isPositive) SuccessGreen else PrimaryBlue

    val manualEntry = (row as? CashLedgerRow.ManualRow)?.entry
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (manualEntry != null) Modifier.clickable { onOpenInvoice(manualEntry) }
                else Modifier
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(iconTint.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = SecondaryTextSlate,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = timeLabel,
                            fontSize = 10.sp,
                            color = SecondaryTextSlate.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (manualEntry != null) {
                            Icon(
                                imageVector = if (manualEntry.isSynced) Icons.Rounded.CloudDone else Icons.Rounded.CloudUpload,
                                contentDescription = if (manualEntry.isSynced) "Synced" else "Syncing",
                                tint = if (manualEntry.isSynced) SuccessGreen else SecondaryTextSlate,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                    if (manualEntry != null && manualEntry.invoiceNumber.isNotBlank()) {
                        Text(
                            text = "${if (isBn) "ইনভয়েস" else "INV"}: ${manualEntry.invoiceNumber}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PrimaryBlue,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "$signPrefix${CurrencyFormatter.bdtLocalized(absAmount, languageCode)}",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = amountColor,
                        maxLines = 1
                    )
                    if (manualEntry != null) {
                        IconButton(
                            onClick = { onDeleteManual(manualEntry) },
                            modifier = Modifier.testTag("cash_delete_${manualEntry.id}")
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = if (isBn) "মুছুন" else "Delete",
                                tint = SecondaryTextSlate,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Invoice & Receipt strip for manual Cash In / Bank Deposit rows
            if (manualEntry != null) {
                val localFile = manualEntry.receiptLocalPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val remoteUrl = manualEntry.receiptRemoteUrl?.takeIf { it.isNotBlank() }
                val thumbModel: Any? = localFile ?: remoteUrl
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = { onOpenInvoice(manualEntry) },
                        shape = RoundedCornerShape(10.dp),
                        color = PrimaryBlue.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("cash_invoice_btn_${manualEntry.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.Receipt,
                                contentDescription = null,
                                tint = PrimaryBlue,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (manualEntry.kind == CashManualEntry.KIND_CASH_IN) {
                                    if (isBn) "রশিদ দেখুন" else "View Receipt"
                                } else {
                                    if (isBn) "ব্যাংক ইনভয়েস" else "Deposit Invoice"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue,
                                maxLines = 1
                            )
                        }
                    }
                    if (thumbModel != null) {
                        Surface(
                            onClick = { onPreviewReceipt(manualEntry) },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("cash_slip_btn_${manualEntry.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AsyncImage(
                                    model = thumbModel,
                                    contentDescription = if (isBn) "রশিদ ছবি" else "Receipt photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                )
                                Text(
                                    text = if (isBn) "স্লিপ" else "Slip",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

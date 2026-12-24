package com.example.ui.screens.inventory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.BorderLight

/**
 * Resolves a relevant Material Symbol icon for a product based on its category and name.
 */
fun productCategoryIcon(categoryName: String, productName: String = ""): ImageVector {
    val cat = categoryName.trim().lowercase()
    val combined = "$cat ${productName.trim().lowercase()}"
    return when {
        cat.contains("tablet") || cat.contains("ipad") || cat.contains("ট্যাব") ||
            combined.contains("tablet") || combined.contains("ipad") || combined.contains("galaxy tab") -> Icons.Rounded.TabletAndroid
        cat.contains("mobile") || cat.contains("phone") || cat.contains("মোবাইল") || cat.contains("ফোন") -> Icons.Rounded.Smartphone
        cat.contains("laptop") || cat.contains("ল্যাপটপ") || combined.contains("macbook") || combined.contains("laptop") -> Icons.Rounded.Laptop
        cat.contains("computer") || cat.contains("desktop") || cat == "pc" || cat.contains("কম্পিউটার") || cat.contains("ডেস্কটপ") -> Icons.Rounded.DesktopWindows
        cat.contains("monitor") || cat.contains("মনিটর") || combined.contains("monitor") -> Icons.Rounded.Monitor
        cat == "tv" || cat.contains("television") || cat.contains("টিভি") -> Icons.Rounded.Tv
        cat.contains("headphone") || cat.contains("earphone") || cat.contains("buds") || cat.contains("হেডফোন") ||
            combined.contains("airpods") || combined.contains("buds") -> Icons.Rounded.Headphones
        cat.contains("charger") || cat.contains("চার্জার") || combined.contains("adapter") || combined.contains("charger") -> Icons.Rounded.BatteryChargingFull
        cat.contains("watch") || cat.contains("স্মার্টওয়াচ") || cat.contains("ওয়াচ") -> Icons.Rounded.Watch
        cat.contains("fridge") || cat.contains("refrigerator") || cat.contains("ফ্রিজ") -> Icons.Rounded.Kitchen
        cat == "ac" || cat.contains("air condition") || cat.contains("এসি") -> Icons.Rounded.AcUnit
        cat.contains("washing") || cat.contains("ওয়াশিং") -> Icons.Rounded.LocalLaundryService
        cat.contains("camera") || cat.contains("ক্যামেরা") -> Icons.Rounded.PhotoCamera
        cat.contains("speaker") || cat.contains("স্পিকার") -> Icons.Rounded.Speaker
        cat.contains("printer") || cat.contains("প্রিন্টার") -> Icons.Rounded.Print
        cat.contains("router") || cat.contains("রাউটার") -> Icons.Rounded.Router
        cat.contains("accessor") || cat.contains("এক্সেসরিজ") -> Icons.Rounded.Cable
        combined.contains("phone") || combined.contains("iphone") || combined.contains("galaxy") || combined.contains("redmi") -> Icons.Rounded.Smartphone
        combined.contains("desktop") || combined.contains("pc") -> Icons.Rounded.DesktopWindows
        else -> Icons.Rounded.DevicesOther
    }
}

/**
 * Splits a product's color specification string into distinct trimmed color labels.
 */
fun parseProductColors(rawColor: String): List<String> {
    if (rawColor.isBlank()) return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<String>()
    rawColor
        .split(Regex("[,;/•+&]|\\band\\b|\\bএবং\\b", RegexOption.IGNORE_CASE))
        .map { it.trim() }
        .filter { it.isNotBlank() && it != "-" }
        .forEach { token ->
            val key = token.lowercase()
            if (seen.add(key)) result.add(token)
        }
    return result
}

/**
 * Maps English & Bengali product color names and popular electronics shades to display Color swatches.
 */
fun resolveColorSwatch(colorName: String): Color {
    val lower = colorName.trim().lowercase()
    return when {
        // Blacks & darks
        lower.contains("phantom black") || lower.contains("midnight") || lower.contains("obsidian") ||
            lower.contains("black") || lower.contains("কালো") -> Color(0xFF1E293B)
        lower.contains("graphite") || lower.contains("charcoal") || lower.contains("space gray") ||
            lower.contains("space grey") -> Color(0xFF475569)
        // Whites & lights
        lower.contains("starlight") || lower.contains("cream") || lower.contains("ivory") ||
            lower.contains("beige") -> Color(0xFFF5F0E1)
        lower.contains("white") || lower.contains("pearl") || lower.contains("সাদা") -> Color(0xFFF8FAFC)
        // Silvers & grays
        lower.contains("titanium") && !lower.contains("blue") && !lower.contains("black") -> Color(0xFF8A857C)
        lower.contains("silver") || lower.contains("রুপালী") || lower.contains("সিলভার") -> Color(0xFFCBD5E1)
        lower.contains("gray") || lower.contains("grey") || lower.contains("ধূসর") -> Color(0xFF94A3B8)
        // Blues & cyans
        lower.contains("navy") || lower.contains("dark blue") || lower.contains("deep blue") -> Color(0xFF1E3A8A)
        lower.contains("sky") || lower.contains("ice blue") || lower.contains("light blue") || lower.contains("আকাশী") -> Color(0xFF38BDF8)
        lower.contains("cyan") || lower.contains("aqua") || lower.contains("turquoise") -> Color(0xFF06B6D4)
        lower.contains("teal") || lower.contains("সি গ্রিন") -> Color(0xFF0D9488)
        lower.contains("blue") || lower.contains("নীল") -> Color(0xFF2563EB)
        // Greens
        lower.contains("mint") || lower.contains("lime") || lower.contains("light green") -> Color(0xFF6EE7B7)
        lower.contains("olive") || lower.contains("sage") || lower.contains("emerald") -> Color(0xFF059669)
        lower.contains("green") || lower.contains("সবুজ") -> Color(0xFF16A34A)
        // Pinks, reds, oranges
        lower.contains("rose gold") -> Color(0xFFE0A899)
        lower.contains("pink") || lower.contains("rose") || lower.contains("গোলাপী") || lower.contains("গোলাপি") -> Color(0xFFEC4899)
        lower.contains("maroon") || lower.contains("burgundy") || lower.contains("মেরুন") -> Color(0xFF881337)
        lower.contains("coral") || lower.contains("peach") -> Color(0xFFFB7185)
        lower.contains("red") || lower.contains("crimson") || lower.contains("লাল") -> Color(0xFFDC2626)
        lower.contains("orange") || lower.contains("কমলা") -> Color(0xFFF97316)
        // Yellows & golds
        lower.contains("gold") || lower.contains("champagne") || lower.contains("সোনালী") || lower.contains("সোনালি") -> Color(0xFFD4AF37)
        lower.contains("yellow") || lower.contains("amber") || lower.contains("হলুদ") -> Color(0xFFEAB308)
        // Purples
        lower.contains("lavender") || lower.contains("lilac") -> Color(0xFFC084FC)
        lower.contains("purple") || lower.contains("violet") || lower.contains("বেগুনী") || lower.contains("বেগুনি") -> Color(0xFF7C3AED)
        // Browns & bronzes
        lower.contains("bronze") || lower.contains("copper") -> Color(0xFFB45309)
        lower.contains("brown") || lower.contains("chocolate") || lower.contains("বাদামী") || lower.contains("বাদামি") -> Color(0xFF78350F)
        // Fallback neutral blue-gray
        else -> Color(0xFF64748B)
    }
}

private fun findColorStockQty(colorLabel: String, colorStock: Map<String, Int>): Int? {
    if (colorStock.isEmpty()) return null
    val key = colorLabel.trim().lowercase()
    return colorStock.entries.firstOrNull { it.key.trim().lowercase() == key }?.value
}

/**
 * Single crisp color swatch chip with color dot, high-contrast label, and optional per-color stock qty.
 */
@Composable
private fun ColorSwatchChip(
    colorLabel: String,
    qty: Int? = null,
    isBn: Boolean = true
) {
    val swatch = resolveColorSwatch(colorLabel)
    val isLight = swatch.luminance() > 0.68f
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val chipBg = when {
        isDarkSurface -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        isLight -> Color(0xFFF1F5F9)
        else -> swatch.copy(alpha = 0.09f)
    }
    val chipBorder = when {
        isDarkSurface -> MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
        isLight -> Color(0xFFCBD5E1)
        else -> swatch.copy(alpha = 0.35f)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = chipBg,
        border = BorderStroke(0.9.dp, chipBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.5.dp)
                    .clip(CircleShape)
                    .background(swatch)
                    .border(
                        width = if (isLight) 1.dp else 0.5.dp,
                        color = if (isLight) Color(0xFF64748B) else Color.Black.copy(alpha = 0.22f),
                        shape = CircleShape
                    )
            )
            Text(
                text = colorLabel,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false
            )
            if (qty != null) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = if (isBn) "$qty পিস" else "$qty pcs",
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp)
                    )
                }
            }
        }
    }
}

/**
 * Horizontally scrollable strip of compact color swatch chips displaying each color's actual swatch dot, label, and optional stock qty.
 */
@Composable
fun ProductColorSwatchStrip(
    colors: List<String>,
    modifier: Modifier = Modifier,
    colorStock: Map<String, Int> = emptyMap(),
    isBn: Boolean = true
) {
    val displayColors = if (colors.isNotEmpty()) colors else colorStock.keys.toList()
    if (displayColors.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        displayColors.forEach { colorLabel ->
            ColorSwatchChip(
                colorLabel = colorLabel,
                qty = findColorStockQty(colorLabel, colorStock),
                isBn = isBn
            )
        }
    }
}

/**
 * Multi-row wrapping grid of color swatch chips so every color (and optional stock qty) is visible at once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductColorSwatchFlow(
    colors: List<String>,
    modifier: Modifier = Modifier,
    colorStock: Map<String, Int> = emptyMap(),
    isBn: Boolean = true
) {
    val displayColors = if (colors.isNotEmpty()) colors else colorStock.keys.toList()
    if (displayColors.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        displayColors.forEach { colorLabel ->
            ColorSwatchChip(
                colorLabel = colorLabel,
                qty = findColorStockQty(colorLabel, colorStock),
                isBn = isBn
            )
        }
    }
}

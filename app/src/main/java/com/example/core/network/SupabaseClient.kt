package com.example.core.network

import android.util.Base64
import com.example.core.config.PreferencesManager
import com.example.core.config.SupabaseConfig
import com.example.core.model.AuthRefreshRequest
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class SupabaseClient(private val prefs: PreferencesManager) {

    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val refreshMutex = Mutex()

    // Keep idle REST sockets shorter than Cloudflare/Supabase/mobile NAT timeouts so dead sockets aren't reused
    private val sharedConnectionPool = ConnectionPool(6, 10, TimeUnit.SECONDS)

    // Auth endpoints (login, signup, token refresh) ALWAYS use fresh HTTP/1.1 sockets with zero stale reuse
    private val authConnectionPool = ConnectionPool(0, 1, TimeUnit.SECONDS)

    // Cap parallel bursts against Supabase to prevent server-side resets during full syncs
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 12
        maxRequestsPerHost = 6
    }

    private val authDispatcher = Dispatcher().apply {
        maxRequests = 4
        maxRequestsPerHost = 2
    }

    fun resetAuthConnectionPool() {
        runCatching { authConnectionPool.evictAll() }
    }

    fun resetConnectionPool() {
        runCatching { sharedConnectionPool.evictAll() }
        runCatching { authConnectionPool.evictAll() }
    }

    private fun responseCount(response: Response): Int {
        var result = 1
        var prior = response.priorResponse
        while (prior != null) {
            result++
            prior = prior.priorResponse
        }
        return result
    }

    fun extractJwtUserId(jwt: String): String {
        if (jwt.isBlank()) return ""
        return try {
            val parts = jwt.split(".")
            if (parts.size < 2) return ""
            val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(payloadBytes, Charsets.UTF_8)).optString("sub").trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isJwtExpiringSoon(jwt: String): Boolean {
        if (jwt.isBlank()) return true
        return try {
            val parts = jwt.split(".")
            if (parts.size < 2) return false
            val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val exp = JSONObject(String(payloadBytes, Charsets.UTF_8)).optLong("exp", 0L)
            if (exp <= 0L) false else (System.currentTimeMillis() / 1000L) >= (exp - 120L)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun ensureValidAccessToken(forceRefresh: Boolean = false, failedToken: String? = null): Boolean {
        if (!SupabaseConfig.isConfigured) return false
        return refreshMutex.withLock {
            val current = prefs.current()
            val startUid = current.userId
            if (startUid.isBlank()) return@withLock false
            if (failedToken != null && current.accessToken.isNotBlank() && current.accessToken != failedToken) {
                val curSub = extractJwtUserId(current.accessToken)
                return@withLock curSub.isBlank() || curSub == startUid
            }
            val tokenSub = extractJwtUserId(current.accessToken)
            val tokenMatchesUser = tokenSub.isBlank() || tokenSub == startUid
            if (!forceRefresh && tokenMatchesUser && current.accessToken.isNotBlank() && !isJwtExpiringSoon(current.accessToken)) {
                return@withLock true
            }
            val refreshTok = current.refreshToken.ifBlank {
                current.savedAccounts.firstOrNull { it.userId == startUid }?.refreshToken.orEmpty()
            }
            if (refreshTok.isBlank()) {
                return@withLock tokenMatchesUser && current.accessToken.isNotBlank()
            }
            return@withLock try {
                val resp = anonAuthApi.refreshToken(AuthRefreshRequest(refreshTok))
                val body = resp.body()
                val newAccess = body?.accessToken
                if (resp.isSuccessful && !newAccess.isNullOrBlank()) {
                    val newRefresh = body.refreshToken?.takeIf { it.isNotBlank() } ?: refreshTok
                    val newSub = extractJwtUserId(newAccess)
                    val uid = body.user?.id?.takeIf { it.isNotBlank() } ?: newSub.ifBlank { startUid }
                    // Guard against cross-account overwrite if the user switched shops mid-refresh
                    if (newSub.isNotBlank() && newSub != startUid) {
                        prefs.updateSavedAccountTokens(uid, "", newAccess, newRefresh)
                        return@withLock false
                    }
                    val latest = prefs.current()
                    if (latest.userId == startUid) {
                        prefs.saveSession(newAccess, newRefresh, startUid, current.phone)
                        true
                    } else {
                        // Still preserve the rotated token in savedAccounts so single-use refresh token is never lost
                        prefs.updateSavedAccountTokens(startUid, current.phone, newAccess, newRefresh)
                        false
                    }
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun isSafeToRetryRequest(request: Request): Boolean {
        val method = request.method.uppercase()
        if (method in setOf("GET", "HEAD", "PATCH", "PUT", "DELETE", "OPTIONS")) {
            return true
        }
        val path = request.url.encodedPath
        if (path.contains("/rest/v1/profiles") &&
            request.header("Prefer").orEmpty().contains("resolution=merge-duplicates", ignoreCase = true)
        ) {
            return true
        }
        return path.contains("/auth/v1/token") ||
            path.contains("/rest/v1/rpc/get_") ||
            path.contains("/rest/v1/rpc/check_") ||
            path.contains("/rest/v1/rpc/is_") ||
            path.contains("/rest/v1/rpc/admin_get_") ||
            path.contains("/rest/v1/rpc/reconcile_")
    }

    private fun isGuaranteedUnsentIoError(e: IOException): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is ConnectException ||
                cur is UnknownHostException ||
                cur is NoRouteToHostException ||
                cur is SSLHandshakeException
            ) {
                return true
            }
            val simpleName = cur.javaClass.simpleName
            val msg = cur.message.orEmpty().lowercase()
            if (simpleName == "ConnectionShutdownException" ||
                (simpleName == "StreamResetException" && msg.contains("refused_stream")) ||
                msg.contains("broken pipe") ||
                msg.contains("epipe")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun isRetryableConnectionError(e: IOException): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is ConnectException ||
                cur is UnknownHostException ||
                cur is NoRouteToHostException ||
                cur is SSLHandshakeException ||
                cur is SocketException ||
                cur is EOFException ||
                cur is ProtocolException ||
                cur is SocketTimeoutException
            ) {
                return true
            }
            val simpleName = cur.javaClass.simpleName
            if (simpleName == "StreamResetException" || simpleName == "ConnectionShutdownException") {
                return true
            }
            val msg = cur.message.orEmpty().lowercase()
            if (cur is SSLException && (
                    msg.contains("reset") ||
                        msg.contains("closed") ||
                        msg.contains("broken") ||
                        msg.contains("abort") ||
                        msg.contains("eof") ||
                        msg.contains("pipe")
                    )
            ) {
                return true
            }
            if (msg.contains("connection reset") ||
                msg.contains("broken pipe") ||
                msg.contains("econnreset") ||
                msg.contains("epipe") ||
                msg.contains("unexpected end of stream") ||
                msg.contains("stream was reset") ||
                msg.contains("software caused connection abort") ||
                msg.contains("connection closed")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun isRetryableHttpStatus(code: Int): Boolean = code in setOf(502, 503, 504, 520, 522, 524)

    private fun createTransientRetryInterceptor(
        alwaysFreshSocket: Boolean,
        evictPool: () -> Unit
    ): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val safeMethod = isSafeToRetryRequest(original)
        val maxRetries = 3
        val backoffsMs = longArrayOf(300L, 700L, 1400L)

        var attempt = 0
        var forceFreshSocket = alwaysFreshSocket
        var lastError: IOException? = null

        while (attempt <= maxRetries) {
            val req = if (forceFreshSocket) {
                original.newBuilder().header("Connection", "close").build()
            } else {
                original
            }
            try {
                val response = chain.proceed(req)
                if (safeMethod && isRetryableHttpStatus(response.code) && attempt < maxRetries) {
                    response.close()
                    evictPool()
                    val delayMs = backoffsMs[attempt.coerceAtMost(backoffsMs.lastIndex)]
                    attempt++
                    forceFreshSocket = true
                    try {
                        Thread.sleep(delayMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Request interrupted during retry")
                    }
                    continue
                }
                return@Interceptor response
            } catch (e: IOException) {
                lastError = e
                val retryableIo = isRetryableConnectionError(e)
                val canRetry = retryableIo && (safeMethod || isGuaranteedUnsentIoError(e)) && attempt < maxRetries
                if (retryableIo) {
                    // Always evict dead pooled sockets so subsequent requests open a healthy connection
                    evictPool()
                }
                if (!canRetry) {
                    throw e
                }
                val delayMs = backoffsMs[attempt.coerceAtMost(backoffsMs.lastIndex)]
                attempt++
                forceFreshSocket = true
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
        throw lastError ?: IOException("Request failed after retries")
    }

    private val restRetryInterceptor = createTransientRetryInterceptor(
        alwaysFreshSocket = false,
        evictPool = { runCatching { sharedConnectionPool.evictAll() } }
    )

    private val authRetryInterceptor = createTransientRetryInterceptor(
        alwaysFreshSocket = true,
        evictPool = { runCatching { authConnectionPool.evictAll() } }
    )

    private val authHeaderInterceptor = Interceptor { chain ->
        val original = chain.request()
        val token = prefs.peekAccessToken() ?: runBlocking { prefs.current().accessToken }
        val builder = original.newBuilder()
            .header("apikey", SupabaseConfig.anonKey)
        if (original.method.equals("GET", ignoreCase = true) ||
            original.url.encodedPath.contains("/rest/v1/rpc/get_")
        ) {
            builder.header("Cache-Control", "no-cache, no-store, must-revalidate")
            builder.header("Pragma", "no-cache")
        }
        if (original.header("Content-Type") == null) {
            builder.header("Content-Type", "application/json")
        }
        if (token.isNotBlank()) {
            builder.header("Authorization", "Bearer $token")
        } else if (SupabaseConfig.anonKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${SupabaseConfig.anonKey}")
        }
        chain.proceed(builder.build())
    }

    private val tokenAuthenticator = Authenticator { _, response ->
        val path = response.request.url.encodedPath
        if (path.contains("/auth/v1/token") || path.contains("/auth/v1/signup") || path.contains("/auth/v1/logout")) {
            return@Authenticator null
        }
        if (responseCount(response) >= 2) {
            return@Authenticator null
        }
        val failedToken = response.request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != SupabaseConfig.anonKey }
            ?: return@Authenticator null

        val refreshed = runBlocking {
            ensureValidAccessToken(forceRefresh = true, failedToken = failedToken)
        }
        if (!refreshed) return@Authenticator null
        val updatedToken = runBlocking { prefs.current().accessToken }
        if (updatedToken.isBlank()) return@Authenticator null

        response.request.newBuilder()
            .header("Authorization", "Bearer $updatedToken")
            .build()
    }

    private val nonNullStringKeys = setOf(
        "category_name", "name", "description", "sku", "barcode", "qr_code",
        "unit", "status", "note", "notes", "email", "address", "phone",
        "company_name", "reference_note", "reason", "rejection_reason",
        "customer_name", "customer_phone", "supplier_name", "supplier_phone",
        "business_name", "business_address", "business_phone", "product_name",
        "party_name", "receipt_number", "staff_name", "staff_phone",
        "sender_number", "transaction_id", "title", "message", "category"
    )

    private val nonNullInvoiceNumberKeys = setOf(
        "quantity", "unit_price", "discount", "line_total",
        "subtotal", "discount_total", "vat_amount", "grand_total",
        "paid_amount", "due_amount"
    )

    private val webColorFieldKeys = listOf(
        "color", "colors", "colour", "colours",
        "product_color", "product_colors", "variant_color", "variant_colors",
        "available_colors", "color_name", "colour_name", "color_label", "color_options",
        "selected_color", "chosen_color", "sale_color", "sold_color", "shade", "finish"
    )
    private val webColorStockFieldKeys = listOf(
        "color_stock", "colorStock", "colour_stock", "colours_stock", "color_quantities",
        "color_breakdown", "stock_by_color", "colors_stock", "variant_stock",
        "color_stock_map", "colorStockMap", "color_variants", "color_stock_list",
        "variant_quantities", "color_counts", "stock_details", "color_stock_details",
        "color_wise_stock", "color_qty", "color_qty_map", "stock_map", "stock_breakdown",
        "color_stock_json", "color_info", "stock_colors", "color_distribution",
        "selected_colors", "sold_colors"
    )
    private val webRamFieldKeys = listOf("ram", "ram_gb", "memory", "product_ram")
    private val webRomFieldKeys = listOf("rom", "rom_gb", "storage", "internal_storage", "storage_gb", "product_rom")
    private val webBrandFieldKeys = listOf("brand", "brand_name", "company", "manufacturer")
    private val webModelFieldKeys = listOf("model", "model_name")
    private val webImeiFieldKeys = listOf("imei", "emei", "imei_number", "imei_numbers", "serial", "serial_number")
    private val webNestedSpecKeys = listOf(
        "metadata", "attributes", "specs", "specifications", "details_json", "meta", "extra", "details",
        "variant", "variation", "product_variation", "extra_info", "custom_fields"
    )

    private fun parseQtyInt(raw: Any?): Int? {
        return when (raw) {
            is Number -> raw.toDouble().toInt().takeIf { it >= 0 }
            is String -> {
                val norm = com.example.core.util.ProductSpecUtils.normalizeBengaliDigits(raw.trim())
                Regex("(-?\\d+(?:\\.\\d+)?)").find(norm)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()?.takeIf { it >= 0 }
            }
            else -> null
        }
    }

    private fun extractColorStockFromJsonAny(raw: Any?): Map<String, Int> {
        val result = linkedMapOf<String, Int>()
        when (raw) {
            null, JSONObject.NULL -> return emptyMap()
            is String -> {
                val t = raw.trim()
                when {
                    t.startsWith("{") && t.endsWith("}") ->
                        runCatching { JSONObject(t) }.getOrNull()?.let { result.putAll(extractColorStockFromJsonAny(it)) }
                    t.startsWith("[") && t.endsWith("]") ->
                        runCatching { JSONArray(t) }.getOrNull()?.let { result.putAll(extractColorStockFromJsonAny(it)) }
                    else -> result.putAll(com.example.core.util.ProductSpecUtils.parseColorStock(t))
                }
            }
            is JSONObject -> {
                val keys = raw.keys()
                while (keys.hasNext()) {
                    val k = keys.next().trim()
                    if (k.isBlank()) continue
                    val qty = parseQtyInt(raw.opt(k))
                    if (qty != null) {
                        result[k] = qty
                    } else {
                        val nested = raw.optJSONObject(k)
                        if (nested != null) {
                            val nQty = listOf(
                                "stock_quantity", "stock", "quantity", "qty", "count", "pcs", "available",
                                "stock_count", "available_qty", "available_stock", "remaining_stock", "in_stock", "on_hand", "quantity_on_hand"
                            ).firstNotNullOfOrNull { qk -> parseQtyInt(nested.opt(qk)) }
                            if (nQty != null) result[k] = nQty
                        }
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    val elem = raw.opt(i)
                    when (elem) {
                        is JSONObject -> {
                            val cName = listOf("color", "colour", "product_color", "variant_color", "color_name", "name", "label")
                                .firstNotNullOfOrNull { ck ->
                                    elem.optString(ck).trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                                }
                            val cQty = listOf(
                                "stock_quantity", "stock", "quantity", "qty", "count", "pcs", "available", "value",
                                "stock_count", "available_qty", "available_stock", "remaining_stock", "in_stock", "on_hand", "quantity_on_hand"
                            ).firstNotNullOfOrNull { qk -> parseQtyInt(elem.opt(qk)) }
                            if (!cName.isNullOrBlank() && cQty != null) {
                                result[cName] = (result[cName] ?: 0) + cQty
                            }
                        }
                        is String -> {
                            result.putAll(com.example.core.util.ProductSpecUtils.parseColorStock(elem))
                        }
                    }
                }
            }
        }
        return result
    }

    private fun extractWebColorStockFromObject(obj: JSONObject): Map<String, Int> {
        val merged = linkedMapOf<String, Int>()
        // 1. Direct color_stock / colorStock keys
        for (k in webColorStockFieldKeys) {
            if (obj.has(k)) {
                merged.putAll(extractColorStockFromJsonAny(obj.opt(k)))
            }
        }
        val arrayKeys = listOf(
            "colors", "color_options", "available_colors", "variants", "options",
            "product_variants", "variants_json"
        )
        // 2. colors / color_options / product_variants arrays containing per-color qty
        for (k in arrayKeys) {
            val raw = obj.opt(k) ?: continue
            if (raw is JSONArray || (raw is String && raw.trim().startsWith("["))) {
                merged.putAll(extractColorStockFromJsonAny(raw))
            }
        }
        // 3. Nested metadata / attributes / specs / details_json
        for (containerKey in webNestedSpecKeys) {
            val rawContainer = obj.opt(containerKey) ?: continue
            val nestedObj = when (rawContainer) {
                is JSONObject -> rawContainer
                is String -> {
                    val t = rawContainer.trim()
                    if (t.startsWith("{") && t.endsWith("}")) runCatching { JSONObject(t) }.getOrNull() else null
                }
                else -> null
            } ?: continue
            for (k in webColorStockFieldKeys) {
                if (nestedObj.has(k)) merged.putAll(extractColorStockFromJsonAny(nestedObj.opt(k)))
            }
            for (k in arrayKeys) {
                val raw = nestedObj.opt(k) ?: continue
                if (raw is JSONArray || (raw is String && raw.trim().startsWith("["))) {
                    merged.putAll(extractColorStockFromJsonAny(raw))
                }
            }
        }
        return merged
    }

    private fun extractWebFieldValue(raw: Any?, nestedKeys: List<String> = webColorFieldKeys): String {
        return when (raw) {
            null, JSONObject.NULL -> ""
            is String -> raw.trim().takeUnless { it.equals("null", ignoreCase = true) || it == "[]" || it == "{}" }.orEmpty()
            is Number -> raw.toString().trim()
            is JSONArray -> buildList {
                for (i in 0 until raw.length()) {
                    val v = extractWebFieldValue(raw.opt(i), nestedKeys)
                    if (v.isNotBlank()) add(v)
                }
            }.distinctBy { it.lowercase() }.joinToString(", ")
            is JSONObject -> {
                nestedKeys.firstNotNullOfOrNull { k ->
                    extractWebFieldValue(raw.opt(k), nestedKeys).takeIf { it.isNotBlank() }
                } ?: extractWebFieldValue(raw.opt("name"), nestedKeys)
                    .ifBlank { extractWebFieldValue(raw.opt("value"), nestedKeys) }
                    .ifBlank { extractWebFieldValue(raw.opt("label"), nestedKeys) }
            }
            else -> ""
        }
    }

    private fun extractWebFieldFromObject(obj: JSONObject, keys: List<String>, checkVariants: Boolean): String {
        // 1. Direct top-level keys
        val direct = keys.asSequence()
            .map { extractWebFieldValue(obj.opt(it), keys) }
            .firstOrNull { it.isNotBlank() }
        if (!direct.isNullOrBlank()) return direct

        // 2. Nested JSON objects (or JSON-stringified objects) like metadata / attributes / specs
        for (containerKey in webNestedSpecKeys) {
            val rawContainer = obj.opt(containerKey) ?: continue
            val nestedObj = when (rawContainer) {
                is JSONObject -> rawContainer
                is String -> {
                    val t = rawContainer.trim()
                    if (t.startsWith("{") && t.endsWith("}")) runCatching { JSONObject(t) }.getOrNull() else null
                }
                else -> null
            } ?: continue
            val found = keys.asSequence()
                .map { extractWebFieldValue(nestedObj.opt(it), keys) }
                .firstOrNull { it.isNotBlank() }
            if (!found.isNullOrBlank()) return found
        }

        // 3. Variants array (e.g. [{color: "Black", ram: "6GB", rom: "128GB"}, ...])
        if (checkVariants) {
            val variantsRaw = obj.opt("variants")
            val variantsArr = when (variantsRaw) {
                is JSONArray -> variantsRaw
                is String -> {
                    val t = variantsRaw.trim()
                    if (t.startsWith("[") && t.endsWith("]")) runCatching { JSONArray(t) }.getOrNull() else null
                }
                else -> null
            }
            if (variantsArr != null) {
                val vals = buildList {
                    for (i in 0 until variantsArr.length()) {
                        val item = variantsArr.optJSONObject(i) ?: continue
                        val v = keys.asSequence()
                            .map { extractWebFieldValue(item.opt(it), keys) }
                            .firstOrNull { it.isNotBlank() }
                        if (!v.isNullOrBlank()) add(v)
                    }
                }.distinctBy { it.lowercase() }
                if (vals.isNotEmpty()) return vals.joinToString(", ")
            }
        }
        return ""
    }

    private fun descHasNonEmptyKey(desc: String, keyRegex: String): Boolean {
        val m = Regex("(?:^|[|\\n•;])\\s*(?:$keyRegex)\\s*[:=]\\s*([^|\\n•;]+)", RegexOption.IGNORE_CASE).find(desc)
        return m != null && m.groupValues[1].trim().isNotBlank()
    }

    private fun normalizeWebProductColor(obj: JSONObject, targetTextKey: String = "description") {
        val partsToAppend = mutableListOf<String>()
        val currentDesc = obj.optString(targetTextKey).trim()
        val extractedColorStock = linkedMapOf<String, Int>()
        extractedColorStock.putAll(extractWebColorStockFromObject(obj))
        // Also extract color stock if description/note itself is a raw JSON object string
        if (currentDesc.startsWith("{") && currentDesc.endsWith("}")) {
            runCatching { JSONObject(currentDesc) }.getOrNull()?.let { descJson ->
                extractedColorStock.putAll(extractWebColorStockFromObject(descJson))
            }
        }

        if (!descHasNonEmptyKey(currentDesc, "color|colors|colour|colours|product_color|variant_color|কালার|রঙ|রং")) {
            val color = extractWebFieldFromObject(obj, webColorFieldKeys, checkVariants = true)
                .ifBlank { extractedColorStock.keys.joinToString(", ") }
            if (color.isNotBlank()) partsToAppend.add("Color: $color")
        }
        if (!descHasNonEmptyKey(currentDesc, "colorstock|color_stock|colour_stock|color stock|colour stock|color_quantities|stock_by_color|color_breakdown|color_wise_stock|color_qty|stock_map|stock_breakdown|color_stock_json|color_info|stock_details|color_variants|variant_stock|variant_quantities|color_counts")) {
            if (extractedColorStock.isNotEmpty()) {
                val encoded = com.example.core.util.ProductSpecUtils.encodeColorStock(extractedColorStock)
                if (encoded.isNotBlank()) partsToAppend.add("ColorStock: $encoded")
            }
        }
        if (!descHasNonEmptyKey(currentDesc, "ram|র‍্যাম|র্যাম")) {
            val ram = extractWebFieldFromObject(obj, webRamFieldKeys, checkVariants = true)
            if (ram.isNotBlank()) partsToAppend.add("RAM: $ram")
        }
        if (!descHasNonEmptyKey(currentDesc, "rom|storage|internal_storage|রম|স্টোরেজ")) {
            val rom = extractWebFieldFromObject(obj, webRomFieldKeys, checkVariants = true)
            if (rom.isNotBlank()) partsToAppend.add("ROM: $rom")
        }
        if (!descHasNonEmptyKey(currentDesc, "brand|company|ব্র্যান্ড|কোম্পানি")) {
            val brand = extractWebFieldFromObject(obj, webBrandFieldKeys, checkVariants = false)
            if (brand.isNotBlank()) partsToAppend.add("Brand: $brand")
        }
        if (!descHasNonEmptyKey(currentDesc, "model|মডেল")) {
            val model = extractWebFieldFromObject(obj, webModelFieldKeys, checkVariants = false)
            if (model.isNotBlank()) partsToAppend.add("Model: $model")
        }

        if (partsToAppend.isNotEmpty()) {
            val suffix = partsToAppend.joinToString(" | ")
            val nextDesc = if (currentDesc.isBlank()) suffix else "$currentDesc | $suffix"
            obj.put(targetTextKey, nextDesc)
        }
    }

    private fun enrichWebItemProductName(item: JSONObject) {
        val rawName = item.optString("product_name").trim()
            .ifBlank { item.optString("name").trim() }
            .ifBlank { item.optString("title").trim() }
            .ifBlank { item.optString("product_title").trim() }
            .ifBlank { item.optString("item_name").trim() }
        if (rawName.isBlank()) return

        val extractedColorStock = linkedMapOf<String, Int>()
        extractedColorStock.putAll(extractWebColorStockFromObject(item))

        val descText = item.optString("description").trim()
        val noteText = item.optString("note").trim()
        val variantText = item.optString("variant").trim()
        listOf(descText, noteText, variantText).forEach { txt ->
            if (txt.isNotBlank() && !txt.equals("null", true)) {
                val parsed = com.example.core.util.ProductSpecUtils.parseSpec(txt)
                if (parsed.colorStock.isNotEmpty()) {
                    extractedColorStock.putAll(parsed.colorStock)
                }
            }
        }

        val parsedInline = com.example.core.util.ProductSpecUtils.parseSpec(
            listOf(rawName, descText, noteText, variantText).filter { it.isNotBlank() && !it.equals("null", true) }.joinToString(" | ")
        )
        val color = extractWebFieldFromObject(item, webColorFieldKeys, checkVariants = true)
            .ifBlank { extractedColorStock.keys.joinToString(", ") }
            .ifBlank { parsedInline.color }
        val ram = extractWebFieldFromObject(item, webRamFieldKeys, checkVariants = true)
            .ifBlank { parsedInline.ram }
        val rom = extractWebFieldFromObject(item, webRomFieldKeys, checkVariants = true)
            .ifBlank { parsedInline.rom }
        val imei = extractWebFieldFromObject(item, webImeiFieldKeys, checkVariants = true)
            .ifBlank { parsedInline.imei }

        var enrichedName = com.example.core.util.ProductSpecUtils.formatLineNameWithSpecs(
            baseName = rawName,
            color = color,
            ram = ram,
            rom = rom,
            includeRamRom = true,
            imei = imei
        )
        if (extractedColorStock.isNotEmpty() && !enrichedName.contains("ColorStock:", ignoreCase = true)) {
            val encoded = com.example.core.util.ProductSpecUtils.encodeColorStock(extractedColorStock)
            if (encoded.isNotBlank()) {
                enrichedName = "$enrichedName | ColorStock: $encoded"
            }
        }
        item.put("product_name", enrichedName)
    }

    private fun normalizeWebInvoice(obj: JSONObject) {
        val toRemove = mutableListOf<String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            if (value == null || value === JSONObject.NULL) {
                if (key in nonNullInvoiceNumberKeys || key == "items_snapshot") {
                    toRemove += key
                }
            }
        }
        toRemove.forEach { obj.remove(it) }

        val itemsArr = obj.optJSONArray("items_snapshot") ?: return
        for (i in 0 until itemsArr.length()) {
            val item = itemsArr.optJSONObject(i) ?: continue
            val itemRemove = mutableListOf<String>()
            val iKeys = item.keys()
            while (iKeys.hasNext()) {
                val k = iKeys.next()
                val v = item.opt(k)
                if ((v == null || v === JSONObject.NULL) && (k in nonNullInvoiceNumberKeys || k in nonNullStringKeys)) {
                    itemRemove += k
                }
            }
            itemRemove.forEach { item.remove(it) }
            enrichWebItemProductName(item)
        }
    }

    private fun stripNullStringFields(obj: JSONObject, path: String = "") {
        val toRemove = mutableListOf<String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            when {
                value == null || value === JSONObject.NULL -> {
                    if (key in nonNullStringKeys) toRemove += key
                }
                value is JSONObject -> stripNullStringFields(value, path)
                value is JSONArray -> stripNullStringFieldsInArray(value, path)
            }
        }
        toRemove.forEach { obj.remove(it) }
        if (path.contains("/rest/v1/products") || path.contains("/rest/v1/rpc/get_products_secure")) {
            normalizeWebProductColor(obj, "description")
        } else if (path.contains("/rest/v1/stock_movements")) {
            normalizeWebProductColor(obj, "note")
        } else if (path.contains("/rest/v1/invoices") && obj.has("items_snapshot")) {
            normalizeWebInvoice(obj)
        } else if (path.contains("/rest/v1/sale_items")) {
            enrichWebItemProductName(obj)
        }
    }

    private fun stripNullStringFieldsInArray(arr: JSONArray, path: String = "") {
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                is JSONObject -> stripNullStringFields(item, path)
                is JSONArray -> stripNullStringFieldsInArray(item, path)
            }
        }
    }

    private val jsonNullSanitizerInterceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        val path = response.request.url.encodedPath
        val body = response.body
        val mediaType = body?.contentType()
        val isJson = mediaType?.subtype?.contains("json", ignoreCase = true) == true
        if (!response.isSuccessful || !isJson || !path.contains("/rest/v1/") || body == null) {
            return@Interceptor response
        }
        // Let IOException propagate so transientRetryInterceptor can cleanly retry mid-body resets
        val raw = body.string()
        val trimmed = raw.trimStart()
        val sanitized = try {
            when {
                trimmed.startsWith("[") -> JSONArray(raw).also { stripNullStringFieldsInArray(it, path) }.toString()
                trimmed.startsWith("{") -> JSONObject(raw).also { stripNullStringFields(it, path) }.toString()
                else -> raw
            }
        } catch (_: Exception) {
            raw
        }
        response.newBuilder()
            .body(sanitized.toResponseBody(mediaType))
            .build()
    }

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
    }

    // Use HTTP/1.1 to avoid HTTP/2 StreamResetException / broken pipe / ignored Connection: close behind NAT & proxies
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(sharedConnectionPool)
        .dispatcher(sharedDispatcher)
        .retryOnConnectionFailure(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .cache(null)
        .addInterceptor(restRetryInterceptor)
        .addInterceptor(authHeaderInterceptor)
        .addInterceptor(jsonNullSanitizerInterceptor)
        .authenticator(tokenAuthenticator)
        .addInterceptor(loggingInterceptor)
        .build()

    // Dedicated clean HTTP/1.1 client for login, signup, and token refresh with zero stale socket reuse
    private val anonAuthClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(authConnectionPool)
        .dispatcher(authDispatcher)
        .retryOnConnectionFailure(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .cache(null)
        .addInterceptor(authRetryInterceptor)
        .addInterceptor { chain ->
            val builder = chain.request().newBuilder()
                .header("apikey", SupabaseConfig.anonKey)
                .header("Content-Type", "application/json")
                .header("Connection", "close")
            if (SupabaseConfig.anonKey.isNotBlank()) {
                builder.header("Authorization", "Bearer ${SupabaseConfig.anonKey}")
            }
            chain.proceed(builder.build())
        }
        .addInterceptor(loggingInterceptor)
        .build()

    private val primaryRetrofit: Retrofit by lazy { buildRetrofit(okHttpClient) }
    private val anonRetrofit: Retrofit by lazy { buildRetrofit(anonAuthClient) }

    private fun buildRetrofit(client: OkHttpClient = okHttpClient): Retrofit {
        val baseUrl = if (SupabaseConfig.url.startsWith("https://")) {
            "${SupabaseConfig.url}/"
        } else {
            "https://unconfigured.supabase.co/"
        }
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
    }

    val authApi: SupabaseAuthApi by lazy { primaryRetrofit.create(SupabaseAuthApi::class.java) }

    val anonAuthApi: SupabaseAuthApi by lazy { anonRetrofit.create(SupabaseAuthApi::class.java) }

    val restApi: SupabaseRestApi by lazy { primaryRetrofit.create(SupabaseRestApi::class.java) }

    fun publicStorageUrl(bucket: String, path: String): String {
        return "${SupabaseConfig.url}/storage/v1/object/public/$bucket/$path"
    }
}


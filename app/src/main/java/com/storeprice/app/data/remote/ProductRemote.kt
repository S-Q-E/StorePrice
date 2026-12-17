package com.storeprice.app.data.remote

import android.util.Log
import com.storeprice.app.core.SearchText
import com.storeprice.app.data.local.ProductEntity
import com.storeprice.app.domain.csv.CatalogCsvRow
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A product row as stored on the Supabase server. */
internal data class RemoteProduct(
    val id: String,
    val barcode: String?,
    val name: String,
    val priceKzt: Long,
    val isDeleted: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long,
) {
    fun toEntity(): ProductEntity {
        val displayName = SearchText.normalizeDisplay(name)
        val normalizedBarcode = barcode?.trim()?.takeIf { it.isNotEmpty() }
        return ProductEntity(
            id = id,
            barcode = normalizedBarcode,
            barcodeNormalized = normalizedBarcode?.lowercase(Locale.ROOT),
            name = displayName,
            nameNormalized = SearchText.normalize(displayName),
            priceKzt = priceKzt,
            isDeleted = isDeleted,
            createdAt = createdAt,
            updatedAt = updatedAt,
            version = version,
        )
    }
}

/** Errors that the repository can map to UI-friendly save results. */
internal sealed class ProductRemoteException(message: String) : Exception(message) {
    data object DuplicateBarcode : ProductRemoteException("Barcode is already used")
    data object VersionConflict : ProductRemoteException("Product version conflict")
    data object NotFound : ProductRemoteException("Product not found")
    data object Forbidden : ProductRemoteException("Action is not allowed")
    data object Unauthorized : ProductRemoteException("Session is not authorized")
    data object NetworkUnavailable : ProductRemoteException("Server is unreachable")
    data object ServerError : ProductRemoteException("Server error")
}

/** Network operations used by the catalog repository. */
internal interface ProductRemote {
    suspend fun fetchAll(): List<RemoteProduct>

    /**
     * Fetches rows whose server `updated_at` is at or after [cursorMillis].
     *
     * The inclusive boundary is intentional: local cursors keep milliseconds,
     * while PostgreSQL timestamps may contain microseconds. Re-reading a row at
     * the boundary is cheaper than risking a missed update.
     */
    suspend fun fetchSince(cursorMillis: Long): List<RemoteProduct>

    /**
     * Creates a product. [clientId] is an optional idempotency key used when a
     * pre-Supabase local row is uploaded: retrying with the same id returns the
     * already-created row instead of creating a duplicate.
     */
    suspend fun create(
        name: String,
        priceKzt: Long,
        barcode: String?,
        clientId: String? = null,
    ): RemoteProduct

    suspend fun update(
        id: String,
        expectedVersion: Long,
        name: String,
        priceKzt: Long,
        barcode: String?,
    ): RemoteProduct

    suspend fun softDelete(
        id: String,
        expectedVersion: Long,
    ): RemoteProduct

    /** Атомарно создаёт товары из CSV; возвращает количество созданных строк. */
    suspend fun importProducts(rows: List<CatalogCsvRow>): Int
}

/**
 * Supabase/PostgREST implementation.
 *
 * Reads are paged so an initial catalog above the PostgREST row limit is loaded
 * completely. Writes go through the server RPCs, which enforce roles, version
 * checks, price history and audit logging.
 */
internal class SupabaseProductRemote(
    private val supabase: SupabaseClient,
    private val deviceIdProvider: () -> String? = { null },
) : ProductRemote {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    override suspend fun fetchAll(): List<RemoteProduct> = execute {
        fetchPages(cursorMillis = null)
    }

    override suspend fun fetchSince(cursorMillis: Long): List<RemoteProduct> = execute {
        fetchPages(cursorMillis)
    }

    /**
     * Loads rows with keyset pagination (`id > lastId`) instead of offsets, so a
     * concurrent insert cannot shift a page boundary and hide a row.
     */
    private suspend fun fetchPages(cursorMillis: Long?): List<RemoteProduct> {
        val result = mutableListOf<RemoteProduct>()
        var afterId: String? = null
        while (true) {
            val page = supabase.postgrest
                .from(TABLE_PRODUCTS)
                .select(Columns.ALL) {
                    order("id", Order.ASCENDING)
                    limit(PAGE_SIZE)
                    if (cursorMillis != null) {
                        filter {
                            gte("updated_at", Instant.ofEpochMilli(cursorMillis).toString())
                        }
                    }
                    afterId?.let { lastId ->
                        filter { gt("id", lastId) }
                    }
                }
                .let { decodeList(it) }

            if (page.isEmpty()) break
            result += page.map { it.toDomain() }
            afterId = page.last().id
        }
        return result
    }

    override suspend fun create(
        name: String,
        priceKzt: Long,
        barcode: String?,
        clientId: String?,
    ): RemoteProduct = execute {
        val result = try {
            callCreate(name, priceKzt, barcode, clientId)
        } catch (error: RestException) {
            // A project that has not applied 003 still exposes the old
            // four-argument function. The first call cannot have written
            // anything in that case, so retrying without the key is safe.
            if (clientId != null && error.isMissingCreateOverload()) {
                Log.w(
                    TAG,
                    "create_product(p_id) is unavailable; retrying without the idempotency key",
                )
                callCreate(name, priceKzt, barcode, clientId = null)
            } else {
                throw error
            }
        }
        decodeSingle(result).toDomain()
    }

    private suspend fun callCreate(
        name: String,
        priceKzt: Long,
        barcode: String?,
        clientId: String?,
    ): PostgrestResult = supabase.postgrest.rpc(
        function = RPC_CREATE_PRODUCT,
        parameters = buildJsonObject {
            put("p_name", name)
            put("p_price_kzt", priceKzt)
            put("p_barcode", if (barcode != null) JsonPrimitive(barcode) else JsonNull)
            deviceIdProvider()?.takeIf { it.isNotBlank() }?.let { put("p_device_id", it) }
            if (clientId != null) {
                put("p_id", clientId)
            }
        },
    )

    override suspend fun update(
        id: String,
        expectedVersion: Long,
        name: String,
        priceKzt: Long,
        barcode: String?,
    ): RemoteProduct = execute {
        val result = supabase.postgrest.rpc(
            function = RPC_UPDATE_PRODUCT,
            parameters = buildJsonObject {
                put("p_id", id)
                put("p_expected_version", expectedVersion)
                put("p_name", name)
                put("p_price_kzt", priceKzt)
                put("p_barcode", if (barcode != null) JsonPrimitive(barcode) else JsonNull)
                deviceIdProvider()?.takeIf { it.isNotBlank() }?.let { put("p_device_id", it) }
            },
        )
        decodeSingle(result).toDomain()
    }

    override suspend fun softDelete(
        id: String,
        expectedVersion: Long,
    ): RemoteProduct = execute {
        val result = supabase.postgrest.rpc(
            function = RPC_SOFT_DELETE_PRODUCT,
            parameters = buildJsonObject {
                put("p_id", id)
                put("p_expected_version", expectedVersion)
                deviceIdProvider()?.takeIf { it.isNotBlank() }?.let { put("p_device_id", it) }
            },
        )
        decodeSingle(result).toDomain()
    }

    override suspend fun importProducts(rows: List<CatalogCsvRow>): Int = execute {
        val result = supabase.postgrest.rpc(
            function = RPC_IMPORT_PRODUCTS,
            parameters = buildJsonObject {
                put(
                    "p_rows",
                    buildJsonArray {
                        rows.forEach { row ->
                            add(
                                buildJsonObject {
                                    put("name", row.name)
                                    put("price_kzt", row.priceKzt)
                                    put(
                                        "barcode",
                                        row.barcode?.let(::JsonPrimitive) ?: JsonNull,
                                    )
                                },
                            )
                        }
                    },
                )
                deviceIdProvider()?.takeIf { it.isNotBlank() }?.let { put("p_device_id", it) }
            },
        )
        val element = json.parseToJsonElement(result.data)
        when (element) {
            is JsonPrimitive -> element.int
            is JsonArray -> element.firstOrNull()?.jsonPrimitive?.int
                ?: error("Unexpected import response")
            else -> error("Unexpected import response")
        }
    }

    private fun decodeList(result: PostgrestResult): List<SupabaseProductRow> =
        json.decodeFromString(result.data)

    private fun decodeSingle(result: PostgrestResult): SupabaseProductRow {
        val element = json.parseToJsonElement(result.data)
        val objectElement = when (element) {
            is JsonObject -> element
            is JsonArray -> element.firstOrNull() as? JsonObject
            else -> null
        } ?: error("Unexpected RPC response")
        return json.decodeFromJsonElement(SupabaseProductRow.serializer(), objectElement)
    }

    private suspend fun <T> execute(block: suspend () -> T): T {
        return try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: RestException) {
            throw error.toRemoteException()
        } catch (error: HttpRequestTimeoutException) {
            Log.w(TAG, "Supabase product request timed out", error)
            throw ProductRemoteException.NetworkUnavailable
        } catch (error: HttpRequestException) {
            Log.w(TAG, "Supabase product request failed", error)
            throw ProductRemoteException.NetworkUnavailable
        } catch (error: ProductRemoteException) {
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "Unexpected Supabase product error", error)
            throw ProductRemoteException.ServerError
        }
    }

    private fun RestException.toRemoteException(): ProductRemoteException =
        toProductRemoteException()

    private fun RestException.isMissingCreateOverload(): Boolean {
        val text = listOfNotNull(error, description).joinToString(" ").lowercase(Locale.ROOT)
        return statusCode == 404 &&
            text.contains("function") &&
            text.contains(RPC_CREATE_PRODUCT)
    }

    @Serializable
    private data class SupabaseProductRow(
        val id: String,
        val barcode: String? = null,
        val name: String,
        @SerialName("price_kzt") val priceKzt: Long,
        @SerialName("is_deleted") val isDeleted: Boolean,
        @SerialName("created_at") val createdAt: String,
        @SerialName("updated_at") val updatedAt: String,
        val version: Int,
    ) {
        fun toDomain(): RemoteProduct = RemoteProduct(
            id = id,
            barcode = barcode,
            name = name,
            priceKzt = priceKzt,
            isDeleted = isDeleted,
            createdAt = parseTimestamp(createdAt),
            updatedAt = parseTimestamp(updatedAt),
            version = version.toLong(),
        )

        private fun parseTimestamp(value: String): Long =
            OffsetDateTime.parse(value).toInstant().toEpochMilli()
    }

    private companion object {
        const val TAG = "ProductRemote"
        const val TABLE_PRODUCTS = "products"
        const val RPC_CREATE_PRODUCT = "create_product"
        const val RPC_UPDATE_PRODUCT = "update_product"
        const val RPC_SOFT_DELETE_PRODUCT = "soft_delete_product"
        const val RPC_IMPORT_PRODUCTS = "import_products"
        const val PAGE_SIZE = 1_000L
    }
}

/**
 * Maps PostgREST errors to the repository contract.
 *
 * supabase-kt 3.0.0 exposes the server message in [RestException.error] but
 * drops the SQLSTATE `code` from the response, so classification uses the
 * message, details, and HTTP status together.
 */
internal fun RestException.toProductRemoteException(): ProductRemoteException {
    val text = listOfNotNull(error, description).joinToString(" ").lowercase(Locale.ROOT)
    return when {
        statusCode == 401 -> ProductRemoteException.Unauthorized
        statusCode == 403 -> ProductRemoteException.Forbidden

        text.contains("только администратор") -> ProductRemoteException.Forbidden

        text.contains("штрихкод уже используется") ||
            text.contains("уже используется активным товаром") ||
            text.contains("duplicate key value") ||
            text.contains("дублирующее значение") ||
            text.contains("already exists") ||
            text.contains("уже существует") ->
            ProductRemoteException.DuplicateBarcode

        text.contains("конфликт версий") ||
            text.contains("serialization failure") ||
            text.contains("could not serialize") ->
            ProductRemoteException.VersionConflict

        text.contains("товар не найден") ||
            text.contains("no rows") ||
            statusCode == 404 ->
            ProductRemoteException.NotFound

        else -> ProductRemoteException.ServerError
    }
}

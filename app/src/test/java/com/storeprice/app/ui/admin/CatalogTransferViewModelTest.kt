package com.storeprice.app.ui.admin

import com.storeprice.app.data.repository.ImportProductsResult
import com.storeprice.app.data.repository.ProductRepository
import com.storeprice.app.data.repository.SaveProductResult
import com.storeprice.app.domain.csv.CatalogCsvRow
import com.storeprice.app.domain.model.Product
import com.storeprice.app.testutil.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CatalogTransferViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `export builds csv from local catalog`() = runTest {
        val repository = FakeTransferProductRepository(
            listOf(product(name = "Молоко", barcode = "00123", price = 1_250)),
        )
        val viewModel = CatalogTransferViewModel(repository)

        val csv = viewModel.buildExportCsv()

        assertEquals(
            "\uFEFFname,barcode,price_kzt\r\nМолоко,00123,1250\r\n",
            csv,
        )
    }

    @Test
    fun `preview reports existing duplicate and blocks apply`() = runTest {
        val repository = FakeTransferProductRepository(
            listOf(product(name = "Молоко", barcode = "00123", price = 1_250)),
        )
        val viewModel = CatalogTransferViewModel(repository)

        viewModel.previewImport(
            "name,barcode,price_kzt\nКефир,00123,450\n",
            "catalog.csv",
        )

        val state = viewModel.uiState.value
        assertFalse(state.preview!!.canApply)
        assertTrue(state.preview!!.errors.single().message.contains("уже используется"))
        viewModel.applyImport()
        assertNull(repository.importedRows)
    }

    @Test
    fun `valid preview applies import and shows success`() = runTest {
        val repository = FakeTransferProductRepository(emptyList())
        repository.importResult = ImportProductsResult.Success(2)
        val viewModel = CatalogTransferViewModel(repository)

        viewModel.previewImport(
            "name,barcode,price_kzt\nКефир,00123,450\nСоль,,80\n",
            "catalog.csv",
        )
        assertTrue(viewModel.uiState.value.preview!!.canApply)
        viewModel.applyImport()

        val state = viewModel.uiState.value
        assertEquals(
            listOf(
                CatalogCsvRow("Кефир", "00123", 450),
                CatalogCsvRow("Соль", null, 80),
            ),
            repository.importedRows,
        )
        assertEquals(CatalogTransferMessage.IMPORT_SUCCESS, state.message)
        assertEquals(2, state.importedCount)
        assertNull(state.preview)
        assertFalse(state.isImporting)
    }

    @Test
    fun `import errors are mapped to ui messages`() = runTest {
        val cases = mapOf(
            ImportProductsResult.DuplicateBarcode to CatalogTransferMessage.IMPORT_DUPLICATE,
            ImportProductsResult.Forbidden to CatalogTransferMessage.IMPORT_FORBIDDEN,
            ImportProductsResult.NetworkUnavailable to CatalogTransferMessage.IMPORT_OFFLINE,
            ImportProductsResult.ServerError to CatalogTransferMessage.IMPORT_FAILED,
            ImportProductsResult.NotConfigured to CatalogTransferMessage.IMPORT_FAILED,
        )
        cases.forEach { (result, message) ->
            val repository = FakeTransferProductRepository(emptyList())
            repository.importResult = result
            val viewModel = CatalogTransferViewModel(repository)
            viewModel.previewImport("name,price_kzt\nСоль,80\n", "catalog.csv")
            viewModel.applyImport()
            assertEquals(message, viewModel.uiState.value.message)
        }
    }

    @Test
    fun `file read and export failures are surfaced`() = runTest {
        val viewModel = CatalogTransferViewModel(FakeTransferProductRepository(emptyList()))

        viewModel.onFileReadFailed()
        assertEquals(CatalogTransferMessage.FILE_READ_FAILED, viewModel.uiState.value.message)

        viewModel.onExportResult(false)
        assertEquals(CatalogTransferMessage.EXPORT_FAILED, viewModel.uiState.value.message)

        viewModel.onExportResult(true)
        assertEquals(CatalogTransferMessage.EXPORT_SAVED, viewModel.uiState.value.message)
    }

    private fun product(name: String, barcode: String?, price: Long) = Product(
        id = "id-$name",
        barcode = barcode,
        name = name,
        priceKzt = price,
        createdAt = 1,
        updatedAt = 1,
        version = 1,
    )

    private class FakeTransferProductRepository(
        private val products: List<Product>,
    ) : ProductRepository {
        var importedRows: List<CatalogCsvRow>? = null
        var importResult: ImportProductsResult = ImportProductsResult.Success(0)

        override fun observeProducts(query: String): Flow<List<Product>> = flowOf(products)
        override fun observeProduct(id: String): Flow<Product?> = flowOf(products.firstOrNull { it.id == id })
        override suspend fun findActiveByBarcode(barcode: String): Product? =
            products.firstOrNull { it.barcode == barcode }

        override suspend fun save(
            id: String?,
            name: String,
            priceKzt: Long,
            barcode: String?,
        ): SaveProductResult = error("Not used in this test")

        override suspend fun delete(id: String): Boolean = error("Not used in this test")

        override suspend fun importProducts(rows: List<CatalogCsvRow>): ImportProductsResult {
            importedRows = rows
            return importResult
        }
    }
}

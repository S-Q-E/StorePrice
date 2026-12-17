package com.storeprice.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.storeprice.app.data.repository.ImportProductsResult
import com.storeprice.app.data.repository.ProductRepository
import com.storeprice.app.domain.csv.CatalogCsv
import com.storeprice.app.domain.csv.CatalogCsvPreview
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Сообщения экрана импорта/экспорта, локализуемые в UI. */
enum class CatalogTransferMessage {
    EXPORT_SAVED,
    EXPORT_FAILED,
    FILE_READ_FAILED,
    IMPORT_SUCCESS,
    IMPORT_DUPLICATE,
    IMPORT_FORBIDDEN,
    IMPORT_OFFLINE,
    IMPORT_FAILED,
}

data class CatalogTransferUiState(
    val isReadingFile: Boolean = false,
    val sourceFileName: String? = null,
    val preview: CatalogCsvPreview? = null,
    val isImporting: Boolean = false,
    val importedCount: Int? = null,
    val message: CatalogTransferMessage? = null,
)

/**
 * Логика экрана импорта и экспорта CSV.
 *
 * Предварительная проверка выполняется по локальному каталогу Room, а
 * применение — атомарным серверным RPC, который повторно проверяет права и
 * штрихкоды. После успешного импорта репозиторий сам синхронизирует Room.
 */
class CatalogTransferViewModel(
    private val repository: ProductRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CatalogTransferUiState())
    val uiState: StateFlow<CatalogTransferUiState> = _uiState.asStateFlow()

    /** Формирует CSV активного каталога из Room (работает и без сети). */
    suspend fun buildExportCsv(): String {
        val products = repository.observeProducts("").first()
        return CatalogCsv.encode(products)
    }

    fun onExportResult(success: Boolean) {
        _uiState.update {
            it.copy(
                message = if (success) {
                    CatalogTransferMessage.EXPORT_SAVED
                } else {
                    CatalogTransferMessage.EXPORT_FAILED
                },
            )
        }
    }

    fun onFileReadFailed() {
        _uiState.update { it.copy(message = CatalogTransferMessage.FILE_READ_FAILED) }
    }

    fun previewImport(text: String, fileName: String?) {
        if (_uiState.value.isReadingFile || _uiState.value.isImporting) return
        _uiState.update {
            it.copy(
                isReadingFile = true,
                sourceFileName = fileName,
                preview = null,
                importedCount = null,
                message = null,
            )
        }
        viewModelScope.launch {
            try {
                val existingBarcodes = repository.observeProducts("").first()
                    .mapNotNull { product ->
                        product.barcode?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                    }
                    .toSet()
                val preview = CatalogCsv.preview(text, existingBarcodes)
                _uiState.update { it.copy(isReadingFile = false, preview = preview) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        isReadingFile = false,
                        message = CatalogTransferMessage.FILE_READ_FAILED,
                    )
                }
            }
        }
    }

    fun applyImport() {
        val state = _uiState.value
        val preview = state.preview ?: return
        if (!preview.canApply || state.isImporting) return
        _uiState.update { it.copy(isImporting = true, message = null) }
        viewModelScope.launch {
            when (val result = repository.importProducts(preview.rows)) {
                is ImportProductsResult.Success -> _uiState.update {
                    it.copy(
                        isImporting = false,
                        preview = null,
                        sourceFileName = null,
                        importedCount = result.imported,
                        message = CatalogTransferMessage.IMPORT_SUCCESS,
                    )
                }

                ImportProductsResult.DuplicateBarcode -> _uiState.update {
                    it.copy(
                        isImporting = false,
                        message = CatalogTransferMessage.IMPORT_DUPLICATE,
                    )
                }

                ImportProductsResult.Forbidden -> _uiState.update {
                    it.copy(
                        isImporting = false,
                        message = CatalogTransferMessage.IMPORT_FORBIDDEN,
                    )
                }

                ImportProductsResult.NetworkUnavailable -> _uiState.update {
                    it.copy(
                        isImporting = false,
                        message = CatalogTransferMessage.IMPORT_OFFLINE,
                    )
                }

                ImportProductsResult.NotConfigured,
                ImportProductsResult.ServerError,
                -> _uiState.update {
                    it.copy(
                        isImporting = false,
                        message = CatalogTransferMessage.IMPORT_FAILED,
                    )
                }
            }
        }
    }

    companion object {
        fun factory(repository: ProductRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { CatalogTransferViewModel(repository) }
        }
    }
}

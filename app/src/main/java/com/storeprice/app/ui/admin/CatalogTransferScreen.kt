package com.storeprice.app.ui.admin

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.storeprice.app.R
import com.storeprice.app.ui.rememberProductRepository
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_IMPORT_FILE_BYTES = 5 * 1024 * 1024
private const val MAX_VISIBLE_ERRORS = 100

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogTransferScreen(
    isOnline: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CatalogTransferViewModel = viewModel(
        factory = CatalogTransferViewModel.factory(rememberProductRepository()),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingExportCsv by remember { mutableStateOf<String?>(null) }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val csv = pendingExportCsv
        pendingExportCsv = null
        if (uri == null || csv == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                writeTextToUri(context, uri, csv)
            }
            viewModel.onExportResult(saved)
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                readTextFromUri(context, uri)
            }
            if (text == null) {
                viewModel.onFileReadFailed()
            } else {
                val name = withContext(Dispatchers.IO) {
                    queryDisplayName(context, uri)
                }
                viewModel.previewImport(text, name)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transfer_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!isOnline) {
                NoticeBanner(
                    text = stringResource(R.string.transfer_offline_banner),
                    isError = true,
                )
            }

            TransferMessageBanner(
                uiState = uiState,
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.transfer_export_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.transfer_export_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val csv = viewModel.buildExportCsv()
                                pendingExportCsv = csv
                                createDocumentLauncher.launch(defaultExportFileName())
                            }
                        },
                        enabled = !uiState.isImporting,
                    ) {
                        Text(stringResource(R.string.transfer_export_button))
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.transfer_import_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.transfer_import_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            openDocumentLauncher.launch(CSV_MIME_TYPES)
                        },
                        enabled = !uiState.isReadingFile && !uiState.isImporting,
                    ) {
                        Text(stringResource(R.string.transfer_import_choose))
                    }

                    if (uiState.isReadingFile) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(
                                text = stringResource(R.string.transfer_import_reading),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    val preview = uiState.preview
                    if (preview != null) {
                        Text(
                            text = stringResource(R.string.transfer_preview_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        uiState.sourceFileName?.let { fileName ->
                            Text(
                                text = stringResource(R.string.transfer_preview_source, fileName),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.transfer_preview_summary,
                                preview.totalRows,
                                preview.rows.size,
                                preview.errors.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        if (preview.errors.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.transfer_preview_errors_title),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            preview.errors.take(MAX_VISIBLE_ERRORS).forEach { error ->
                                Text(
                                    text = stringResource(
                                        R.string.transfer_error_line,
                                        error.line,
                                        error.message,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (preview.errors.size > MAX_VISIBLE_ERRORS) {
                                Text(
                                    text = stringResource(
                                        R.string.transfer_preview_errors_more,
                                        preview.errors.size - MAX_VISIBLE_ERRORS,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        } else if (preview.canApply) {
                            Text(
                                text = stringResource(R.string.transfer_preview_no_errors),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (preview.canApply) {
                            Button(
                                onClick = viewModel::applyImport,
                                enabled = isOnline && !uiState.isImporting,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (uiState.isImporting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.size(8.dp))
                                    Text(stringResource(R.string.transfer_import_applying))
                                } else {
                                    Text(
                                        stringResource(
                                            R.string.transfer_import_apply,
                                            preview.rows.size,
                                        ),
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

@Composable
private fun TransferMessageBanner(uiState: CatalogTransferUiState) {
    val message = uiState.message ?: return
    val text = when (message) {
        CatalogTransferMessage.EXPORT_SAVED -> stringResource(R.string.transfer_export_saved)
        CatalogTransferMessage.EXPORT_FAILED -> stringResource(R.string.transfer_export_failed)
        CatalogTransferMessage.FILE_READ_FAILED -> stringResource(R.string.transfer_file_read_failed)
        CatalogTransferMessage.IMPORT_SUCCESS -> stringResource(
            R.string.transfer_import_success,
            uiState.importedCount ?: 0,
        )

        CatalogTransferMessage.IMPORT_DUPLICATE -> stringResource(R.string.transfer_import_duplicate)
        CatalogTransferMessage.IMPORT_FORBIDDEN -> stringResource(R.string.transfer_import_forbidden)
        CatalogTransferMessage.IMPORT_OFFLINE -> stringResource(R.string.transfer_import_offline)
        CatalogTransferMessage.IMPORT_FAILED -> stringResource(R.string.transfer_import_failed)
    }
    val isSuccess = message == CatalogTransferMessage.EXPORT_SAVED ||
        message == CatalogTransferMessage.IMPORT_SUCCESS
    NoticeBanner(text = text, isError = !isSuccess)
}

@Composable
private fun NoticeBanner(text: String, isError: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private val CSV_MIME_TYPES = arrayOf(
    "text/csv",
    "text/comma-separated-values",
    "text/plain",
    "application/csv",
    "application/vnd.ms-excel",
    "application/octet-stream",
)

private fun defaultExportFileName(): String {
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm"))
    return "storeprice-catalog-$stamp.csv"
}

private fun readTextFromUri(context: Context, uri: Uri): String? = try {
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_IMPORT_FILE_BYTES) return null
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    } ?: return null
    String(bytes, Charsets.UTF_8)
} catch (_: Exception) {
    null
}

private fun writeTextToUri(context: Context, uri: Uri, text: String): Boolean = try {
    context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
        output.write(text.toByteArray(Charsets.UTF_8))
        output.flush()
    } != null
} catch (_: Exception) {
    false
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val value = cursor.getString(index)
                    if (!value.isNullOrBlank()) return value
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

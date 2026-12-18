package com.japt.pocket.v2.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.LoadingStateCard
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.library.LibBookDetail
import com.japt.pocket.v2.data.library.LibClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface BookDetailState {
    data object Loading : BookDetailState
    data class Ready(val detail: LibBookDetail) : BookDetailState
    data class Error(val message: String) : BookDetailState
}

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val libClient: LibClient,
) : ViewModel() {

    private val _state = MutableStateFlow<BookDetailState>(BookDetailState.Loading)
    val state: StateFlow<BookDetailState> = _state.asStateFlow()

    fun load(recno: String) {
        viewModelScope.launch {
            _state.value = BookDetailState.Loading
            try {
                _state.value = BookDetailState.Ready(libClient.bookDetail(recno))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = BookDetailState.Error(e.toUserMessage())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    recno: String,
    onBack: () -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(recno) { viewModel.load(recno) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("书目详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (val s = state) {
                BookDetailState.Loading -> LoadingStateCard("正在读取书目与实时馆藏…")
                is BookDetailState.Error -> ErrorStateCard(
                    title = "读取失败",
                    message = s.message,
                    primaryLabel = "重试",
                    onPrimary = { viewModel.load(recno) },
                )
                is BookDetailState.Ready -> {
                    val d = s.detail
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text(d.title.ifBlank { "书目 #$recno" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        if (d.author.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(d.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(10.dp))
                        StatusPill(
                            text = d.holdingLine(),
                            containerColor = if (d.availableCount > 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (d.availableCount > 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        listOf(
                            "出版社" to d.publisher,
                            "出版年" to d.pubYear,
                            "ISBN" to d.isbn,
                            "索书号" to d.callNo,
                            "价格" to d.price,
                        ).filter { it.second.isNotBlank() }.forEach { (k, v) ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(v, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (d.summary.isNotBlank()) {
                            HorizontalDivider(Modifier.padding(vertical = 10.dp))
                            Text(d.summary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    if (d.copies.isNotEmpty()) {
                        ExpressiveSectionHeader(title = "馆藏复本（${d.copies.size} 册）")
                        d.copies.forEach { copy ->
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(copy.local.ifBlank { copy.lib }, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            listOf(copy.callNo, copy.barcode).filter { it.isNotBlank() }.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    StatusPill(
                                        text = copy.state.ifBlank { "未知" },
                                        containerColor = if (copy.available) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                                        contentColor = if (copy.available) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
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

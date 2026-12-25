package com.japt.pocket.v2.feature.library

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.LoadingStateCard
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.library.LibBookDetail
import com.japt.pocket.v2.data.library.LibBorrowKind
import com.japt.pocket.v2.data.library.LibBorrowPage
import com.japt.pocket.v2.data.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface BookDetailState {
    data object Loading : BookDetailState
    data class Ready(val detail: LibBookDetail) : BookDetailState
    data class Error(val message: String) : BookDetailState
}

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<BookDetailState>(BookDetailState.Loading)
    val state: StateFlow<BookDetailState> = _state.asStateFlow()

    private val _borrowState = MutableStateFlow<LibraryBorrowUiState>(LibraryBorrowUiState.Closed)
    val borrowState: StateFlow<LibraryBorrowUiState> = _borrowState.asStateFlow()
    private var borrowLoadJob: Job? = null
    private var expressCheckJob: Job? = null
    private var expressAvailability: ExpressAvailability = ExpressAvailability.Checking
    private var loadedRecno: String? = null

    /** 只有切换到另一本书才递增；用于丢弃旧书已经无法取消的写请求回调和迟到页面。 */
    private var bookSession = 0L

    fun load(recno: String) {
        if (loadedRecno != null && loadedRecno != recno) {
            bookSession++
            borrowLoadJob?.cancel()
            borrowLoadJob = null
            expressCheckJob?.cancel()
            expressCheckJob = null
            expressAvailability = ExpressAvailability.Checking
            _borrowState.value = LibraryBorrowUiState.Closed
        }
        loadedRecno = recno
        val session = bookSession
        viewModelScope.launch {
            if (session != bookSession) return@launch
            _state.value = BookDetailState.Loading
            try {
                val detail = libraryRepository.bookDetail(recno)
                if (session == bookSession) _state.value = BookDetailState.Ready(detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session == bookSession) _state.value = BookDetailState.Error(e.toUserMessage())
            }
        }
    }

    fun openBorrow(recno: String) {
        val detail = (state.value as? BookDetailState.Ready)?.detail ?: return
        borrowLoadJob?.cancel()
        expressAvailability = ExpressAvailability.Checking
        _borrowState.value = LibraryBorrowUiState.Menu(detail, expressAvailability)
        checkExpressAvailability(detail)
    }

    /**
     * 借书易的实际可配送范围由账号和复本位置共同决定。打开菜单时只读预检一次，
     * 把官网拒绝原因直接展示在入口上，避免用户点击后才遇到“不可配送”的失败页。
     */
    private fun checkExpressAvailability(detail: LibBookDetail) {
        expressCheckJob?.cancel()
        val session = bookSession
        expressCheckJob = viewModelScope.launch {
            val result = try {
                when (val page = libraryRepository.loadBorrowPage(detail.bookRecno, LibBorrowKind.EXPRESS)) {
                    is LibBorrowPage.ExpressCopies -> ExpressAvailability.Available(page)
                    is LibBorrowPage.Unavailable -> ExpressAvailability.Unavailable(page.message)
                    is LibBorrowPage.Form -> ExpressAvailability.Unknown
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 预检只是增强说明，网络失败时仍保留手动重试入口，不把整个菜单锁死。
                ExpressAvailability.Unknown
            }
            if (session != bookSession) return@launch
            expressAvailability = result
            val current = _borrowState.value
            if (session == bookSession && current is LibraryBorrowUiState.Menu && current.detail.bookRecno == detail.bookRecno) {
                _borrowState.value = current.copy(expressAvailability = result)
            }
        }
    }

    private fun currentBorrowDetail(): LibBookDetail? = when (val current = _borrowState.value) {
        is LibraryBorrowUiState.Menu -> current.detail
        is LibraryBorrowUiState.Loading -> current.detail
        is LibraryBorrowUiState.Ready -> current.detail
        is LibraryBorrowUiState.Unavailable -> current.detail
        is LibraryBorrowUiState.ExpressCopies -> current.detail
        is LibraryBorrowUiState.Submitting -> current.detail
        is LibraryBorrowUiState.ResultState -> current.detail
        is LibraryBorrowUiState.Error -> current.detail
        LibraryBorrowUiState.Closed -> null
    }

    fun chooseBorrow(kind: LibBorrowKind) {
        val detail = currentBorrowDetail() ?: return
        if (_borrowState.value is LibraryBorrowUiState.Submitting) return
        borrowLoadJob?.cancel()
        val session = bookSession
        if (kind == LibBorrowKind.EXPRESS) {
            val prefetched = (expressAvailability as? ExpressAvailability.Available)?.page
            if (prefetched != null && prefetched.copies.isNotEmpty()) {
                _borrowState.value = LibraryBorrowUiState.ExpressCopies(detail, prefetched)
                return
            }
            expressCheckJob?.cancel()
        }
        _borrowState.value = LibraryBorrowUiState.Loading(detail, kind)
        borrowLoadJob = viewModelScope.launch {
            try {
                val page = libraryRepository.loadBorrowPage(detail.bookRecno, kind)
                if (session != bookSession) return@launch
                if (kind == LibBorrowKind.EXPRESS) {
                    expressAvailability = when (page) {
                        is LibBorrowPage.ExpressCopies -> ExpressAvailability.Available(page)
                        is LibBorrowPage.Unavailable -> ExpressAvailability.Unavailable(page.message)
                        is LibBorrowPage.Form -> ExpressAvailability.Unknown
                    }
                }
                _borrowState.value = when (page) {
                    is LibBorrowPage.Form -> LibraryBorrowUiState.Ready(detail, page)
                    is LibBorrowPage.Unavailable -> LibraryBorrowUiState.Unavailable(detail, page.kind, page.message)
                    is LibBorrowPage.ExpressCopies -> LibraryBorrowUiState.ExpressCopies(detail, page)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session != bookSession) return@launch
                _borrowState.value = LibraryBorrowUiState.Error(
                    detail = detail,
                    kind = kind,
                    message = e.toUserMessage(),
                    needsLogin = e is AppError.ReLoginRequired,
                )
            }
        }
    }

    fun chooseExpressCopy(barcode: String) {
        val detail = currentBorrowDetail() ?: return
        if (_borrowState.value is LibraryBorrowUiState.Submitting || _borrowState.value is LibraryBorrowUiState.Loading) return
        borrowLoadJob?.cancel()
        val session = bookSession
        _borrowState.value = LibraryBorrowUiState.Loading(
            detail = detail,
            kind = LibBorrowKind.EXPRESS,
            label = "正在把复本加入借书车…",
        )
        borrowLoadJob = viewModelScope.launch {
            try {
                val page = libraryRepository.prepareExpressTrolley(detail.bookRecno, barcode)
                if (session != bookSession) return@launch
                when (page) {
                    is LibBorrowPage.Form -> _borrowState.value = LibraryBorrowUiState.Ready(detail, page)
                    is LibBorrowPage.Unavailable ->
                        _borrowState.value = LibraryBorrowUiState.Unavailable(detail, LibBorrowKind.EXPRESS, page.message)
                    is LibBorrowPage.ExpressCopies ->
                        _borrowState.value = LibraryBorrowUiState.ExpressCopies(detail, page)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session != bookSession) return@launch
                _borrowState.value = LibraryBorrowUiState.Error(
                    detail = detail,
                    kind = LibBorrowKind.EXPRESS,
                    message = e.toUserMessage(),
                    needsLogin = e is AppError.ReLoginRequired,
                )
            }
        }
    }

    fun editBorrowField(name: String, value: String) {
        _borrowState.update { it.withEditedBorrowField(name, value) }
    }

    fun submitBorrow(form: LibBorrowPage.Form, values: Map<String, String>) {
        val current = _borrowState.value as? LibraryBorrowUiState.Ready ?: return
        // 旧页面的迟到点击不能把另一份表单/另一本书的数据提交出去。
        if (current.form != form) return
        val detail = current.detail
        val session = bookSession
        // ViewModel 中保留的草稿是唯一提交依据；传入快照只兼容旧调用，不能覆盖重建后已恢复的编辑值。
        val draft = form.fields.associate { field ->
            field.name to (current.values[field.name] ?: values[field.name] ?: field.value)
        }
        borrowLoadJob?.cancel()
        _borrowState.value = LibraryBorrowUiState.Submitting(detail, form)
        // 写请求不放进可取消的加载任务：即使页面关闭，也让已经发出的请求把确定结果写回。
        viewModelScope.launch {
            val next = try {
                LibraryBorrowUiState.ResultState(detail, form.kind, libraryRepository.submitBorrowForm(form, draft))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LibraryBorrowUiState.Error(
                    detail = detail,
                    kind = form.kind,
                    message = e.toUserMessage(),
                    needsLogin = e is AppError.ReLoginRequired,
                )
            }
            if (session == bookSession && _borrowState.value is LibraryBorrowUiState.Submitting) {
                _borrowState.value = next
            }
        }
    }

    fun retryBorrow() {
        val current = _borrowState.value
        val kind = (current as? LibraryBorrowUiState.Unavailable)?.kind
            ?: (current as? LibraryBorrowUiState.Error)?.kind
            ?: return
        chooseBorrow(kind)
    }

    fun backToBorrowMenu() {
        if (_borrowState.value is LibraryBorrowUiState.Submitting) return
        val detail = currentBorrowDetail() ?: return
        borrowLoadJob?.cancel()
        _borrowState.value = LibraryBorrowUiState.Menu(detail, expressAvailability)
        if (expressAvailability is ExpressAvailability.Checking) checkExpressAvailability(detail)
    }

    fun closeBorrow() {
        if (_borrowState.value is LibraryBorrowUiState.Submitting) return
        borrowLoadJob?.cancel()
        expressCheckJob?.cancel()
        _borrowState.value = LibraryBorrowUiState.Closed
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    recno: String,
    onBack: () -> Unit,
    onOpenLogin: () -> Unit = {},
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val borrowState by viewModel.borrowState.collectAsStateWithLifecycle()

    LaunchedEffect(recno) { viewModel.load(recno) }

    if (borrowState !is LibraryBorrowUiState.Closed) {
        LibraryBorrowScreen(
            state = borrowState,
            onClose = viewModel::closeBorrow,
            onPickKind = viewModel::chooseBorrow,
            onPickExpressCopy = viewModel::chooseExpressCopy,
            onSubmit = viewModel::submitBorrow,
            onBackToMenu = viewModel::backToBorrowMenu,
            onRetry = viewModel::retryBorrow,
            onEditField = viewModel::editBorrowField,
            onOpenLogin = {
                viewModel.closeBorrow()
                onOpenLogin()
            },
        )
        return
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("书目详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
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
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    v,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (d.summary.isNotBlank()) {
                            HorizontalDivider(Modifier.padding(vertical = 10.dp))
                            Text(d.summary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("借阅服务", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    if (d.availableCount > 0) "在馆可预借或借书易" else "已外借可提交预约",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = { viewModel.openBorrow(recno) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                MorphIcon(AppIcons.EventNote, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("预约 / 借书", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    if (d.copies.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExpressiveSectionHeader(title = "馆藏复本（${d.copies.size} 册）")
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                d.copies.forEachIndexed { idx, copy ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 10.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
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
}

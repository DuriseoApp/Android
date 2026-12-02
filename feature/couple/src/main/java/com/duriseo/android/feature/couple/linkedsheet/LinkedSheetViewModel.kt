package com.duriseo.android.feature.couple.linkedsheet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.duriseo.android.core.designsystem.message.toMessageResOrNull
import com.duriseo.android.domain.anniversary.AnniversaryRepository
import com.duriseo.android.domain.anniversary.calendarMonthRange
import com.duriseo.android.domain.couple.CoupleRepository
import com.duriseo.android.domain.couple.StartDateRules
import com.duriseo.android.domain.error.DataError
import com.duriseo.android.domain.error.ErrorCode
import com.duriseo.android.domain.error.hasCode
import com.duriseo.android.domain.event.EventRepository
import com.duriseo.android.domain.me.ImportCounts
import com.duriseo.android.domain.me.MeRepository
import com.duriseo.android.domain.notification.NotificationPermissionGate
import com.duriseo.android.domain.result.DataResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

/**
 * SCR-COUPLE-04 연결 완료 시트 (FR-COUPLE-03, FR-COUPLE-04 AC4, API.md 4.4의 8·9·10단계, D-93, D-98).
 *
 * 시트를 띄울지는 `MeRepository.observeLinkedSheetNeeded()`가 정하고(호스트는 `feature:main`), 이 ViewModel은
 * 시트 안의 선택과 [시작하기] 순서만 맡는다.
 *
 * [시작하기] 순서 (D-98): ① 처음 만난 날을 새로 골랐으면 `PATCH /space` ② 기록이 있으면 `POST /couple/import`
 * ③ 지금 공간의 일정·기념일(캘린더 보이는 달)을 다시 받고, 확인한 공간 ID를 저장하고 시트를 닫는다. 중간에 실패하면 거기서 멈추고 공통 오류를 보여 주며 시트는 그대로다
 * (다시 누르면 처음부터. 같은 날짜의 `PATCH`는 무해하다). 되돌릴 수 없는 삭제를 마지막에 하려는 순서다.
 * ②가 409 `NO_IMPORT_PENDING`이면 이미 정한 것으로 보고 ③으로 간 뒤 `GET /me`를 다시 읽는다 (해제와 겹쳤으면 거기서 알게 된다).
 */
@HiltViewModel
class LinkedSheetViewModel @Inject constructor(
    private val coupleRepository: CoupleRepository,
    private val meRepository: MeRepository,
    private val eventRepository: EventRepository,
    private val anniversaryRepository: AnniversaryRepository,
    private val notificationPermissionGate: NotificationPermissionGate,
    private val clock: Clock,
) : ViewModel() {

    /** 이 화면이 들고 있는 선택. 서버에서 오는 값(상대 이름, 이미 있는 날짜, 개수)은 Room에서 합친다 */
    private data class Local(
        val pickedDate: LocalDate? = null,
        val choice: ImportChoice = ImportChoice.Keep,
        val datePicker: StartDatePickerState? = null,
        val dropDialogVisible: Boolean = false,
        val requesting: Boolean = false,
        /** 요청 중에 Room이 바뀌어도(처음 만난 날·가져오기 응답 뒤 `GET /me`) 화면이 깜박이지 않게 붙들어 둔 값 */
        val frozen: Frozen? = null,
    )

    private data class Frozen(
        val hasRecords: Boolean,
        val counts: ImportCounts?,
        val serverDate: LocalDate?,
    )

    private val local = MutableStateFlow(Local())

    val uiState: StateFlow<LinkedSheetUiState> = combine(meRepository.observeMe(), local) { me, l ->
        val space = me?.space
        val frozen = l.frozen
        val serverDate = frozen?.serverDate ?: space?.startDate
        LinkedSheetUiState(
            partnerName = space?.partner?.nickname.orEmpty(),
            startDate = l.pickedDate ?: serverDate,
            serverStartDate = serverDate,
            hasRecords = frozen?.hasRecords ?: (space?.importPending == true),
            counts = frozen?.counts ?: space?.importCounts,
            choice = l.choice,
            datePicker = l.datePicker,
            dropDialogVisible = l.dropDialogVisible,
            requesting = l.requesting,
            today = today(),
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LinkedSheetUiState(today = today()))

    private val effectChannel = Channel<LinkedSheetSideEffect>(Channel.BUFFERED)
    val effects = effectChannel.receiveAsFlow()

    private fun today(): LocalDate = LocalDate.now(clock)

    init {
        // 이 ViewModel은 NavHost 밖(`MainScreen`)에 있어 Activity 동안 남는다. 새 커플 공간(공간 ID가 바뀜)이 열리거나
        // 앱 초기화(D-103)가 일어나면 이전 연결의 선택(고른 날짜, 기록 선택, 날짜 시트)을 버리고
        // 처음 상태([가져오기] 미리 선택, D-76)로 돌린다. 앱 초기화는 Room이 비워져 공간 ID가 null이 되는 것으로 안다.
        // `spaceChanges`는 한 번만 전달되는 Channel이라 구독자는 `MainViewModel` 하나뿐이어야 한다 (여기서 구독하지 않는다)
        viewModelScope.launch {
            meRepository.observeMe().map { it?.space?.id }.distinctUntilChanged().collect { local.value = Local() }
        }
    }

    fun onAction(action: LinkedSheetAction) {
        when (action) {
            LinkedSheetAction.DateFieldClicked -> openDatePicker()
            LinkedSheetAction.PreviousMonth -> moveMonth(forward = false)
            LinkedSheetAction.NextMonth -> moveMonth(forward = true)
            is LinkedSheetAction.MonthSelected -> selectMonth(action.month)
            is LinkedSheetAction.DateSelected -> selectDate(action.date)
            LinkedSheetAction.DateSaved -> saveDate()
            LinkedSheetAction.DatePickerDismissed -> local.update { it.copy(datePicker = null) }
            LinkedSheetAction.LaterClicked -> local.update { it.copy(pickedDate = null) }
            is LinkedSheetAction.ChoiceSelected -> local.update { if (it.requesting) it else it.copy(choice = action.choice) }
            LinkedSheetAction.StartClicked -> onStartClicked()
            LinkedSheetAction.DropConfirmed -> {
                local.update { it.copy(dropDialogVisible = false) }
                start()
            }
            LinkedSheetAction.DropCancelled -> local.update { it.copy(dropDialogVisible = false) }
            LinkedSheetAction.CloseClicked -> close()
            LinkedSheetAction.BackPressed -> onBack()
        }
    }

    private fun openDatePicker() {
        val state = uiState.value
        if (state.requesting) return
        val today = state.today
        local.update {
            it.copy(
                datePicker = StartDatePickerState(
                    visibleMonth = StartDateRules.initialMonth(state.startDate, today),
                    selected = state.startDate,
                ),
            )
        }
    }

    private fun moveMonth(forward: Boolean) {
        val today = today()
        local.update { current ->
            val picker = current.datePicker ?: return@update current
            val next = if (forward) {
                StartDateRules.nextMonth(picker.visibleMonth, today)
            } else {
                StartDateRules.previousMonth(picker.visibleMonth)
            }
            if (next == null) current else current.copy(datePicker = picker.copy(visibleMonth = next))
        }
    }

    private fun selectMonth(month: YearMonth) {
        if (!StartDateRules.isMonthSelectable(month, today())) return
        local.update { current ->
            val picker = current.datePicker ?: return@update current
            current.copy(datePicker = picker.copy(visibleMonth = month))
        }
    }

    private fun selectDate(date: LocalDate) {
        if (!StartDateRules.isSelectable(date, today())) return
        local.update { current ->
            val picker = current.datePicker ?: return@update current
            current.copy(datePicker = picker.copy(selected = date))
        }
    }

    /** 선택 시트의 [저장]: 칸만 채운다. 서버 저장은 [시작하기]에서 한다 (D-98) */
    private fun saveDate() {
        local.update { current ->
            val selected = current.datePicker?.selected
            current.copy(pickedDate = selected ?: current.pickedDate, datePicker = null)
        }
    }

    private fun onStartClicked() {
        val state = uiState.value
        if (state.requesting) return
        if (state.hasRecords && state.choice == ImportChoice.Drop) {
            // 되돌릴 수 없는 삭제라 먼저 묻는다 (FR-COUPLE-03 AC2)
            local.update { it.copy(dropDialogVisible = true) }
        } else {
            start()
        }
    }

    private fun start() {
        val state = uiState.value
        if (state.requesting) return
        val picked = local.value.pickedDate
        local.update {
            it.copy(requesting = true, frozen = Frozen(state.hasRecords, state.counts, state.serverStartDate))
        }
        viewModelScope.launch {
            // ① 처음 만난 날: 새로 골랐고 서버 값과 다를 때만
            if (picked != null && picked != state.serverStartDate) {
                val result = coupleRepository.updateStartDate(picked)
                if (result is DataResult.Failure) return@launch fail(result.error)
            }
            // ② 혼자 쓴 기록: 기록이 있을 때만
            var rereadMe = false
            if (state.hasRecords) {
                val result = coupleRepository.decideImport(state.choice == ImportChoice.Keep)
                if (result is DataResult.Failure) {
                    if (result.error.hasCode(ErrorCode.NO_IMPORT_PENDING)) {
                        rereadMe = true // 이미 정한 것으로 본다
                    } else {
                        return@launch fail(result.error)
                    }
                }
            }
            // ③ 캘린더에 지금 공간의 기록이 보이게 다시 받는다. 시트를 닫기 전에 끝내야 요청 중 덮개(D-115)가 끝날 때까지 유지된다.
            //    가져오기·연결로 Room의 일정·기념일이 비워졌고 캘린더는 이미 화면에 있어 스스로 다시 받지 않는다 (D-112: 실패·오프라인은 조용히)
            refreshCalendarData()
            // 이 연결을 확인했다고 기록하고 시트를 닫는다 (호스트가 `observeLinkedSheetNeeded()`로 내린다)
            acknowledgeAndAskNotificationPermission()
            if (rereadMe) meRepository.refreshMe()
            local.value = Local()
        }
    }

    /**
     * 캘린더가 보여 줄 오늘이 든 달의 일정과 기념일을 받는다 (앞뒤 하루 여유, Q-19 ②). 보이는 달이 다르면 캘린더가 스스로 다시 받는다.
     * 실패·오프라인은 기기에 있는 것을 그대로 보여 주므로 결과를 보지 않는다 (SCR-CAL-01 "다시 불러오기", D-112).
     */
    private suspend fun refreshCalendarData() {
        val (from, to) = calendarMonthRange(YearMonth.from(today()))
        coroutineScope {
            launch { eventRepository.refreshRange(from, to, clock.zone) }
            launch { anniversaryRepository.refreshRange(from, to) }
        }
    }

    private fun close() {
        val state = uiState.value
        if (!state.canDismiss) return
        viewModelScope.launch {
            acknowledgeAndAskNotificationPermission()
            local.value = Local()
        }
    }

    /**
     * 연결을 확인했다고 기록해 시트를 닫고, 알림 권한을 아직 묻지 않았으면 묻는다 (FR-NOTI-01 AC2, D-144: 시트를 닫은 직후).
     * 시트가 사라지면 이 화면의 효과 수집도 함께 멈추므로 "권한 요청" 효과는 닫기 직전에 낸다. 실제 요청은 앱 맨 위층의 요청기가 하므로
     * 시트가 사라져도 요청은 이어진다.
     */
    private suspend fun acknowledgeAndAskNotificationPermission() {
        if (notificationPermissionGate.shouldAskNow()) {
            effectChannel.trySend(LinkedSheetSideEffect.RequestNotificationPermission)
        }
        meRepository.acknowledgeSpace()
    }

    private fun onBack() {
        val current = local.value
        when {
            current.requesting -> Unit
            current.datePicker != null -> local.update { it.copy(datePicker = null) }
            current.dropDialogVisible -> local.update { it.copy(dropDialogVisible = false) }
            else -> close()
        }
    }

    private fun fail(error: DataError) {
        local.update { it.copy(requesting = false, frozen = null) }
        // 상대가 먼저 해제했으면(NOT_COUPLE) 리포지토리가 앱을 초기화했고 이동은 `feature:main`이 한다. 화면은 아무것도 하지 않는다
        if (error.hasCode(ErrorCode.NOT_COUPLE)) {
            local.value = Local()
            return
        }
        error.toMessageResOrNull()?.let { effectChannel.trySend(LinkedSheetSideEffect.ShowMessage(it)) }
    }
}

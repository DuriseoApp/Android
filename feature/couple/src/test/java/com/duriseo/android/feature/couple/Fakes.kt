package com.duriseo.android.feature.couple

import com.duriseo.android.domain.auth.AuthRepository
import com.duriseo.android.domain.auth.AuthState
import com.duriseo.android.domain.auth.LoginResult
import com.duriseo.android.domain.auth.SessionEndReason
import com.duriseo.android.domain.couple.ColorChange
import com.duriseo.android.domain.couple.CoupleJoinResult
import com.duriseo.android.domain.couple.CoupleRepository
import com.duriseo.android.domain.couple.InviteCode
import com.duriseo.android.domain.error.DataError
import com.duriseo.android.domain.error.ErrorDetails
import com.duriseo.android.domain.me.AccountType
import com.duriseo.android.domain.me.ImportCounts
import com.duriseo.android.domain.me.Me
import com.duriseo.android.domain.me.MePartner
import com.duriseo.android.domain.me.MeRepository
import com.duriseo.android.domain.me.MeSpace
import com.duriseo.android.domain.me.SocialProvider
import com.duriseo.android.domain.me.SpaceChange
import com.duriseo.android.domain.me.SpaceType
import com.duriseo.android.domain.result.DataResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 가상 시간(`TestCoroutineScheduler`)과 같이 흐르는 시계. `advanceTimeBy`가 시계도 앞으로 보낸다 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchedulerClock(
    private val scheduler: TestCoroutineScheduler,
    private val base: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant = base.plusMillis(scheduler.currentTime)
}

/** 화면 쪽 ViewModel 테스트용 가짜 CoupleRepository. 부른 횟수와 인자를 기록한다 */
class FakeCoupleRepository : CoupleRepository {
    /** 호출마다 하나씩 꺼내 쓴다. 비면 [defaultCurrent] */
    val currentResults = ArrayDeque<DataResult<InviteCode?>>()
    var defaultCurrent: DataResult<InviteCode?> = DataResult.Success(null)
    val issueResults = ArrayDeque<DataResult<InviteCode>>()
    var defaultIssue: DataResult<InviteCode> = DataResult.Failure(apiErrorOf("INTERNAL_ERROR"))

    var currentCalls = 0
    var issueCalls = 0

    var joinResult: DataResult<CoupleJoinResult> = DataResult.Success(CoupleJoinResult("space-1", false, false))
    val joinCalls = mutableListOf<String>()

    /** 설정하면 join이 이 신호를 받을 때까지 멈춘다 (요청 중 상태를 확인하려고) */
    var joinGate: CompletableDeferred<Unit>? = null

    val importCalls = mutableListOf<Boolean>()
    val startDateCalls = mutableListOf<LocalDate>()
    val colorCalls = mutableListOf<ColorChange>()
    var colorResult: DataResult<Unit> = DataResult.Success(Unit)
    var importResult: DataResult<Unit> = DataResult.Success(Unit)
    var startDateResult: DataResult<Unit> = DataResult.Success(Unit)
    var unlinkResult: DataResult<Unit> = DataResult.Success(Unit)
    var unlinkCalls = 0

    /** 쓰기 호출 순서를 기록한다 ("startDate", "import:true" 같은 이름). [시작하기] 순서를 확인하려고 */
    val writeOrder = mutableListOf<String>()

    override suspend fun currentInviteCode(): DataResult<InviteCode?> {
        currentCalls++
        return currentResults.removeFirstOrNull() ?: defaultCurrent
    }

    override suspend fun issueInviteCode(): DataResult<InviteCode> {
        issueCalls++
        return issueResults.removeFirstOrNull() ?: defaultIssue
    }

    override suspend fun join(code: String): DataResult<CoupleJoinResult> {
        joinCalls += code
        joinGate?.await()
        return joinResult
    }

    /** 설정하면 decideImport가 이 신호를 받을 때까지 멈춘다 */
    var importGate: CompletableDeferred<Unit>? = null

    override suspend fun decideImport(import: Boolean): DataResult<Unit> {
        importCalls += import
        writeOrder += "import:$import"
        importGate?.await()
        return importResult
    }

    override suspend fun updateStartDate(date: LocalDate): DataResult<Unit> {
        startDateCalls += date
        writeOrder += "startDate"
        return startDateResult
    }

    override suspend fun updateColors(change: ColorChange): DataResult<Unit> {
        colorCalls += change
        return colorResult
    }

    override suspend fun unlink(): DataResult<Unit> {
        unlinkCalls++
        return unlinkResult
    }
}

class FakeMeRepository(initial: Me? = null) : MeRepository {
    val me = MutableStateFlow(initial)

    var refreshCalls = 0
    var refreshResult: DataResult<Unit> = DataResult.Success(Unit)

    /** refreshMe가 불릴 때마다 실행한다. 서버에서 상대가 연결한 것처럼 [me]를 바꾸는 데 쓴다 */
    var onRefresh: (FakeMeRepository) -> Unit = {}

    override fun observeMe(): Flow<Me?> = me

    override suspend fun refreshMe(): DataResult<Unit> {
        refreshCalls++
        onRefresh(this)
        return refreshResult
    }

    override suspend fun syncTimeZone(zoneId: String): DataResult<Unit> = DataResult.Success(Unit)

    /** 실제 구현처럼 이벤트가 한 번만, 구독자 한쪽에만 간다 (`Channel.receiveAsFlow()`) */
    val changes = Channel<SpaceChange>(Channel.BUFFERED)
    override val spaceChanges: Flow<SpaceChange> = changes.receiveAsFlow()

    val sheetNeeded = MutableStateFlow(false)
    override fun observeLinkedSheetNeeded(): Flow<Boolean> = sheetNeeded

    var acknowledgeCalls = 0
    override suspend fun acknowledgeSpace() {
        acknowledgeCalls++
        sheetNeeded.value = false
    }

    var resetCalls = 0
    override suspend fun resetAfterUnlink() {
        resetCalls++
    }
}

/** 커플 연결 화면은 로그아웃만 쓴다 */
class FakeAuthRepository : AuthRepository {
    override val authState = MutableStateFlow(AuthState.SignedIn)
    override val sessionEvents: Flow<SessionEndReason> = MutableSharedFlow()

    var logoutResult: DataResult<Unit> = DataResult.Success(Unit)
    var logoutCalls = 0

    /** 설정하면 logout이 이 신호를 받을 때까지 멈춘다 */
    var logoutGate: CompletableDeferred<Unit>? = null

    override suspend fun restoreSession() = Unit

    override suspend fun startAsGuest(): DataResult<LoginResult> = error("커플 연결 화면은 쓰지 않아요")

    override suspend fun signIn(provider: SocialProvider, token: String): DataResult<LoginResult> =
        error("커플 연결 화면은 쓰지 않아요")

    override suspend fun link(provider: SocialProvider, token: String): DataResult<Unit> =
        error("커플 연결 화면은 쓰지 않아요")

    override suspend fun switchAccount(provider: SocialProvider, token: String): DataResult<LoginResult> =
        error("커플 연결 화면은 쓰지 않아요")

    override suspend fun logout(): DataResult<Unit> {
        logoutCalls++
        logoutGate?.await()
        return logoutResult
    }

    override suspend fun withdraw(): DataResult<Unit> = error("커플 연결 화면은 쓰지 않아요")
}

fun apiErrorOf(code: String, details: ErrorDetails? = null) = DataError.ApiError(code = code, details = details, traceId = null)

fun failure(code: String, details: ErrorDetails? = null) = DataResult.Failure(apiErrorOf(code, details))

fun offline() = DataResult.Failure(DataError.Offline)

fun testMe(
    type: SpaceType = SpaceType.PERSONAL,
    accountType: AccountType = AccountType.MEMBER,
    startDate: LocalDate? = null,
    importPending: Boolean = false,
    importCounts: ImportCounts? = null,
    linkedAt: Instant? = null,
) = Me(
    id = "11111111-1111-1111-1111-111111111111",
    accountType = accountType,
    nickname = "하나",
    timeZone = "Asia/Seoul",
    providers = listOf(SocialProvider.GOOGLE),
    hasProfileImage = false,
    createdAt = Instant.parse("2026-10-12T00:00:00Z"),
    space = MeSpace(
        id = "22222222-2222-2222-2222-222222222222",
        type = type,
        myColor = "pick-orange",
        partner = if (type == SpaceType.COUPLE) MePartner("33333333-3333-3333-3333-333333333333", "둘", "pick-blue", false) else null,
        togetherColor = if (type == SpaceType.COUPLE) "pick-purple" else null,
        startDate = startDate,
        importPending = importPending,
        linkedAt = linkedAt,
        importCounts = importCounts,
    ),
)

/** 효과 흐름을 모아 둔다. 본문을 멈추지 않으므로 가상 시간이 저절로 흐르지 않는다 */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T> TestScope.collectInto(flow: Flow<T>): MutableList<T> {
    val items = mutableListOf<T>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { items += it } }
    return items
}

/** 알림 권한 "이미 물었는지" 가짜: 처음 한 번만 true (FR-NOTI-01 AC3) */
class FakeNotificationPermissionGate(private var asked: Boolean = false) : com.duriseo.android.domain.notification.NotificationPermissionGate {
    override suspend fun shouldAskNow(): Boolean {
        if (asked) return false
        asked = true
        return true
    }
}

private const val UNUSED = "연결 완료 시트는 쓰지 않아요"

/** 연결 완료 시트가 부르는 `refreshRange`만 기록한다. 호출 순서를 [FakeCoupleRepository.writeOrder]와 같은 줄에 남긴다 */
class FakeEventRepository(private val order: MutableList<String>? = null) : com.duriseo.android.domain.event.EventRepository {
    val refreshRanges = mutableListOf<Triple<LocalDate, LocalDate, ZoneId>>()
    var refreshResult: DataResult<Unit> = DataResult.Success(Unit)

    /** 설정하면 refreshRange가 이 신호를 받을 때까지 멈춘다 (덮개가 다시 받기가 끝날 때까지 유지되는지 확인하려고) */
    var refreshGate: CompletableDeferred<Unit>? = null

    override fun observeEvents(from: LocalDate, to: LocalDate, zone: ZoneId): Flow<List<com.duriseo.android.domain.event.Event>> = error(UNUSED)
    override fun observeEvent(id: String): Flow<com.duriseo.android.domain.event.Event?> = error(UNUSED)

    override suspend fun refreshRange(from: LocalDate, to: LocalDate, zone: ZoneId): DataResult<Unit> {
        refreshRanges += Triple(from, to, zone)
        order?.add("events")
        refreshGate?.await()
        return refreshResult
    }

    override suspend fun refreshEvent(id: String): DataResult<Unit> = error(UNUSED)
    override suspend fun forget(id: String) = error(UNUSED)
    override suspend fun create(event: com.duriseo.android.domain.event.NewEvent): DataResult<com.duriseo.android.domain.event.Event> = error(UNUSED)
    override suspend fun update(id: String, patch: com.duriseo.android.domain.event.EventPatch): DataResult<Unit> = error(UNUSED)
    override suspend fun delete(id: String): DataResult<Unit> = error(UNUSED)
    override suspend fun setReminder(id: String, option: com.duriseo.android.domain.event.ReminderOption?): DataResult<Unit> = error(UNUSED)
}

class FakeAnniversaryRepository(private val order: MutableList<String>? = null) : com.duriseo.android.domain.anniversary.AnniversaryRepository {
    val refreshRanges = mutableListOf<Pair<LocalDate, LocalDate>>()
    var refreshResult: DataResult<Unit> = DataResult.Success(Unit)

    override fun observeRange(from: LocalDate, to: LocalDate): Flow<List<com.duriseo.android.domain.anniversary.AnniversaryOccurrence>> = error(UNUSED)
    override fun setVisibleRange(from: LocalDate, to: LocalDate) = Unit
    override fun observeUpcoming(): Flow<com.duriseo.android.domain.anniversary.UpcomingAnniversaries> = error(UNUSED)
    override fun observePast(): Flow<com.duriseo.android.domain.anniversary.PastAnniversaries> = error(UNUSED)

    override suspend fun refreshRange(from: LocalDate, to: LocalDate): DataResult<Unit> {
        refreshRanges += from to to
        order?.add("anniversaries")
        return refreshResult
    }

    override suspend fun refreshUpcoming(): DataResult<Unit> = error(UNUSED)
    override suspend fun loadMoreUpcoming(): DataResult<Unit> = error(UNUSED)
    override suspend fun refreshPast(): DataResult<Unit> = error(UNUSED)
    override suspend fun loadMorePast(): DataResult<Unit> = error(UNUSED)
    override suspend fun refreshAll(): DataResult<Unit> = error(UNUSED)
    override suspend fun create(anniversary: com.duriseo.android.domain.anniversary.NewAnniversary): DataResult<com.duriseo.android.domain.anniversary.Anniversary> = error(UNUSED)
    override suspend fun update(id: String, patch: com.duriseo.android.domain.anniversary.AnniversaryPatch): DataResult<Unit> = error(UNUSED)
    override suspend fun delete(id: String): DataResult<Unit> = error(UNUSED)
}

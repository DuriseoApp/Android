# 구조

화면·기능 내용은 Docs(PRD·SCREENS·API)를 본다. 이 문서는 Android에서 어떻게 나누고 흘려보내는지만 적는다. 지금 있는 모듈은 `settings.gradle.kts`가 기준이고, 앞으로 만들 모듈(`push`, `feature:anniversary` 등)은 `docs/MODULES.md`에 있다.

## 1. 레이어와 의존 방향

```
app ──> feature:main ──> feature:<기능> ──> domain <── data:repository ──> data:remote
                                │                                    └──> data:local
                                ├──> core:designsystem ──> domain      push ──> domain
                                └──> core:common ──> domain
```

| 레이어 | 하는 일 | 알면 안 되는 것 |
| --- | --- | --- |
| `app` | Application, Hilt 진입점, 빌드 타입별 설정 주입. `data:repository`를 의존성에 넣어 Hilt가 domain 인터페이스의 구현을 연결한다 | 화면 로직 |
| `feature:main` | 단일 Activity, NavHost, 하단 탭(캘린더·메모, D-30), 시작 화면 분기 | 기능 화면 내부 |
| `feature:<기능>` | 화면(Compose), ViewModel(MVI), 기능 내 내비게이션 | `data:*` 모듈, Retrofit, Room |
| `domain` | 모델, 리포지토리 인터페이스, 여러 리포지토리를 묶는 유스케이스, **결과·오류 타입**(`DataResult`, `DataError`, `ErrorCode`), `NetworkMonitor`. **순수 Kotlin** | Android, `data:*` |
| `data:repository` | domain 인터페이스 구현. 서버 호출과 로컬 저장을 묶음 | 화면 |
| `data:remote` | Retrofit 서비스, DTO, 응답·오류 변환 (API.md 1.1) | Room |
| `data:local` | Room(오프라인 보기), DataStore(설정), 암호화 토큰 저장 | Retrofit |
| `push` | FCM 수신, 동기화 신호(SYNC) 처리, 알림 표시 | 화면 |
| `core:designsystem` | 토큰(색·글꼴·간격·모서리), 공용 컴포넌트, `PersonColors` | 기능 로직 |
| `core:common` | 로거, 디스패처(`@IoDispatcher`), `Clock`, 앱 설정(`AppConfig`), 내비게이션 경로, **소셜 로그인 SDK 래퍼**(`social` 패키지: Google Credential Manager·Kakao SDK를 감싼 `SocialTokenProvider`) 같은 공용 도구. `SocialProvider`를 쓰려고 `domain`에 의존한다 (`domain`은 순수 Kotlin이라 순환이 없다) | 기능 로직, `data:*` |

- 소셜 SDK는 Activity가 필요해서 ViewModel이 부르지 않는다. ViewModel은 SideEffect로 요청만 내보내고, Route(Compose)가 `core:common`의 `SocialTokenProvider`를 현재 Activity로 불러 결과를 Action으로 돌려준다.
- feature끼리 서로 의존하지 않는다. 다른 기능 화면으로 갈 때는 `feature:main`의 내비게이션이 연결한다.
- 유스케이스는 리포지토리 하나를 그대로 부르는 것이면 만들지 않는다. ViewModel이 리포지토리 인터페이스를 직접 쓴다.

## 2. 데이터 흐름

**읽기: 화면은 Room만 본다** (NFR-OFF-01, D-28)

```
Screen ← ViewModel ← Repository.observeX(): Flow  ← Room
                       Repository.refreshX() ─── API ──> Room에 저장 (트랜잭션)
```

- 다시 불러오는 때: 화면에 들어갈 때, 월을 넘길 때(캘린더), 당겨서 새로고침(NFR-SYNC-02, 단위 5), 동기화 신호를 받았을 때(NFR-SYNC-01, 단위 7). 동기화 신호는 단위 7(`SyncDispatcher`)이 붙였다.
- 범위로 불러오는 목록(일정 `GET /events`)은 응답을 받으면 그 범위에 걸친 행을 지우고 새로 넣는다(한 트랜잭션). 서버에서 지워진 행이 남지 않는다.
- 공간이 바뀌면(연결, 가져오기 결정, 다른 커플 공간으로 `GET /me`) 일정·기념일 캐시를 비운다. 해제·로그아웃·탈퇴는 `clearAllTables`가 비운다. 다른 공간의 일정이 잠깐이라도 보이면 안 되기 때문이다.
- 오프라인이면 refresh는 조용히 실패하고 화면은 마지막으로 저장한 데이터를 보여 준다.
- 프로필 사진은 Room에 `profileImageVersion`(내·상대)만 저장하고, 그림은 Coil이 `GET /users/{id}/profile-image?v=<version>`로 받아 자체 캐시에 둔다. feature는 서버 주소를 모르고 도메인 `ProfileImage(userId, version)`만 `DuriseoAvatar`에 넘기며, `data:remote`의 Coil 매퍼가 주소로 바꾸고 인증 OkHttp(Bearer·401 갱신)가 보낸다. 버전이 없으면 모델이 null이라 요청하지 않고, 받는 중·실패는 사람 색 + 글자 아바타 그대로다.

**쓰기: 온라인에서만** (NFR-OFF-02, D-28)

```
ViewModel → Repository.create/update/delete → (오프라인이면 즉시 Offline 오류) → API → 성공 응답을 Room에 반영 → Flow로 화면 갱신
```

- 낙관적 갱신을 하지 않는다. 서버가 성공해야 Room을 바꾼다.
- 오프라인에서 쓰기를 누르면 실행하지 않고 "인터넷 연결이 필요해요"를 보여 준다. 리포지토리는 쓰기를 `NetworkMonitor.runOnlineWrite { … }`(`data:repository`)로 감싸 오프라인이면 API를 부르지 않고 `Offline`을 돌려준다.
- 동시 수정은 마지막 저장이 이긴다 (NFR-SYNC-03). 앱에서 따로 막지 않는다.

**동기화 신호** (NFR-SYNC-01, API.md 동기화 신호 장)

- FCM 데이터 메시지는 `core:push`의 `DuriseoMessagingService`가 받는다. `SYNC`는 화면(Activity)이 한 번이라도 만들어진 프로세스에서만 `SyncSignalReceiver`(domain)로 넘기고, `SyncDispatcher`(`data:repository`)가 1초 안의 신호를 모아 해당 리포지토리의 refresh를 부른다. 사용자에게 보이지 않는다. `PUSH`는 프로세스가 없었어도 같은 서비스가 알림으로 그린다.
- 신호의 종류·필드는 API.md 그대로 쓴다.

## 3. 오류

- 결과·오류 타입은 `domain`에 있다. `core:common`은 Android 라이브러리라 순수 Kotlin인 `domain`이 의존할 수 없기 때문이다. 호출 결과는 `DataResult<T>`(`Success` / `Failure(DataError)`), 오류는 `DataError`(`ApiError` / `Offline`)다.
- 서버 오류는 API.md 1.1의 오류 객체 `{code, message, details, traceId}`다. `data:remote`의 `ApiCaller`가 이를 `ApiError(code, details, traceId)`로 바꾼다. `code`는 서버 문자열 그대로 두고 `ErrorCode`(API.md 5장 중 앱이 받는 27개. 서버 웹훅 전용 `WEBHOOK_UNAUTHORIZED`는 없다)로 해석하며, 모르는 값은 `knownCode = null`이다.
- JSON이 아닌 오류 본문(프록시 HTML, 빈 본문)과 모양이 맞지 않는 성공 본문은 `ApiError(code = "INTERNAL_ERROR")`로 본다. 서버 주소가 비어 있는 빌드(CI)에서 요청하면 같은 `INTERNAL_ERROR`로 실패한다.
- 화면 문구는 `code`로 정한다. `message`는 로그용이라 화면에 쓰지 않는다. 모르는 `code`는 일반 오류 문구로 보여 준다.
- 네트워크 오류(연결 없음, 시간 초과, 그 밖의 `IOException`)는 `Offline`으로 따로 구분한다.
- 사용자에게 보이는 문구는 `core:designsystem`의 `DataError.toMessageRes()`로 바꾼다. `Offline`은 "인터넷 연결이 필요해요", `ApiError`는 공통 오류 문구이고 스낵바(`DuriseoSnackbar`)로 보여 준다.
- `traceId`는 디버그 로그에만 남긴다.
- 화면에 보이는 문구는 SCREENS.md에 있는 것만 쓴다. 없으면 멈추고 보고한다.

## 4. 인증

- 서버가 발급한 access·refresh 토큰(JWT)을 쓴다. 기기에는 **암호화해 저장**한다 (NFR-SEC-01). **release 빌드는 토큰을 로그에 남기지 않는다.** debug 빌드는 개발 확인용으로 OkHttp 로그에 토큰을 그대로 남긴다 (`Authorization` 헤더, 로그인·갱신 응답 본문 등). debug 로그를 공유할 때는 토큰이 들어 있다는 것을 알고 공유한다 (2026-11-23 사용자 결정).
- access가 만료되면 OkHttp `Authenticator`가 refresh를 **한 번만** 부르고(동시 요청은 기다림) 원래 요청을 다시 보낸다.
- refresh가 세션 끊김 오류로 실패하면 로컬 데이터를 지우고 시작 화면으로 보낸다. 오류 코드별 안내(다른 기기 로그인 등)는 API.md·SCREENS.md를 따른다.
- 사용자 시간대(`users.time_zone`)는 앱 실행 때 서버에 갱신한다 (ERD 1장).

## 5. 권한과 화면

- 권한의 최종 판단은 서버다 (NFR-SEC-02). 앱은 PRD 7장 권한 매트릭스대로 수정·삭제 메뉴를 보이거나 숨길 뿐이다.
- 서버가 404를 주면 "없어진 항목"으로 처리하고 Room에서도 지운다.

## 6. 빌드 타입과 설정값

| 빌드 타입 | 서버 | 광고 | applicationId |
| --- | --- | --- | --- |
| `debug` | 개발 서버 | Google 공개 테스트 광고 (코드에 둔 테스트 ID) | `com.duriseo.android` |
| `noAdsDebug` | 개발 서버 (`debug`와 같음, `initWith(debug)`) | 없음: SDK 초기화·광고 요청·광고 자리 모두 없음 (FR-AD-04 AC4) | `com.duriseo.android` |
| `release` | 운영 서버 | 실제 광고 (`local.properties`의 AdMob 앱 ID·단위 ID 3개). 값이 하나라도 비면 광고를 끔 | `com.duriseo.android` |

- 세 빌드 타입은 applicationId가 같다. Google 로그인·Firebase에 등록한 패키지가 하나이기 때문이다.
- `noAdsDebug`는 앱에서만 만든다. 라이브러리 모듈은 `matchingFallbacks = listOf("debug")`로 `debug` 변형을 쓴다 (`app/build.gradle.kts`). 서명은 `debug`와 같다.
- 광고 설정은 app이 `BuildConfig`(`ADS_ENABLED`, `ADMOB_*_ID` 3개)를 `AdsConfig`(`core:common`)로 만들어 Hilt로 넘긴다. `AdsConfig.create`가 단위 ID가 비면 `enabled`를 끈다. 매니페스트의 AdMob 앱 ID(`com.google.android.gms.ads.APPLICATION_ID`)는 자리표시자 `admobAppId`로 넣고, release 값이 비면 테스트 앱 ID를 넣어 SDK가 앱 시작 때 죽지 않게 한다.
- release는 R8 코드 줄이기·난독화와 리소스 줄이기를 켠다 (`isMinifyEnabled`, `isShrinkResources`). 규칙은 `app/proguard-rules.pro`, 모듈 고유 규칙은 각 모듈의 `consumer-rules.pro`에 둔다. debug 계열은 켜지 않는다.
- 서버 주소, Google 웹 클라이언트 ID, 카카오 네이티브 앱 키, AdMob 앱 ID·광고 단위 ID 3개는 `local.properties`에서 읽어 `BuildConfig`로 넣는다. 값이 없으면 빌드는 되지만 그 기능은 동작하지 않는다 (CI 빌드용). 키 이름은 `docs/SETUP.md`.

## 7. 시간

- 일시는 `Instant`, 날짜만 있는 값(종일 일정, 기념일, 처음 만난 날)은 `LocalDate`로 다룬다 (NFR-TIME-01).
- 날짜 선택은 1950-01-01 ~ 2050-12-31만 허용한다. 처음 만난 날은 오늘까지 (FR-CAL-01 AC6, D-74).
- 현재 시각은 주입받은 `Clock`으로 얻는다 (테스트에서 고정하려고).

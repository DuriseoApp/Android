# 설정 가이드

## 1. 맥에서 처음 한 번

1. 폴더 구조를 맞춰요. Docs와 같은 폴더 안에 있어야 `../Docs`를 읽을 수 있어요.
   ```
   Duriseo/
   ├── Docs/      (DuriseoApp/Docs)
   ├── Server/    (DuriseoApp/Server)
   └── Android/   (DuriseoApp/Android)
   ```
2. Android Studio 최신 안정판, JDK 17 이상.
3. `local.properties`에 아래 설정값을 넣어요 (2장). 이 파일은 커밋되지 않아요.
4. Claude Code는 `Android` 폴더에서 `claude --add-dir ../Docs`로 열어요. 세션이 열릴 때 `scripts/sync-docs.sh`가 Docs를 최신으로 받아요.

## 2. local.properties 설정값

공개 레포에 두지 않기로 한 값이에요. 값은 claude.ai 프로젝트 "둘이서 - 커플 앱"의 `config/environment.md`에 있어요. `app/build.gradle.kts`가 이 키를 읽어 `BuildConfig`로 넣어요. 값이 없어도 빌드는 되지만 그 기능은 동작하지 않아요.

| 키 | 내용 |
| --- | --- |
| `duriseo.api.devUrl` | 개발 서버 주소 (`https://…`). debug 빌드가 써요 |
| `duriseo.api.prodUrl` | 운영 서버 주소. release 빌드가 써요 |
| `duriseo.google.webClientId` | Google 웹 애플리케이션 클라이언트 ID (Credential Manager `serverClientId`) |
| `duriseo.kakao.nativeAppKey` | 카카오 네이티브 앱 키 |
| `duriseo.admob.appId` | AdMob 앱 ID. **release만** 써요 (debug·noAdsDebug는 Google 공개 테스트 ID) |
| `duriseo.admob.memoListNativeId` | 메모 목록 네이티브 광고 단위 ID. release만 |
| `duriseo.admob.anniversaryListNativeId` | 기념일 목록 네이티브 광고 단위 ID. release만 |
| `duriseo.admob.menuBottomBannerId` | 전체 메뉴 아래 적응형 배너 광고 단위 ID. release만 |
| `duriseo.release.qa` | `true`면 release를 **R8 확인용**으로 빌드해요: debug 키로 서명하고 개발 서버·Google 테스트 광고를 써요(R8은 켜진 그대로). 기기에 설치해 실행할 수 있어요. Play Console은 debug 키 서명을 받지 않아 출시 파일로 쓸 수 없어요. 확인이 끝나면 지우거나 `false`로 (docs/QA.md 9번) |

AdMob 키 4개 중 하나라도 비면 release 빌드는 되지만 **광고가 꺼져요**. 출시 전에 값이 들어 있는지 사람이 확인해요. 앱 ID가 비면 매니페스트에 Google 테스트 앱 ID가 들어가서 광고 SDK 자동 시작 Provider는 돌지만(광고 요청은 없어요) 실제 광고는 나오지 않아요.

`noAdsDebug`(광고 없는 개발 빌드)는 Android Studio의 Build Variants에서 골라요. `./gradlew assembleNoAdsDebug`로도 만들 수 있어요.

새 키를 만들면 이 표, `app/build.gradle.kts`, CI 워크플로를 같은 PR에서 고쳐요.

### google-services.json (Firebase, 단위 7)

FCM 푸시에 쓰는 Firebase 설정 파일이에요. 비밀값이라 커밋하지 않아요(`.gitignore`에 있어요).

- **맥**: Firebase 콘솔에서 받은 `google-services.json`을 `app/`에 두어요. 패키지명은 `com.duriseo.android` 하나예요(debug·release 공통).
- **파일이 없으면**: `app/build.gradle.kts`가 google-services 플러그인을 적용하지 않아 빌드는 되고, FCM이 꺼진 채 동작해요(토큰 등록·푸시 수신 없음, 경고 로그 한 줄). 로그인·일정·메모 등 나머지 기능은 그대로예요.
- **CI**: 레포 Settings › Secrets and variables › Actions에 Secret `GOOGLE_SERVICES_JSON`을 만들어요. 값은 파일을 base64로 인코딩한 한 줄이에요(`base64 -i app/google-services.json | pbcopy`, 리눅스는 `base64 -w0`). Secret이 있으면 CI가 `app/google-services.json`을 만들고, 없으면 건너뛰어요(둘 다 초록불). **등록은 사람이 해요.**
- 값은 claude.ai 프로젝트 "둘이서 - 커플 앱"의 `config/environment.md`를 확인해요.

## 3. CI

- `.github/workflows/ci.yml`이 PR과 main push마다 `./gradlew assembleDebug testDebugUnitTest`를 돌려요. 결과 요약은 실행 화면의 Annotations에 나와요.
- 작업 브랜치는 push만으로는 CI가 돌지 않아요. PR을 열어야 돌아요 (Gradle을 못 돌리는 환경이면 draft PR을 먼저 열어요).
- 레포 Settings › Rules › Rulesets의 main 규칙에서 Require status checks에 **빌드와 테스트**를 넣어 두면 CI가 실패한 PR은 머지할 수 없어요.
- Robolectric 테스트가 받는 android-all jar는 `actions/cache`로 `~/.m2/repository/org/robolectric`에 캐시하고(키: `gradle/libs.versions.toml` 해시), Gradle이 실패하면 한 번 더 돌려요. jar 다운로드 오류(`MavenArtifactFetcher`)가 일시적으로 나도 통과하게 하려는 거예요. CI에서는 jar를 Maven Central 대신 Google의 미러(`maven-central.storage-download.googleapis.com`)에서 받아요(루트 `build.gradle.kts`, 환경 변수 `CI=true`일 때만).
- CI에는 `local.properties` 값이 없어요. 설정값이 필요한 테스트는 가짜 값을 써요.
- release는 CI에서 서명 없이 `assembleRelease`로 R8까지 확인해요. 실제 서명은 출시 단위에서 해요. R8이 빠진 규칙을 제안하면 `app/build/outputs/mapping/release/missing_rules.txt` 내용이 Annotations에 올라와요.

## 4. 소셜 로그인 콘솔 설정 (한 번)

로그인을 실기기에서 확인하려면 콘솔에 앱을 등록해야 해요. 값은 `local.properties`가 아니라 각 콘솔에 있어요.

- **카카오 Developers** (앱 설정 › 플랫폼 › Android): 패키지명 `com.duriseo.android`와 **키 해시**를 등록해요. debug 키 해시는 `keytool -exportcert -alias androiddebugkey -keystore ~/.android/debug.keystore -storepass android | openssl sha1 -binary | openssl base64`로 구해요. 출시 전에 업로드 키·Play 앱 서명 키의 키 해시도 추가해요.
- **카카오 로그인**은 켜고, 동의항목은 "닉네임"(`profile_nickname`)만 켜요 (선택 동의). 이메일·전화번호 등은 꺼요 (NFR-PRIV-01). OpenID Connect는 쓰지 않아요.
- **Google**: Android OAuth 클라이언트(패키지 `com.duriseo.android` + debug SHA-1)를 등록해요. 같은 Google Cloud 프로젝트의 **웹 클라이언트 ID**가 `duriseo.google.webClientId`이고 서버의 `aud` 설정과 같은 값이어야 해요. 출시 때 release·Play 앱 서명 SHA-1 클라이언트를 추가해요.

## 5. 공개 레포 주의

이 레포는 공개예요. 커밋에 비밀값이나 비공개 설정값이 들어가면 지워도 기록에 남아요. 실수로 올렸으면 바로 그 키를 폐기하고 새로 발급해요.

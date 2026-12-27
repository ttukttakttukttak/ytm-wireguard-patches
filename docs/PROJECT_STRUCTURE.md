# 프로젝트 폴더 및 파일 구조 안내

이 문서는 `ytm-wireguard-patches` 저장소의 모든 폴더와 파일이 어떤 역할을 하는지 한눈에 파악할 수 있도록 정리한 안내서입니다.

* 내부 동작 원리: [ARCHITECTURE.md](ARCHITECTURE.md)
* 빌드 및 릴리스 절차: [BUILD_AND_RELEASE.md](BUILD_AND_RELEASE.md)

---

## 한눈에 보는 디렉터리 구조

```text
ytm-wireguard-patches/
├── .github/workflows/          # GitHub Actions CI, 업스트림 자동 감지, 올인원 릴리스 파이프라인
├── cronet-stub/                # Cronet 프록시 API 컴파일용 최소 Java 스텁 모듈
├── docs/                       # 아키텍처, 빌드/릴리스, 프로젝트 구조 문서
├── extensions/                 # YouTube Music APK 내부에 삽입되는 Java 확장(Extension) 코드
│   └── wireguard/
├── gradle/                     # Gradle 버전 카탈로그 및 Wrapper 설정
├── native-wgproxy/             # Android VpnService 없이 동작하는 Go 유저스페이스 WireGuard 프록시
├── patches/                    # 독립(Standalone) 빌드용 Morphe 패치 모듈
├── scripts/                    # 업스트림 Morphe 패치와 결합해 올인원 .mpp를 만드는 빌드 스크립트
│   └── overlay/                # 올인원 빌드 시 업스트림 저장소에 덮어씌우는 패치 소스
├── build.gradle.kts            # 루트 Gradle 설정 파일
├── settings.gradle.kts         # Gradle 멀티모듈 및 Morphe 플러그인 설정
├── gradle.properties           # Gradle 실행 옵션 및 기본 버전
├── gradlew / gradlew.bat       # Linux/macOS 및 Windows용 Gradle Wrapper 실행기
├── patches-bundle.json         # Morphe Manager 원격 소스(Remote Source)용 최신 번들 메타데이터
├── patches-list.json           # 독립 패치 목록 자동 생성 메타데이터
├── README.md                   # 프로젝트 개요, 설치·사용법, 변경 이력
├── LICENSE                     # GNU GPLv3 라이선스 전문
├── NOTICE                      # Morphe GPLv3 Section 7c 명칭 제한 고지
└── .gitignore                  # Git 추적 제외 목록 (빌드 산출물, 키, .conf 등)
```

---

## 1. 루트 설정 및 메타데이터 파일

| 파일 | 역할 |
| --- | --- |
| `README.md` | 프로젝트 소개, 지원 YouTube Music 버전, 주요 기능, Morphe Manager 적용 방법, Surfshark `.conf` 사용법, 변경 이력을 안내합니다. |
| `settings.gradle.kts` | 루트 프로젝트 이름, Maven/GitHub Packages 저장소, `app.morphe.patches` 플러그인, 공통 ProGuard 규칙(`extensions/proguard-rules.pro`), `:cronet-stub` 서브모듈 포함을 정의합니다. |
| `build.gradle.kts` | 루트 Gradle 빌드 스크립트(현재는 주석만 포함된 최소 구성)입니다. |
| `gradle.properties` | Gradle 병렬 빌드(`org.gradle.parallel`), 빌드 캐시(`org.gradle.caching`), Kotlin 공식 코드 스타일, 독립 모듈 버전(`version`)을 지정합니다. |
| `gradlew` / `gradlew.bat` | 별도 Gradle 설치 없이 지정된 버전으로 빌드할 수 있게 해주는 Unix(Linux/macOS) 및 Windows용 Gradle Wrapper 스크립트입니다. |
| `patches-bundle.json` | Morphe Manager에서 이 저장소를 **원격 소스(Remote Source)**로 구독할 때 읽어가는 메타데이터입니다. 최신 릴리스 버전, 설명, `.mpp` 다운로드 URL이 담기며 릴리스 워크플로가 자동 갱신합니다. |
| `patches-list.json` | 독립 패치 모듈 빌드 시 `PatchListGenerator.kt`가 자동 생성하는 패치 목록 JSON 파일입니다. 패치 설명과 호환 YouTube Music 버전 정보를 담습니다. |
| `LICENSE` | 이 프로젝트에 적용되는 GNU General Public License v3.0(GPLv3) 라이선스 전문입니다. |
| `NOTICE` | 업스트림 `MorpheApp/morphe-patches`의 GPLv3 Section 7c(프로젝트명·브랜딩 혼동 금지) 준수 고지문입니다. |
| `.gitignore` | `.gradle/`, `build/`, `bin/`, `work/`, `dist/`, 생성된 `libwgproxy.so`, 서명 키, `.conf` 파일 등 민감하거나 자동 생성되는 파일이 커밋되지 않도록 제외합니다. |

---

## 2. `native-wgproxy/` — Go 유저스페이스 WireGuard 프록시 엔진

Android의 `VpnService`(커널 TUN)를 쓰지 않고 앱 프로세스 내부에서 직접 실행되는 Go(`CGO_ENABLED=0`) 네이티브 바이너리(`libwgproxy.so`) 소스입니다. `wireguard-go`와 `gVisor netstack`을 조합해 로컬 HTTP CONNECT 프록시로 동작합니다.

| 파일 | 역할 |
| --- | --- |
| `go.mod` / `go.sum` | Go 모듈 이름(`ytmwgproxy`), Go 버전(`1.27.5`), `wireguard-go`·`gVisor` 등 의존성 버전과 체크섬을 관리합니다. |
| `main.go` | 실행 진입점입니다. CLI 플래그(`-listen`, `-bootstrap-dns`, `-config`, `-verbose`)를 파싱하고, `stdin`으로 WireGuard `.conf`를 읽어 터널과 로컬 HTTP 프록시를 구동한 뒤 `READY <ip:port>`를 출력합니다. 이후 `stdin` 제어 파이프로 `REBIND`(네트워크 전환 재바인딩) 및 `STOP` 명령을 수신합니다. |
| `config.go` | 표준 WireGuard `.conf` 파일(UTF-8 BOM, 인라인 주석, 도메인 Endpoint, IPv4/IPv6, `PresharedKey`, `PersistentKeepalive` 등)을 파싱·검증하고 `wireguard-go` UAPI 설정 문자열로 변환합니다. |
| `tunnel.go` | `gVisor netstack`으로 유저스페이스 가상 네트워크(`CreateNetTUN`)를 생성하고 `wireguard-go` 디바이스를 올려 터널을 관리합니다. Wi-Fi ↔ 5G/LTE 전환 시 소켓 재바인딩 및 엔드포인트 재해석(`Rebind`) 로직을 담당합니다. |
| `proxy.go` | `127.0.0.1:<port>`에서 `Proxy-Authorization`(Basic 인증)을 검증한 뒤 HTTP `CONNECT` 및 일반 HTTP 요청을 WireGuard 터널(`tunnel.DialContext`)로 중계하는 로컬 프록시 서버입니다. |
| `android_bind.go` | Android SELinux 제한(`AF_NETLINK`, `IP_PKTINFO`, `SO_MARK` 차단)을 우회하기 위해 일반 UDP 소켓(`udp4`/`udp6`)만 사용하는 커스텀 `conn.Bind` 구현체(`androidUDPBind`)입니다. |
| `config_test.go` | Surfshark 등 표준 `.conf` 파싱, 키 검증, 기본값 적용을 검증하는 Go 단위 테스트입니다. |
| `tunnel_test.go` | `androidUDPBind` + `netstack` + 로컬 HTTP 프록시 간 종단간(End-to-End) 통신을 검증하는 통합 테스트입니다. |
| `build-android.sh` | Linux/macOS(및 GitHub Actions)에서 4개 Android ABI(`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`)용 `libwgproxy.so`를 크로스컴파일하는 셸 스크립트입니다. |
| `build-android.ps1` | Windows PowerShell 환경에서 4개 Android ABI용 `libwgproxy.so`를 크로스컴파일하는 스크립트입니다. |

---

## 3. `extensions/` — YouTube Music 내부 삽입용 Android 확장(Extension) 코드

패치 시 YouTube Music APK의 DEX에 주입되어 앱 런타임에서 실제로 실행되는 Java 코드입니다.

| 파일 | 역할 |
| --- | --- |
| `extensions/proguard-rules.pro` | 모든 Extension 모듈에 공통 적용되는 R8/ProGuard 규칙입니다. 바이트코드 패치에서만 호출되는 확장 클래스가 축소·난독화로 제거되지 않도록 보존합니다. |
| `extensions/wireguard/build.gradle.kts` | `extensions/wireguard.mpe` 확장 아티팩트 이름, Android 네임스페이스(`app.ytmwg.extension`), `:cronet-stub` 컴파일 전용 의존성을 정의합니다. |
| `extensions/wireguard/src/main/AndroidManifest.xml` | 확장 모듈 빌드용 최소 빈 매니페스트 파일입니다. |
| `.../extension/WireGuardHook.java` | YouTube Music 바이트코드에서 직접 호출되는 훅 진입점입니다. `Application.onCreate`/`MusicActivity.onCreate` 초기화, `CronetEngine.Builder.build()`/`buildExperimental()` 프록시 주입, `enableQuic(false)` 강제, `MorpheRequesterBridge` 연동을 담당합니다. |
| `.../extension/WireGuardEngine.java` | 네이티브 바이너리(`libwgproxy.so`) 프로세스의 실행·종료, 프로세스별 랜덤 프록시 인증 토큰 생성, `stdin` 설정 전달, `ConnectivityManager.NetworkCallback` 기반 네트워크 전환 감지 및 `REBIND` 전송, 로그 링버퍼 관리, 연결 테스트(YouTube CDN/GL/외부 IP)를 수행합니다. |
| `.../extension/WireGuardConfig.java` | WireGuard 활성화 여부, QUIC 비활성화, 폴백 허용, 상세 로그, 백그라운드 재생 유지 설정을 `SharedPreferences`에 저장하고, `.conf` 본문은 백업 제외 영역(`noBackupFilesDir/wg_profile.conf`)에 안전하게 저장·검증합니다. |
| `.../extension/KeepPlayingHook.java` | `Service.onTaskRemoved(Intent)` 선두에 삽입되는 훅입니다. 사용자가 옵션을 켠 경우 `true`를 반환해 최근 앱 목록에서 스와이프해도 백그라운드 음악 재생이 유지되게 합니다. |
| `.../extension/ui/WireGuardSettingsActivity.java` | 외부 XML 리소스나 AndroidX에 의존하지 않고 순수 Android Framework 뷰로 구성된 다크 테마 설정 화면입니다. 스위치 제어, `.conf` 파일 불러오기/붙여넣기, 구문 요약, 연결 테스트, 실시간 스크롤 로그 창, 배터리 최적화 경고 배너를 제공합니다. |

---

## 4. `cronet-stub/` — Cronet API 컴파일용 최소 스텁 모듈

YouTube Music APK 안에 이미 들어 있는 Chromium Cronet 프록시 API를 `extensions/wireguard`가 컴파일 타임에만 참조(`compileOnly`)할 수 있도록 제공하는 경량 Java 라이브러리입니다. 실제 APK에는 포함되지 않습니다.

| 파일 | 역할 |
| --- | --- |
| `cronet-stub/build.gradle.kts` | Java 11 호환 `java-library` 모듈로 구성하는 Gradle 빌드 파일입니다. |
| `.../org/chromium/net/CronetEngine.java` | `CronetEngine` 및 `CronetEngine.Builder.setProxyOptions(ProxyOptions)` 메서드 시그니처 스텁입니다. |
| `.../org/chromium/net/Proxy.java` | `Proxy.createHttpProxy(...)`와 `HttpConnectCallback` 콜백 인터페이스 시그니처 스텁입니다. |
| `.../org/chromium/net/ProxyOptions.java` | `ProxyOptions.fromProxyList(List)` 및 `fromProxyList(List, int)` 오버로드 시그니처 스텁입니다. |

---

## 5. `patches/` — 독립(Standalone) 빌드용 Morphe 패치 모듈

이 저장소 단독으로 `.mpp` 패치 번들을 빌드하거나 패치 구조를 테스트할 때 사용하는 Gradle 모듈입니다.

| 파일 | 역할 |
| --- | --- |
| `patches/build.gradle.kts` | 패치 번들 메타데이터(`patches.about`), `generatePatchesList` 태스크, D8 디슈거링 + AnimalSniffer 기반 Android API 호환성 검증(`checkAndroidApi`) 태스크를 정의합니다. |
| `.../music/wireguard/Constants.kt` | 독립 패치 빌드 시 사용하는 YouTube Music 패키지명, 서명 해시, 호환 앱 버전 목록(`COMPATIBILITY_YOUTUBE_MUSIC`)을 정의합니다. |
| `.../music/wireguard/Fingerprints.kt` | 바이트코드 패치 대상 메서드(`Application.onCreate`, `MusicActivity.onCreate`, `CronetEngine$Builder`, `ProxyOptions`, `enableQuic` 등)를 찾기 위한 Morphe Fingerprint 정의 모음입니다. |
| `.../music/wireguard/WireGuardProxyPatch.kt` | `WireGuard built-in proxy` 패치 본체입니다. Cronet 프록시/QUIC 훅 삽입, ABI별 `libwgproxy.so` APK 주입, `AndroidManifest.xml`에 설정 액티비티 등록 및 설정 메뉴 연결을 수행합니다. |
| `.../music/wireguard/KeepPlayingOnTaskRemovedPatch.kt` | `Keep playing on task removed` 패치 본체입니다. `AndroidManifest.xml`의 미디어·재생 서비스에 `android:stopWithTask="false"`를 적용하고, 앱 내 모든 `Service.onTaskRemoved(Intent)` 메서드에 `KeepPlayingHook`을 주입합니다. |
| `.../util/PatchListGenerator.kt` | 빌드된 패치 JAR을 읽어 루트의 `patches-list.json` 파일을 자동 생성하는 유틸리티입니다. |

---

## 6. `scripts/` 및 `scripts/overlay/` — 올인원 번들 빌드 파이프라인

실제 배포되는 올인원 `.mpp` 번들은 업스트림 `MorpheApp/morphe-patches`를 클론한 뒤 이 저장소의 WireGuard/KeepPlaying 코드를 **오버레이(덮어쓰기)**하여 하나로 합쳐 빌드합니다.

| 파일 | 역할 |
| --- | --- |
| `scripts/build-allinone.sh` | Linux/macOS 및 GitHub Actions용 올인원 빌드 스크립트입니다. Go 테스트 및 4-ABI 크로스컴파일 → 업스트림 `morphe-patches` 태그 클론 → `extensions/wireguard` 및 `scripts/overlay/*.kt` 복사·등록 → 원본 아이콘 기본값 적용 → `.mpp` 빌드 및 `dist/` 출력과 SHA-256 생성을 자동화합니다. |
| `scripts/build-allinone.ps1` | Windows PowerShell 환경에서 동일한 올인원 `.mpp` 빌드를 수행하는 스크립트입니다. |
| `scripts/overlay/Fingerprints.kt` | 올인원 빌드 시 업스트림 패키지 구조(`app.morphe.patches.music.misc.wireguard`)에 맞춰 투입되는 최신 Fingerprint 정의입니다. `WgBuildCronetFingerprint`, `WgMainCronetEngineFingerprint` 등 Requester 브리지 연계 훅을 포함합니다. |
| `scripts/overlay/WireGuardProxyPatch.kt` | 업스트림 `sharedExtensionPatch`, `COMPATIBILITY_YOUTUBE_MUSIC`, 패키지 클론 설정 등과 연동되는 올인원용 `WireGuard built-in proxy` 패치 본체입니다. |
| `scripts/overlay/KeepPlayingOnTaskRemovedPatch.kt` | 업스트림의 `COMPATIBILITY_YOUTUBE_MUSIC`을 직접 참조하도록 맞춘 올인원용 `Keep playing on task removed` 패치 본체입니다. |

> **참고 (`patches/` vs `scripts/overlay/`):** `patches/`는 이 저장소 단독 빌드용이고, 실제 릴리스되는 올인원 `.mpp` 번들은 업스트림 `morphe-patches` API와 최신 호환 버전 목록을 그대로 공유하는 `scripts/overlay/` 소스를 기준으로 빌드됩니다.

---

## 7. `.github/workflows/` — GitHub Actions 자동화

| 파일 | 역할 |
| --- | --- |
| `.github/workflows/ci.yml` | `main` 브랜치 푸시·PR 시(문서 변경 제외) Go 단위 테스트(`go test -v ./...`)와 셸 스크립트 문법 검사(`bash -n`)를 실행합니다. 릴리스 워크플로의 선행 검증(`workflow_call`)으로도 호출됩니다. |
| `.github/workflows/auto-sync-upstream.yml` | 6시간마다(`17 */6 * * *` UTC) 업스트림 `MorpheApp/morphe-patches`의 최신 정식 릴리스 태그를 확인하고, 아직 배포되지 않은 새 버전이 있으면 `release-allinone.yml`을 자동 호출합니다. |
| `.github/workflows/release-allinone.yml` | `ci.yml` 통과 후 Go 프록시 크로스컴파일, Android SDK(API 37) 기반 올인원 `.mpp` 빌드, 워크플로 아티팩트 업로드, GitHub Release 발행(SHA-256 포함), 루트 `patches-bundle.json` 자동 커밋·푸시까지 수행합니다. |

---

## 8. `gradle/` 및 `docs/`

### `gradle/`
| 파일 | 역할 |
| --- | --- |
| `gradle/libs.versions.toml` | Gradle 버전 카탈로그입니다. `morphe-patcher`, `smali`, `gson`, `animalsniffer`, Android API 시그니처(`gummy-bears`) 버전을 중앙 관리합니다. |
| `gradle/wrapper/gradle-wrapper.jar` | Gradle Wrapper 실행에 필요한 런타임 JAR입니다. |
| `gradle/wrapper/gradle-wrapper.properties` | 프로젝트가 사용할 Gradle 배포판 버전 및 다운로드 URL을 지정합니다. |

### `docs/`
| 파일 | 역할 |
| --- | --- |
| `docs/ARCHITECTURE.md` | `VpnService` 미사용 구조, 오버레이 빌드, 바이트코드 훅, 네트워크 로밍(`REBIND`), 보안 설계, GitHub Actions 흐름을 상세히 설명하는 아키텍처 문서입니다. |
| `docs/BUILD_AND_RELEASE.md` | 로컬 빌드 환경 구성, 업스트림 툴체인 버전, GitHub Actions 권한·릴리스 실행 방법을 정리한 개발자 가이드입니다. |
| `docs/PROJECT_STRUCTURE.md` | 현재 보고 있는 문서로, 저장소의 모든 폴더와 파일의 역할을 정리합니다. |

---

## 9. 자동 생성 및 로컬 작업 디렉터리 (Git 추적 제외)

로컬에서 빌드하거나 Git을 사용하면 아래 폴더들이 생성될 수 있으며, `.gitignore`에 의해 저장소에는 포함되지 않습니다.

* `.git/` — Git 버전 관리 메타데이터
* `.gradle/` — Gradle 로컬 캐시
* `build/`, `patches/build/`, `cronet-stub/bin/`, `patches/bin/` — Gradle 및 IDE 컴파일 산출물
* `work/` — `build-allinone` 실행 시 업스트림 `morphe-patches`를 임시 클론·빌드하는 작업 공간
* `dist/` — 최종 빌드된 `ytm-wireguard-allinone-*.mpp` 번들과 `SHA256SUMS.txt` 출력 경로
* `patches/src/main/resources/wgproxy/` — Go 크로스컴파일로 생성된 4개 ABI별 `libwgproxy.so` 바이너리 저장 경로

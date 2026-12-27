# 프로젝트 폴더 및 파일 구조 안내

이 문서는 `ytm-wireguard-patches` 저장소의 모든 폴더와 파일이 어떤 역할을 하는지 한눈에 파악할 수 있도록 정리한 안내서입니다.

* 내부 동작 원리: [ARCHITECTURE.md](ARCHITECTURE.md)
* 빌드 및 릴리스 절차: [BUILD_AND_RELEASE.md](BUILD_AND_RELEASE.md)

---

## 한눈에 보는 디렉터리 구조

```text
ytm-wireguard-patches/
├── .github/workflows/          # GitHub Actions CI, 업스트림 자동 감지, 올인원 릴리스 파이프라인
├── cronet-stub/                # Cronet 프록시 API 컴파일 검증용 최소 Java 스텁
├── docs/                       # 아키텍처, 빌드/릴리스, 프로젝트 구조 문서
├── extensions/                 # YouTube Music APK 내부에 삽입되는 Java 확장(Extension) 코드 및 단위 테스트
│   └── wireguard/
├── native-wgproxy/             # Android VpnService 없이 동작하는 Go 유저스페이스 WireGuard 프록시
├── scripts/                    # 올인원 .mpp 빌드·검증 스크립트 및 단일 패치 소스(overlay)
│   └── overlay/                # 업스트림 Morphe 패치에 통합되는 단일 Kotlin 패치 소스
├── patches-bundle.json         # Morphe Manager 원격 소스(Remote Source)용 최신 번들 메타데이터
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
| `patches-bundle.json` | Morphe Manager에서 이 저장소를 원격 소스(Remote Source)로 구독할 때 읽어가는 메타데이터입니다. 최신 릴리스 버전, 설명, `.mpp` 다운로드 URL이 담기며 릴리스 워크플로가 자동 갱신합니다. |
| `LICENSE` | 이 프로젝트에 적용되는 GNU General Public License v3.0(GPLv3) 라이선스 전문입니다. |
| `NOTICE` | 업스트림 `MorpheApp/morphe-patches`의 GPLv3 Section 7c(프로젝트명·브랜딩 혼동 금지) 준수 고지문입니다. |
| `.gitignore` | `.gradle/`, `build/`, `bin/`, `work/`, `dist/`, 서명 키, `.conf` 파일 등 민감하거나 자동 생성되는 파일이 커밋되지 않도록 제외합니다. |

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
| `build-android.sh` | Linux/macOS(및 GitHub Actions)에서 4개 Android ABI(`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`)용 `libwgproxy.so`를 `work/wgproxy/`로 크로스컴파일하는 셸 스크립트입니다. |
| `build-android.ps1` | Windows PowerShell 환경에서 4개 Android ABI용 `libwgproxy.so`를 크로스컴파일하는 스크립트입니다. |

---

## 3. `extensions/` — YouTube Music 내부 삽입용 Android 확장(Extension) 코드

패치 시 YouTube Music APK의 DEX에 주입되어 앱 런타임에서 실제로 실행되는 Java 코드와 JVM 단위 테스트입니다.

| 파일 | 역할 |
| --- | --- |
| `extensions/wireguard/src/main/AndroidManifest.xml` | 확장 모듈 빌드용 최소 빈 매니페스트 파일입니다. |
| `.../extension/WireGuardHook.java` | YouTube Music 바이트코드에서 직접 호출되는 훅 진입점입니다. `Application.onCreate`/`MusicActivity.onCreate` 초기화, `CronetEngine.Builder.build()`/`buildExperimental()` 프록시 주입, `enableQuic(false)` 강제, `MorpheRequesterBridge` 연동을 담당합니다. |
| `.../extension/WireGuardEngine.java` | 네이티브 바이너리(`libwgproxy.so`) 프로세스의 실행·종료, 프로세스별 랜덤 프록시 인증 토큰 생성, `stdin` 설정 전달 및 `REBIND` 전송을 담당하는 엔진 코어입니다. |
| `.../extension/WireGuardLogger.java` | 엔진 및 네이티브 프로세스 로그를 최대 300줄까지 보관하고 `logcat`에 미러링하는 스레드 안전 로그 링버퍼입니다. |
| `.../extension/NetworkRoamingMonitor.java` | `ConnectivityManager.NetworkCallback` 기반 네트워크 전환/IP 변경 감지(디바운스 포함)와 시스템 DNS 서버 수집을 담당합니다. |
| `.../extension/WireGuardConnectionTester.java` | 로컬 HTTP CONNECT 프록시를 경유해 YouTube CDN 접속 IP(`redirector.googlevideo.com`), YouTube Music 인식 국가(`GL`), 일반 외부 IP(`ipwho.is`/`api.ipify.org`)를 비교 측정하는 연결 테스터입니다. |
| `.../extension/WireGuardConfig.java` | WireGuard 활성화 여부, QUIC 비활성화, 폴백 허용, 상세 로그, 백그라운드 재생 유지 설정을 `SharedPreferences`에 저장하고, `.conf` 본문은 백업 제외 영역(`noBackupFilesDir/wg_profile.conf`)에 안전하게 저장·검증합니다. |
| `.../extension/KeepPlayingHook.java` | `Service.onTaskRemoved(Intent)` 선두에 삽입되는 훅입니다. 사용자가 옵션을 켠 경우 `true`를 반환해 최근 앱 목록에서 스와이프해도 백그라운드 음악 재생이 유지되게 합니다. |
| `.../extension/ui/SettingsUiKit.java` | 다크 테마 색상 팔레트, 카드/버튼/구분선 팩토리, 정원형 썸(`CircleThumbDrawable`)과 슬림 트랙을 적용한 모던 커스텀 스위치 빌더를 제공합니다. |
| `.../extension/ui/WireGuardSettingsActivity.java` | 외부 XML 리소스나 AndroidX에 의존하지 않고 순수 Android Framework 뷰로 구성된 설정 화면 액티비티입니다. `.conf` 파일 불러오기/붙여넣기, 구문 요약, 연결 테스트, 실시간 스크롤 로그 창, 배터리 최적화 경고 배너를 제공합니다. |
| `src/test/java/.../WireGuardConfigTest.java` | `WireGuardConfig.validate()` 및 `WireGuardConnectionTester` 파싱 헬퍼를 검증하는 순수 JVM 단위 테스트입니다. |

---

## 4. `cronet-stub/` — Cronet API 컴파일 검증용 최소 스텁

YouTube Music APK 안에 이미 들어 있는 Chromium Cronet 프록시 API를 CI(`scripts/verify-extension.sh`)에서 컴파일 타임에만 참조할 수 있도록 제공하는 경량 Java 스텁입니다. 실제 APK에는 포함되지 않습니다.

| 파일 | 역할 |
| --- | --- |
| `.../org/chromium/net/CronetEngine.java` | `CronetEngine` 및 `CronetEngine.Builder.setProxyOptions(ProxyOptions)` 메서드 시그니처 스텁입니다. |
| `.../org/chromium/net/Proxy.java` | `Proxy.createHttpProxy(...)`와 `HttpConnectCallback` 콜백 인터페이스 시그니처 스텁입니다. |
| `.../org/chromium/net/ProxyOptions.java` | `ProxyOptions.fromProxyList(List)` 및 `fromProxyList(List, int)` 오버로드 시그니처 스텁입니다. |

---

## 5. `scripts/` 및 `scripts/overlay/` — 올인원 번들 빌드·검증 파이프라인

실제 배포되는 올인원 `.mpp` 번들은 업스트림 `MorpheApp/morphe-patches`를 클론한 뒤 이 저장소의 단일 패치 소스(`scripts/overlay/`)와 확장 코드(`extensions/wireguard/`)를 **오버레이**하여 하나로 합쳐 빌드합니다.

| 파일 | 역할 |
| --- | --- |
| `scripts/build-allinone.sh` | Linux/macOS 및 GitHub Actions용 올인원 빌드 스크립트입니다. Go 테스트 및 4-ABI 크로스컴파일 → 업스트림 `morphe-patches` 태그 클론 → `extensions/wireguard` 및 `scripts/overlay/*.kt` 복사·등록 → 원본 아이콘 기본값 적용 → `.mpp` 빌드 및 `dist/` 출력과 SHA-256 생성을 자동화합니다. |
| `scripts/build-allinone.ps1` | Windows PowerShell 환경에서 동일한 올인원 `.mpp` 빌드를 수행하는 스크립트입니다. |
| `scripts/verify-extension.sh` | CI 및 로컬 환경에서 `cronet-stub`과 `extensions/wireguard` 전체 Java 소스를 Android SDK 기준으로 컴파일 검증하고 `WireGuardConfigTest` 단위 테스트를 실행합니다. |
| `scripts/overlay/Fingerprints.kt` | 업스트림 패키지 구조(`app.morphe.patches.music.misc.wireguard`)에 맞춰 투입되는 단일 Fingerprint 정의입니다. `WgBuildCronetFingerprint`, `WgMainCronetEngineFingerprint` 등 Requester 브리지 연계 훅을 포함합니다. |
| `scripts/overlay/WireGuardProxyPatch.kt` | 업스트림 `sharedExtensionPatch`, `COMPATIBILITY_YOUTUBE_MUSIC`, 패키지 클론 설정 등과 연동되는 `WireGuard built-in proxy` 패치 본체입니다. |
| `scripts/overlay/KeepPlayingOnTaskRemovedPatch.kt` | 업스트림의 `COMPATIBILITY_YOUTUBE_MUSIC`을 직접 참조하는 `Keep playing on task removed` 패치 본체입니다. |

---

## 6. `.github/workflows/` — GitHub Actions 자동화

| 파일 | 역할 |
| --- | --- |
| `.github/workflows/ci.yml` | `main` 브랜치 푸시·PR 시(문서 변경 제외) Go 단위 테스트(`go test -v ./...`), Java 확장 컴파일 검증 및 `WireGuardConfigTest` 실행(`scripts/verify-extension.sh`), 셸 스크립트 문법 검사(`bash -n`)를 실행합니다. 릴리스 워크플로의 선행 검증(`workflow_call`)으로도 호출됩니다. |
| `.github/workflows/auto-sync-upstream.yml` | 6시간마다(`17 */6 * * *` UTC) 업스트림 `MorpheApp/morphe-patches`의 최신 정식 릴리스 태그를 확인하고, 아직 배포되지 않은 새 버전이 있으면 `release-allinone.yml`을 자동 호출합니다. |
| `.github/workflows/release-allinone.yml` | `ci.yml` 통과 후 Go 프록시 크로스컴파일, Android SDK(API 37) 기반 올인원 `.mpp` 빌드, 워크플로 아티팩트 업로드, GitHub Release 발행(SHA-256 포함), 루트 `patches-bundle.json` 자동 커밋·푸시까지 수행합니다. |

---

## 7. `docs/`

| 파일 | 역할 |
| --- | --- |
| `docs/ARCHITECTURE.md` | `VpnService` 미사용 구조, 오버레이 빌드, 바이트코드 훅, 네트워크 로밍(`REBIND`), 보안 설계, GitHub Actions 흐름을 상세히 설명하는 아키텍처 문서입니다. |
| `docs/BUILD_AND_RELEASE.md` | 로컬 빌드 환경 구성, 업스트림 툴체인 버전, GitHub Actions 권한·릴리스 실행 방법을 정리한 개발자 가이드입니다. |
| `docs/PROJECT_STRUCTURE.md` | 현재 보고 있는 문서로, 저장소의 모든 폴더와 파일의 역할을 정리합니다. |

---

## 8. 자동 생성 및 로컬 작업 디렉터리 (Git 추적 제외)

로컬에서 빌드하거나 Git을 사용하면 아래 폴더들이 생성될 수 있으며, `.gitignore`에 의해 저장소에는 포함되지 않습니다.

* `.git/` — Git 버전 관리 메타데이터
* `work/` — `build-allinone` 실행 시 Go 크로스컴파일 산출물(`work/wgproxy/`)과 업스트림 `morphe-patches` 임시 클론·빌드 작업 공간
* `dist/` — 최종 빌드된 `ytm-wireguard-allinone-*.mpp` 번들과 `SHA256SUMS.txt` 출력 경로

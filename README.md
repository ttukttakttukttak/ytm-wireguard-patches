# ytm-wireguard-patches

[![Latest Release](https://img.shields.io/github/v/release/ttukttakttukttak/ytm-wireguard-patches?label=release)](https://github.com/ttukttakttukttak/ytm-wireguard-patches/releases)
[![CI](https://github.com/ttukttakttukttak/ytm-wireguard-patches/actions/workflows/ci.yml/badge.svg)](https://github.com/ttukttakttukttak/ytm-wireguard-patches/actions/workflows/ci.yml)
[![License: GPLv3](https://img.shields.io/badge/license-GPLv3-blue.svg)](LICENSE)

YouTube Music에 유저스페이스 WireGuard 프록시(`wireguard-go` + `gVisor netstack`)와 최근 앱 종료 시 백그라운드 재생 유지(삼성뮤직 방식) 기능을 내장하는 Morphe Manager 호환 올인원 패치 번들입니다.

Android `VpnService`(시스템 VPN 슬롯)를 사용하지 않고 앱 내부에서 인증된 로컬 HTTP CONNECT 프록시를 실행하여 YouTube Music의 Cronet 통신을 WireGuard 터널로 라우팅합니다.

> 참고: 이 저장소는 독립 배포 프로젝트이며, [MorpheApp/morphe-patches](https://github.com/MorpheApp/morphe-patches) `v2.8.0`을 기반으로 빌드됩니다. (`NOTICE` GPLv3 Section 7c 준수)

---

## 지원 YouTube Music 버전

패키지명: `com.google.android.apps.youtube.music`

* 권장 안정 버전: `9.35.54` (minSdk 26)
* 기타 안정 버전: `9.15.51` (minSdk 26)
* 실험 버전: `9.44.56` (minSdk 26), `9.50.51`, `9.51.51` (minSdk 28)

> [!IMPORTANT]
> **v2.8.0 MicroG 변경 안내:** 업스트림 `v2.8.0`부터 `GmsCore support` 패치는 **Morphe MicroG 8.0**(`app.morphe.android.gms`)을 사용합니다. 이전 버전 MicroG/GmsCore를 사용 중이라면 기기에서 Morphe MicroG 8.0으로 업데이트하세요.

---

## 주요 기능

### 1. 내장 WireGuard 프록시 (`WireGuard built-in proxy`)

* **시스템 VPN 미사용:** 상단바 VPN 아이콘이 뜨지 않으며, AdGuard·유니콘프로 등 다른 로컬 VPN·필터 앱과 동시 사용 가능합니다. (해당 앱에서 YouTube Music 필터링 제외 권장)
* **Android SELinux 대응:** `AF_NETLINK` / `IP_PKTINFO` / `SO_MARK` 없이 일반 UDP 소켓(`androidUDPBind`)만 사용해 Android 17(API 37) 포함 모든 기기에서 동작합니다.
* **Wi-Fi ↔ 5G/LTE 자동 재바인딩:** `ConnectivityManager.NetworkCallback`으로 네트워크 전환·IP 변경·신호 복구를 감지해 프록시 포트를 유지한 채 UDP 소켓 재바인딩, 엔드포인트 재해석, 핸드셰이크 갱신을 자동 수행합니다.
* **Requester 브리지 (IP 일치):** `CronetEngine.Builder.build()` / `buildExperimental()` 훅과 `CronetTransport` 브리지로 `SpoofVideoStreams` 스트림 URL 발급과 음원 재생의 출구 IP를 동일하게 유지해 403/1초 끊김을 방지합니다.
* **표준 WireGuard `.conf` 직접 지원:** 도메인(Hostname) Endpoint(`jp-tok.prod.surfshark.com:51820` 등), 숫자 IP, IPv4/IPv6/듀얼스택, `PresharedKey`, `PersistentKeepalive = off`, UTF-8 BOM을 지원합니다.
* **보안 설계:** 프로세스별 랜덤 `Proxy-Authorization` 토큰 생성, `noBackupFilesDir` 원자적 저장(백업 제외), `stdin` 설정 전달, 설정 액티비티 `android:exported="false"` + 명시적 인텐트를 적용했습니다.
* **QUIC 자동 비활성화:** WireGuard 활성화 시 Cronet UDP QUIC을 차단해 프록시 우회·끊김을 방지합니다.
* **내장 설정 UI & IP·국가 확인:**
  * 경로: YouTube Music → 프로필 → 설정 → WireGuard VPN
  * Morphe 인앱 테마(AMOLED Black `#000000`, 커스텀 다크 색, 라이트 모드) 자동 연동 (휴대폰 시스템 테마와 무관)
  * Morphe 설정창과 통일된 슬림 트랙·원형 썸 커스텀 스위치 및 고대비 설정 검증 요약
  * `.conf` 파일 불러오기, 클립보드 붙여넣기, 로컬 VPN·필터 앱 제외 안내
  * 고정 높이(`240dp`) 스크롤 로그 창(로컬 시간대/KST, 복사·지우기·새로고침) 및 배터리 최적화 경고 배너
  * 연결 테스트 버튼으로 YouTube CDN 접속 IP·노드(`redirector.googlevideo.com/report_mapping`), YouTube Music 인식 국가(`GL`), 일반 외부 IP(`ipwho.is`)를 한 번에 비교 표시

### 2. 최근 앱 종료 시 백그라운드 재생 유지 (`Keep playing on task removed`)

* 최근 앱 목록에서 YouTube Music을 위로 밀어 지워도 백그라운드 재생과 WireGuard 프록시가 끊기지 않습니다.
* 미디어·재생 관련 `<service>`에 `android:stopWithTask="false"`를 설정하고 앱 내 모든 `Service.onTaskRemoved(Intent)`를 후킹합니다.
* YouTube Music → 설정 → WireGuard VPN에서 토글 가능(기본 ON, 재시작 없이 즉시 반영).
* 삼성 One UI 환경에서는 앱 정보 → 배터리 → `제한 없음` 설정을 권장합니다.

### 3. 원본 아이콘 기본 유지

* `Custom branding` 기본 아이콘 스타일을 `original`로 설정해 패치 직후 원본 YouTube Music 아이콘이 적용됩니다. (앱 내 설정에서 변경 가능)

---

## 다운로드 및 적용 방법 (Morphe Manager)

> Morphe Manager는 이미 패치·재서명된 APK에 추가 패치를 허용하지 않으므로, 순정 YouTube Music APK에 올인원 번들을 한 번에 적용하세요.

### 방법 A: GitHub 원격 소스 구독 (권장)

1. Morphe Manager → Sources → `+` → Remote에서 아래 저장소 주소를 그대로 추가합니다.
   ```
   https://github.com/ttukttakttukttak/ytm-wireguard-patches
   ```
   * 정식판은 `main` 브랜치, 프리릴리즈(`-dev`)는 `dev` 브랜치로 자동 분리됩니다. 프리릴리즈를 사용하려면 `YTM WireGuard Patches` 소스 설정에서 `Pre-release` 토글을 켠 뒤 새로고침하세요.
2. 순정 YouTube Music `9.35.54` APK를 선택해 패치합니다.

### 방법 B: 로컬 `.mpp` 파일 적용

1. [Releases](https://github.com/ttukttakttukttak/ytm-wireguard-patches/releases)에서 최신 `ytm-wireguard-allinone-<version>.mpp`를 내려받습니다.
2. Morphe Manager → Sources에서 기존 소스를 해제하고 Local로 해당 파일(`YTM WireGuard Patches`)을 추가·선택합니다.
3. 순정 YouTube Music `9.35.54` APK를 선택해 패치합니다.
   * `WireGuard built-in proxy`, `Keep playing on task removed`가 기본 선택되어 함께 적용됩니다.
   * 업스트림 `Network proxy` 패치는 중복 활성화하지 마세요.
4. 패치된 APK를 설치합니다.

---

## 앱 내 사용 방법 (Surfshark `.conf` 기준)

1. Surfshark 웹사이트(VPN → 수동 설정 → WireGuard → 키 쌍 생성 → 국가 선택)에서 `.conf` 파일을 다운로드합니다.
2. YouTube Music → 우측 상단 프로필 → 설정 → 상단 `WireGuard VPN` 메뉴로 이동합니다.
3. `.conf 불러오기`(또는 붙여넣기)로 설정을 입력합니다.
4. `WireGuard 프록시 사용` 스위치를 켭니다.
5. `저장 및 연결 테스트 (해외 IP 확인)` 버튼으로 YouTube CDN 노드 및 국가(`GL`)가 정상 출력되는지 확인합니다.
6. `저장 후 YouTube Music 재시작`을 누릅니다.

---

## 알려진 한계

* Cronet을 통하지 않는 별도 프로세스(MicroG 로그인/인증 토큰)나 WebView/Cast 트래픽은 앱 내부 프록시 범위에 포함되지 않습니다. (곡 재생·탐색·API 트래픽은 터널 경유)
* Wi-Fi ↔ 모바일 데이터 전환 시 자동 재바인딩이 동작하지만, 전환 직전 진행 중이던 TCP 스트림은 재연결에 1~2초 정도 버퍼링이 생길 수 있습니다.
* YouTube와 YouTube Music 두 앱에서 동시에 같은 WireGuard 개인키를 사용하면 서버 측 endpoint 로밍이 충돌할 수 있으므로, 동시 사용 시 별도 키 쌍을 발급해 사용하세요.

---

## 변경 이력 (Changelog)

전체 버전별 변경 이력은 [CHANGELOG.md](CHANGELOG.md)에서도 확인할 수 있습니다.

* `2.8.1` — Morphe 인앱 테마(AMOLED Black/커스텀 다크/라이트) 자동 연동 및 라이트 모드 색 반전 수정, Morphe 스타일 스위치·상태 텍스트 시인성 개선, 로컬 VPN·필터 앱 제외 안내 추가, Java 확장 모듈화 및 CI 검증 강화, `dev` 프리릴리즈 브랜치·`CHANGELOG.md` 자동 갱신 적용
* `2.8.0` — 업스트림 `v2.8.0`(`8a75ee32c0db`, API 37, Patcher `v2.9.0`, Patches Library `v2.5.0-dev.4`, Gradle Plugin `v2.3.1`) 업그레이드, Morphe MicroG 8.0(`app.morphe.android.gms`) 적용, YouTube Music `9.51.51`(실험) 지원, Go `1.27.5` 업데이트, Maven Central 빌드 전환, `NOTICE` 준수 번들명·파일명 정리, GitHub Actions 최신 Node 24 버전 업데이트

<details>
<summary>GitHub 공개 배포 이전 로컬 개발 이력 (1.0.0 ~ 2.7.0-dev.6)</summary>

* `2.7.0-dev.6` — 업스트림 `v2.7.0-dev.6`(`68b06d066458`) 업그레이드, YouTube Music `9.35.54` 권장
* `2.6.0-dev.4-r2` — `Requester`(`SpoofVideoStreams`) → `CronetTransport` 브리지 및 `build()` / `enableQuic(false)` 적용, IPv4 전용 gVisor `netstack` 고정
* `2.5.0-r3 ~ r5` — 로컬 시간대(KST) 로그, 고정 높이 스크롤 로그 창(복사·지우기·새로고침), 배터리 최적화 경고 배너
* `2.5.0-r2` — Wi-Fi ↔ 5G/LTE 자동 UDP 소켓 재바인딩 및 엔드포인트 재해석(`NetworkCallback` + `REBIND`)
* `2.5.0` — 원본 아이콘 기본값, 고대비 스위치, YouTube CDN/GL/외부 IP 비교 테스터
* `2.5.0-dev.8` — `Keep playing on task removed` 패치 추가
* `2.4.0 ~ 2.4.0-r3` — Android SELinux 대응 `androidUDPBind`, Android 14~17 명시적 인텐트 전환, 올인원 통합 초기 구현
* `1.0.0 ~ 1.0.2` — Go 유저스페이스 WireGuard 프록시(`native-wgproxy`) 및 지연 로딩 훅 최초 구현

</details>

---

## 아키텍처 및 개발자 문서

* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — `VpnService` 없이 동작하는 내부 구조, 오버레이 빌드·바이트코드 훅, 로밍·보안 원리, GitHub Actions 워크플로 해설
* [docs/BUILD_AND_RELEASE.md](docs/BUILD_AND_RELEASE.md) — 로컬 빌드 방법 및 GitHub Actions 자동 릴리스 설정 가이드
* [docs/MORPHE_SOURCE_AND_CHANGELOG.md](docs/MORPHE_SOURCE_AND_CHANGELOG.md) — Morphe 원격 소스 등록, `main`/`dev` 브랜치 구조, `CHANGELOG.md` 타임라인 자동 갱신 및 트러블슈팅
* [docs/PROJECT_STRUCTURE.md](docs/PROJECT_STRUCTURE.md) — 저장소 폴더 및 주요 파일 구조 안내

---

## 라이선스 및 고지

* 이 프로젝트는 [GNU General Public License v3.0](LICENSE)으로 배포되며, 업스트림 [MorpheApp/morphe-patches](https://github.com/MorpheApp/morphe-patches)의 GPLv3 Section 7 추가 조건을 따릅니다. 자세한 내용은 [NOTICE](NOTICE)를 참고하세요.
* 유저스페이스 WireGuard 프록시 설계는 `seo-rii/morphe-wireguard-patches`, `golang.zx2c4.com/wireguard`, `gvisor.dev/gvisor`를 기반으로 합니다.

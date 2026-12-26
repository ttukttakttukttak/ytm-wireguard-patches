# 아키텍처 및 워크플로 동작 원리

이 문서는 `ytm-wireguard-patches`가 Android `VpnService` 없이 YouTube Music 내부에서 WireGuard 프록시를 실행하고, 최근 앱 제거 시 재생을 유지하며, GitHub Actions로 `.mpp` 번들을 자동 빌드·릴리스하는 전체 원리를 정리한 기술 문서입니다.

빌드·실행 절차는 [BUILD_AND_RELEASE.md](BUILD_AND_RELEASE.md)를 참고하세요.

---

## 1. 핵심 원리: 왜 `VpnService`가 필요 없는가

일반 VPN 앱은 Android `VpnService`를 통해 OS 커널 수준의 TUN 인터페이스를 만듭니다. 이 방식은 시스템에 VPN 슬롯이 하나뿐이라 AdGuard 같은 다른 VPN 앱과 동시 사용이 불가능하고, 상단바에 항상 VPN 아이콘이 표시됩니다.

이 프로젝트는 OS 전체 트래픽을 건드리는 대신 **YouTube Music 앱 내부 통신(Cronet)** 만 가로채어, 같은 앱 샌드박스에서 띄운 Go 기반 유저스페이스 프록시 프로세스(`libwgproxy.so`)로 전달합니다.

* 일반 VPN 앱: 앱 → Android 커널 TUN (`VpnService`) → WireGuard 암호화 → VPN 서버
* 이 프로젝트: YouTube Music (Cronet) → `127.0.0.1:<port>` 인증 HTTP CONNECT → `libwgproxy.so` (`gVisor netstack` + `wireguard-go`) → 일반 UDP 소켓 → WireGuard 서버

```mermaid
---
config:
  flowchart:
    padding: 20
    wrappingWidth: 320
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "13px"
---
flowchart TD
    subgraph Build["1. 빌드·패치 계층 (오버레이)"]
        GO["native-wgproxy<br/>(Go 1.27.5, 4 ABI)"]
        UP["MorpheApp/<br/>morphe-patches v2.8.0"]
        OV["scripts/overlay/*.kt<br/>+ extensions/wireguard"]
        MPP["ytm-wireguard-<br/>allinone-2.8.0.mpp"]
        GO --> MPP
        UP --> MPP
        OV --> MPP
    end

    subgraph App["2. YouTube Music 프로세스 (Java/Kotlin)"]
        HOOK["WireGuardHook<br/>(바이트코드 훅)"]
        BRIDGE["MorpheRequesterBridge<br/>(IP 일치 브리지)"]
        CRONET["CronetEngine<br/>(CONNECT, QUIC OFF)"]
        ENG["WireGuardEngine<br/>(프로세스·로밍·테스트)"]
        KP["KeepPlayingHook<br/>(onTaskRemoved 유지)"]
        HOOK --> CRONET
        HOOK --> BRIDGE
        BRIDGE --> CRONET
        HOOK --> ENG
    end

    subgraph Native["3. 자식 프로세스 (libwgproxy.so)"]
        PROXY["HTTPProxy (127.0.0.1:0)<br/>Basic Auth"]
        NETSTACK["gVisor netstack<br/>(유저스페이스 TCP/IP)"]
        WG["wireguard-go +<br/>androidUDPBind"]
        PROXY --> NETSTACK
        NETSTACK --> WG
    end

    EXT["WireGuard 서버<br/>(Surfshark / 자체 구축)"]
    CDN["YouTube / Google CDN"]

    MPP -- "Morphe Manager 패치" --> App
    ENG -- "stdin 제어 파이프" --> PROXY
    CRONET -- "HTTP CONNECT + Auth" --> PROXY
    WG -- "암호화 UDP 패킷" --> EXT
    EXT --> CDN
```

---

## 2. 빌드 및 패치 파이프라인 원리

이 저장소는 업스트림 `morphe-patches`를 직접 포크해서 매번 병합 충돌을 해결하지 않고, **오버레이(Overlay) 빌드 방식**을 사용합니다.

```mermaid
---
config:
  flowchart:
    padding: 20
    wrappingWidth: 320
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "13px"
---
flowchart LR
    A["go test -v ./..."] --> B["CGO_ENABLED=0 빌드<br/>4 ABI libwgproxy.so"]
    C["morphe-patches<br/>shallow clone (v2.8.0)"] --> D["오버레이 주입<br/>ext + wgproxy + *.kt"]
    B --> D
    D --> E["proguard 보존 규칙<br/>기본 아이콘 original"]
    E --> F[":patches:buildAndroid<br/>(Maven / API 37)"]
    F --> G["단일 .mpp 복사<br/>필수 엔트리 6종 검증"]
```

### 2.1 왜 Go 실행 파일 이름이 `libwgproxy.so`인가

Android 10 이상에서는 보안 정책(W^X 및 SELinux `noexec`) 때문에 앱이 `filesDir`나 `assets`에 풀어서 둔 일반 바이너리를 `execve()`로 실행할 수 없습니다.

이를 우회하기 위해 다음과 같은 Android 표준 패키징 규칙을 활용합니다.

* Go로 컴파일한 정적 바이너리(`CGO_ENABLED=0`, 실제 공유 라이브러리가 아닌 Linux ELF 실행 파일)의 이름을 `libwgproxy.so`로 지정합니다.
* APK 내부의 `lib/<abi>/libwgproxy.so` 경로에 넣고, `AndroidManifest.xml`에 `android:extractNativeLibs="true"`를 설정합니다.
* 앱 설치 시 Android 패키지 인스톨러가 이 파일을 실행 권한이 허용되는 `nativeLibraryDir`로 자동 추출하므로, `ProcessBuilder`로 정상 실행할 수 있습니다.

### 2.2 APK 패치 시 실제로 주입되는 항목

Morphe Manager가 순정 YouTube Music APK에 `.mpp`를 적용하면 두 개의 커스텀 패치가 실행됩니다.

#### `WireGuardProxyPatch.kt`

| 단계 | 대상 | 동작 원리 |
| --- | --- | --- |
| API 감지 | `ProxyOptions.fromProxyList` | `(List, int)` 오버로드 존재 여부를 감지해 `WireGuardHook.useProxyListInt()` 반환값을 패치 시점에 고정 |
| 초기화 훅 | `Application.onCreate`, `MusicActivity.onCreate` | 16개 이상 레지스터 메서드를 고려해 `invoke-static/range`로 `WireGuardHook.initialize(Object)` 호출 |
| 프록시 훅 | `CronetEngine$Builder.buildExperimental()`, `build()` | 진입 시 `applyProxyOptions()`로 로컬 프록시 설정, 반환 시 `recordCronetEngine()`으로 엔진 등록 |
| 메인 엔진 훅 | `MainCronetEngineFingerprint` | 반환된 앱 전역 `CronetEngine`을 `setMainCronetEngine()`으로 우선 등록 |
| QUIC 차단 | `enableQuic(Z)` (일반/Experimental 빌더) | WireGuard 활성화 시 인자를 `false`로 덮어써 UDP QUIC 우회 방지 |
| 바이너리 주입 | `lib/<abi>/libwgproxy.so` | 대상 APK에 이미 존재하는 지원 ABI(`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`)만 선택 주입 |
| 매니페스트 수정 | `AndroidManifest.xml` | `android:extractNativeLibs="true"` 설정 및 `WireGuardSettingsActivity`(`exported="false"`) 등록 |
| 설정 메뉴 주입 | `res/xml/settings_headers.xml` (`finalize` 단계) | `GmsCore support` 등으로 변경된 최종 패키지명을 `setOrGetFallbackPackageName()`으로 얻어 명시적 Intent(`targetPackage` + `targetClass`) 삽입 |

`finalize` 단계에서 명시적 Intent를 넣는 이유는 Android 14 이상에서 `android:exported="false"` 액티비티를 암시적 Intent로 실행하는 것이 차단되기 때문입니다.

#### `KeepPlayingOnTaskRemovedPatch.kt`

* `AndroidManifest.xml`의 `<service>` 중 `stopWithTask="true"`이거나 `foregroundServiceType`·이름이 `mediaplayback`, `player`, `playback`, `music`, `media`, `background`와 일치하는 서비스에 `android:stopWithTask="false"`를 설정합니다.
* 프레임워크(`Landroid/`, `Lapp/ytmwg/`)를 제외한 APK 내 모든 `Service.onTaskRemoved(Intent)` 메서드 시작 부분에 `KeepPlayingHook.shouldKeepPlayingOnTaskRemoved()` 조건 분기를 삽입합니다. 토글이 ON이면 `return-void`로 종료 처리를 무시합니다.

---

## 3. 런타임 동작·보안·로밍 원리

```mermaid
sequenceDiagram
    participant App as YouTube Music
    participant Eng as WireGuardEngine
    participant Go as libwgproxy.so
    participant Net as WG 서버 / YT

    App->>Eng: initialize() / applyProxyOptions()
    Eng->>Eng: 랜덤 18B Basic Auth 생성 + TZ 오프셋 계산
    Eng->>Go: ProcessBuilder 실행 (WG_PROXY_AUTH, WG_TZ_*)
    Eng->>Go: stdin: .conf 내용 + "---END-CONF---"
    Go->>Go: 부트스트랩 DNS로 Endpoint 해석 + netstack/WG 구동
    Go-->>Eng: stdout: "READY 127.0.0.1:{port}"
    Eng->>Eng: ConnectivityManager.registerDefaultNetworkCallback()

    App->>Go: HTTP CONNECT + Proxy-Authorization: Basic ...
    Go->>Go: ConstantTimeCompare 인증 검증
    Go->>Net: gVisor netstack -> wireguard-go -> UDP 전송
    Net-->>Go: 응답 스트림
    Go-->>App: 200 Connection Established + 양방향 릴레이

    Note over Eng,Go: Wi-Fi <-> 5G/LTE 전환 (500ms 디바운스)
    Eng->>Go: stdin: "REBIND {android_dns_list}"
    Go->>Go: dev.BindUpdate() + Endpoint 재해석 + keepalive 갱신
    Go->>Go: 유휴 HTTP 연결 정리 (로컬 포트 유지)
```

### 3.1 프로세스 간 보안 및 제어 파이프 (`WireGuardEngine.java`, `main.go`)

* **로컬 프록시 인증:** 실행할 때마다 `SecureRandom`으로 18바이트 난수를 생성해 `WG_PROXY_AUTH` 환경변수로 넘기고, Go 프록시에서 `crypto/subtle.ConstantTimeCompare`로 `Proxy-Authorization` 헤더를 검증합니다. 같은 기기의 다른 앱이 `127.0.0.1:<port>`로 우회 접속하는 것을 막습니다.
* **설정 보호:** `.conf` 파일은 Android 자동 백업 대상에서 제외되는 `noBackupFilesDir`에 저장하며, 프로세스 실행 시 `cmdline`(`ps`로 노출 가능)이 아니라 `stdin` 파이프로 전달합니다.
* **라이브 제어 파이프:** `.conf` 전송 뒤 `---END-CONF---` 센티널을 보내고 `stdin`을 열어 둔 채 아래 명령을 주고받습니다.
  * `REBIND [dns1,dns2,...]` — 네트워크 전환 시 무중단 소켓 재바인딩
  * `STOP` — 정상 종료 (peer를 먼저 제거한 뒤 `Down()` → `Close()`)
  * `EOF` — 부모 앱 프로세스가 강제 종료되면 자식 Go 프로세스도 즉시 종료해 좀비 프로세스를 방지
* **시간대 동기화:** `CGO_ENABLED=0` 정적 Linux 바이너리는 Android에서 `/etc/localtime`을 읽지 못해 Go 로그가 UTC로 찍힙니다. 부모 앱이 `WG_TZ_OFFSET_SEC`와 `WG_TZ_NAME`을 전달하면 `time.Local`을 기기 시간대(예: KST)로 고정합니다.

### 3.2 지연 로딩과 Kill-Switch (`WireGuardHook.java`)

* `WireGuardHook`의 정적 초기화(`<clinit>`) 단계에서는 `org.chromium.net.*` 클래스를 전혀 참조하지 않고, 실제로 WireGuard가 켜진 상태에서 Cronet 빌더가 호출될 때만 `CronetProxyApplier` 내부 클래스를 지연 로딩합니다.
* 프록시 시작에 실패했는데 직접 연결 폴백(`allowDirectFallback`)이 꺼져 있으면, Cronet을 닫힌 루프백 포트(`127.0.0.1:1`)로 고정해 실제 IP 유출을 차단(fail-closed)합니다.

### 3.3 `Requester` 브리지 (`MorpheRequesterBridge`)

* 업스트림의 `SpoofVideoStreams` 등 확장 기능은 `Requester`를 통해 스트림 URL을 발급받는데, 기본 HTTP 스택을 타면 직접 IP로 나가고 ExoPlayer(Cronet)는 WireGuard IP로 나가면서 IP 불일치로 인한 HTTP 403 또는 1초 끊김이 발생할 수 있습니다.
* `MorpheRequesterBridge`는 리플렉션으로 `Requester.setConnectionProvider(...)`를 교체해 HTTPS 요청을 WireGuard가 적용된 `CronetTransport`로 연결함으로써, URL 발급 IP와 실제 음원 재생 IP를 일치시킵니다.

### 3.4 Android SELinux 우회 (`android_bind.go`)

* 기본 `wireguard-go`의 Linux `StdNetBind`는 `AF_NETLINK` 라우트 감시와 `IP_PKTINFO`, `SO_MARK`, `SO_RCVBUFFORCE`, `UDP_GRO` 같은 권한 소켓 옵션을 사용하므로 Android `untrusted_app` SELinux 정책에서 `permission denied`로 실패합니다.
* `androidUDPBind`는 일반 `net.ListenUDP("udp4")` / `net.ListenUDP("udp6")` 소켓과 `ReadFromUDPAddrPort` / `WriteToUDPAddrPort`만 사용하는 순수 Go 구현으로 이 제약을 완전히 피합니다.

### 3.5 IPv4 고정 `netstack`과 부트스트랩 DNS (`tunnel.go`)

* `.conf`에 IPv4와 IPv6(ULA 등) 주소가 모두 있을 때 `gVisor netstack`이 AAAA(IPv6) 연결을 먼저 시도하다가 IPv4 전용 서버(예: 일부 클라우드/OCI VCN)에서 지연·취소가 발생할 수 있습니다. IPv4 주소가 있으면 `netstack` 주소·DNS를 IPv4로 고정하고 `DialContext`에서도 `tcp4`를 강제합니다.
* `CGO_ENABLED=0` 바이너리는 Android에 `/etc/resolv.conf`가 없으므로, `resolveEndpointIP`는 앱이 전달한 Android 활성 네트워크 DNS를 우선 사용하고 실패 시 `1.1.1.1`, `8.8.8.8`, `9.9.9.9` 순으로 도메인 엔드포인트를 해석합니다.

### 3.6 장시간 스트리밍용 HTTP CONNECT 릴레이 (`proxy.go`)

* `http.Server`의 `ReadHeaderTimeout`(15초)이 Hijack 이후 소켓 데드라인으로 남아 있으면 긴 오디오 스트림이 도중에 끊길 수 있습니다. `Hijack()` 직후 클라이언트·업스트림 소켓 모두 `SetDeadline(time.Time{})`로 데드라인을 해제하고 `TCP_NODELAY`를 켭니다.
* 양방향 릴레이(`relayBidirectional`)는 `clientBuf.Reader`에 남아 있는 버퍼 바이트를 먼저 `io.MultiReader`로 비워낸 뒤, 32 KiB 버퍼로 복사하고 종료 시 `CloseWrite()`(half-close)를 호출해 버퍼에 남은 스트리밍 데이터가 끝까지 전송되도록 합니다.

### 3.7 Wi-Fi ↔ 5G/LTE 무중단 로밍 (`REBIND`)

* `ConnectivityManager.registerDefaultNetworkCallback()`이 기본 네트워크 핸들 변경이나 인터페이스·IP(`LinkProperties`) 변경을 감지하면 500ms 디바운스 후 `REBIND <현재_DNS>` 명령을 `stdin` 파이프로 보냅니다.
* Go 측은 로컬 HTTP 프록시 리스너 포트를 유지한 채 `dev.BindUpdate()`로 UDP 소켓을 새 네트워크에 다시 열고, 엔드포인트 도메인을 재해석한 뒤 `IpcSet`으로 keepalive와 엔드포인트를 재적용해 즉시 핸드셰이크를 갱신합니다.

### 3.8 이중 대역 IP/국가(GL) 연결 테스트 (`WireGuardEngine.testConnection`)

* Android 기본 `HttpURLConnection`은 HTTP CONNECT 시 Basic `Proxy-Authorization` 헤더를 제거하는 경우가 있어, `httpsGetViaConnectProxy`가 직접 `Socket` + `CONNECT` + `SSLSocket`으로 터널을 엽니다.
* Google 대역 분할 라우팅(예: OPNsense PBR) 환경에서도 실제 YouTube 접속 경로를 검증할 수 있도록 아래 3곳을 함께 조회합니다.
  * `redirector.googlevideo.com/report_mapping` — YouTube CDN 접속 IP와 노드
  * `music.youtube.com/` — `INNERTUBE_CONTEXT_GL` / `GL` 국가 코드
  * `ipwho.is` (실패 시 `api.ipify.org`) — 일반 비-구글 외부 IP

---

## 4. GitHub Actions 워크플로 동작 원리

```mermaid
---
config:
  flowchart:
    padding: 20
    wrappingWidth: 320
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "13px"
---
flowchart TD
    subgraph CI["ci.yml (검증)"]
        C1["push / PR (main)<br/>문서 paths-ignore"]
        C2["checkout@v7 +<br/>setup-go@v7"]
        C3["go test -v ./...<br/>(WG/프록시 E2E 포함)"]
        C4["bash -n 문법 검사"]
        C1 --> C2 --> C3 --> C4
    end

    subgraph REL["release-allinone.yml (빌드·릴리스)"]
        R0["auto-sync-upstream.yml<br/>(6시간 cron 감지)"]
        R1["workflow_dispatch<br/>또는 v* 태그 푸시"]
        R1C["ci.yml (workflow_call)<br/>통과 시 다음 단계"]
        R2["태그 해석<br/>(-rN → morphe_tag)"]
        R3["환경 준비<br/>Go / JDK21 / API 37"]
        R4["선택적 zopfli<br/>(>0 일 때만 export)"]
        R5["build-allinone.sh<br/>(Go + 4 ABI + .mpp)"]
        R6["SHA-256 계산<br/>upload-artifact@v7"]
        R7["action-gh-release@v3<br/>(.mpp + SHA256SUMS)"]
        R8["git fetch +<br/>checkout -B"]
        R9["patches-bundle.json<br/>[skip ci] 커밋·푸시"]
        R10["Morphe Manager<br/>원격 소스 자동 반영"]
        R0 --> R1C
        R1 --> R1C
        R1C --> R2 --> R3 --> R4 --> R5 --> R6 --> R7 --> R8 --> R9 --> R10
    end
```

### 주요 설계 포인트

* **업스트림 자동 감지 (`auto-sync-upstream.yml`):** 6시간마다(`17 */6 * * *` UTC) `MorpheApp/morphe-patches` 최신 정식 릴리스 태그(`^v\d+\.\d+\.\d+$`)를 조회해, 내 저장소 Releases에 해당 태그나 `-r*` 리비전 태그가 없으면 `release-allinone.yml`(`workflow_call`)을 자동 호출합니다.
* **CI 선행 검증 (`workflow_call` + `needs: ci`):** `release-allinone.yml`은 먼저 `ci.yml`을 재사용 워크플로로 실행해 Go 테스트와 `bash -n`을 통과한 뒤에만 `build-and-release` Job(Java/Android SDK 세팅 및 빌드)을 시작합니다.
* **문서 변경 시 불필요한 CI 방지 (`ci.yml`):** `**/*.md`, `docs/**`, `LICENSE`, `NOTICE`, `patches-bundle.json`, `.gitignore` 변경은 `paths-ignore`로 제외됩니다.
* **Go 네이티브 E2E 테스트 포함:** `TestAndroidUDPBindEndToEndProxy`는 테스트 안에서 실제 `androidUDPBind`, `wireguard-go` 피어 핸드셰이크, `HTTPProxy` CONNECT 터널까지 메모리/루프백으로 검증하므로 별도 Android 기기 없이도 CI에서 핵심 회귀를 잡을 수 있습니다.
* **재빌드 태그 매핑:** `v2.8.0-r1`처럼 `-r<숫자>`가 붙은 태그를 푸시하면 `sed -E 's/-r[0-9]+$//'`로 업스트림 태그는 `v2.8.0`으로 찾고, 릴리스 태그·파일명은 `v2.8.0-r1`로 유지합니다.
* **Zopfli 조건부 활성화:** 업스트림 `patches/build.gradle.kts`는 `zopfliIterations` 속성이 존재하기만 해도 Zopfli 재압축을 실행합니다. 따라서 워크플로에서는 `0`보다 큰 양의 정수일 때만 `ORG_GRADLE_PROJECT_zopfliIterations`를 export합니다.
* **태그 푸시 detached HEAD 안전 처리:** `v*` 태그로 트리거된 러너는 detached HEAD 상태이므로, `patches-bundle.json`을 갱신하기 전에 `git fetch origin "$DEFAULT_BRANCH"`와 `git checkout -B "$DEFAULT_BRANCH" "origin/$DEFAULT_BRANCH"`로 기본 브랜치에 체크아웃한 뒤 `[skip ci]` 메시지로 커밋·푸시합니다.
* **무인증 Maven Central 빌드:** 업스트림 `v2.8.0`부터 의존성이 Maven Central과 Gradle Plugin Portal로 이전되어, 워크플로나 로컬 빌드 시 별도 GitHub Packages 인증 없이 빌드됩니다.

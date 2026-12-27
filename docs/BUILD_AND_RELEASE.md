# 빌드 및 GitHub Actions 릴리스 가이드

메인테이너 및 개발자를 위한 로컬 빌드, 의존성 버전, GitHub Actions 자동 릴리스 설정 문서입니다. 내부 동작 원리와 워크플로 구조는 [ARCHITECTURE.md](ARCHITECTURE.md)를 참고하세요.

---

## 기반 버전 및 툴체인 (Upstream Base)

| 구성 요소 | 버전 | 비고 |
| --- | --- | --- |
| Upstream Morphe Patches | v2.8.0 | `8a75ee32c0db` (2026-12-25) |
| Morphe Patcher | v2.9.0 | Maven Central (`io.github.morpheapp:morphe-patcher`) |
| Morphe Patches Library | v2.5.0-dev.4 | Maven Central (`io.github.morpheapp:morphe-patches-library`) |
| Morphe Patches Gradle Plugin | v2.3.1 | Gradle Plugin Portal (`software.morphe.patches`) |
| libass-jni / QuackJS Java | v0.1.2 / v0.2.0 | Maven Central 자동 연동 |
| Go (네이티브 프록시 엔진) | 1.27.5 | `golang.zx2c4.com/wireguard` + `gVisor netstack` (`CGO_ENABLED=0`, `androidUDPBind`) |
| Android Compile SDK / Min SDK | API 37 / API 26 | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` |

---

## GitHub Actions 자동 빌드 및 릴리스

이 저장소에는 세 개의 GitHub Actions 워크플로가 포함되어 있습니다.

* [`.github/workflows/auto-sync-upstream.yml`](../.github/workflows/auto-sync-upstream.yml) — 6시간마다(`17 */6 * * *` UTC) 업스트림 `MorpheApp/morphe-patches`의 최신 정식 릴리스 태그를 조회하고, 새 버전이 감지되면 아래 릴리스 워크플로를 자동 실행 (수동 테스트 실행 가능; GitHub 정책상 저장소에 60일간 커밋·활동이 없으면 스케줄이 자동 일시 중지되므로 Actions 탭에서 재활성화 가능)
* [`.github/workflows/release-allinone.yml`](../.github/workflows/release-allinone.yml) — `ci.yml` 선행 검증(`needs: ci`) 통과 후 Go 네이티브 프록시 크로스컴파일 → 업스트림 태그 기반 올인원 `.mpp` 빌드 → 아티팩트 업로드 → GitHub Release 발행 → `patches-bundle.json` 자동 갱신
* [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) — `main` 푸시·PR 시 `go test -v ./...`, `scripts/verify-extension.sh`(`extensions/wireguard` Java 컴파일 + `WireGuardConfigTest` 단위 테스트) 및 셸 스크립트 문법 검사(`bash -n`) 실행 (`workflow_call` 지원)

### 1. 최초 저장소 연결 및 푸시

```bash
git remote add origin https://github.com/ttukttakttukttak/ytm-wireguard-patches.git
git push -u origin main
```

### 2. 워크플로 권한 설정

GitHub 저장소에서 아래 경로로 이동해 쓰기 권한을 활성화합니다.

* Settings → Actions → General → Workflow permissions → `Read and write permissions` 선택 후 저장

*(선택 사항)* `.mpp` 번들에 서명하려면 Repository Secrets에 `MORPHE_SIGNING_KEY`를 추가하세요. 설정하지 않아도 서명 없는 `.mpp` 번들이 정상 빌드·배포됩니다.

### 3. 릴리스 실행

#### 방법 A: 수동 실행 (`workflow_dispatch`)

Actions → `Build & Release All-in-One .mpp Bundle` → Run workflow에서 아래 항목을 입력합니다.

| 입력값 | 기본값 | 설명 |
| --- | --- | --- |
| `morphe_tag` | `v2.8.0` | 빌드할 업스트림 `MorpheApp/morphe-patches` 태그 |
| `release_tag` | *(빈 값)* | 발행할 릴리스 태그 (비워두면 `morphe_tag`와 동일, 재빌드 시 `v2.8.0-r1` 등 지정) |
| `prerelease` | `false` | 프리릴리스 표시 여부 (`-dev` 태그는 자동 프리릴리스) |
| `zopfli_iterations` | `0` | Zopfli 재압축 횟수 (`0` 빠른 빌드, `15` 용량 축소·몇 분 추가 소요) |

#### 방법 B: 태그 푸시

```bash
git tag v2.8.0
git push origin v2.8.0
```

* `v2.8.0-r1`처럼 `-r<숫자>` 접미사가 붙은 태그를 푸시하면 업스트림 태그는 자동으로 `v2.8.0`으로 매핑되고, 릴리스는 `v2.8.0-r1`로 생성됩니다.
* 완료 후 Releases 탭에 `ytm-wireguard-allinone-<version>.mpp`와 `SHA256SUMS.txt`가 업로드되며, `main` 브랜치의 `patches-bundle.json`도 자동 갱신됩니다.

---

## 로컬 빌드

### 요구 사항

* Go 1.27.5 이상
* JDK 21 (`JAVA_HOME` 경로 확인)
* Android SDK API 37 (`platforms;android-37.0`)

### 빌드 명령어

```powershell
# Windows (기본값: v2.8.0)
.\scripts\build-allinone.ps1 -MorpheTag v2.8.0
```

```bash
# Linux / macOS (기본값: v2.8.0)
./scripts/build-allinone.sh v2.8.0
```

* 산출물: `dist/ytm-wireguard-allinone-<version>.mpp`, `dist/SHA256SUMS.txt`
* `v2.8.0` 이상은 Maven Central 및 Gradle Plugin Portal에서 의존성을 인증 없이 자동 다운로드합니다.
* 이전 `< v2.8.0` 태그를 빌드할 때는 기존 로컬 composite build fallback이 자동으로 동작합니다.

### 로컬 검증 산출물 (`v2.8.0`)

| 파일 | 크기 | SHA-256 |
| --- | --- | --- |
| `ytm-wireguard-allinone-2.8.0.mpp` | 38.5 MB (40,382,084 bytes) | `c4827aef978e1f69e45aa416774312933c8bf1c7817bbd865869d0bbbc90bff8` |

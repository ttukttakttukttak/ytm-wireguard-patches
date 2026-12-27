# Morphe 원격 소스 · 브랜치(`main`/`dev`) · CHANGELOG 가이드

Morphe Manager에서 `YTM WireGuard Patches`를 원격 소스로 쓸 때, **정식판(`main`)과 프리릴리즈(`dev`)가 나뉘는 구조**, **체인지로그 타임라인이 뜨는 원리**, 그리고 **릴리즈 액션 돌릴 때 헷갈리기 쉬운 포인트**를 정리한 문서입니다.

---

## 1. 한눈에 보는 브랜치 구조 (`main` vs `dev`)

Morphe Manager는 GitHub 원격 소스의 **브랜치별로** 두 파일을 읽습니다.

| 구분 | 브랜치 | Morphe Manager가 읽는 파일 | 표시되는 버전 |
| --- | --- | --- | --- |
| **정식판 (기본)** | `main` | `patches-bundle.json`, `CHANGELOG.md` | `v2.8.0`, `v2.8.1` 등 안정판 |
| **프리릴리즈** | `dev` | `patches-bundle.json`, `CHANGELOG.md` | `v2.9.0-dev.3` 등 `-dev` 버전 |

* 평소에 코드를 수정하고 커밋·푸시하는 곳은 항상 **`main` 브랜치 하나만** 쓰면 됩니다.
* `dev` 브랜치는 직접 작업할 필요 없이, GitHub Actions에서 프리릴리즈(`-dev` 태그 또는 `prerelease: true`)를 돌릴 때 워크플로가 **자동으로 생성·갱신**합니다.

---

## 2. Morphe Manager 소스 등록 시 주의사항

### ① 반드시 "GitHub 저장소 주소" 그대로 등록하기

* **권장 (정상 동작):** GitHub 저장소 기본 주소 (`github.com/ttukttakttukttak/ytm-wireguard-patches`)
* **비권장:** 특정 브랜치의 `patches-bundle.json` raw/blob 직접 주소

특정 브랜치의 `patches-bundle.json` 주소를 직접 넣어두면 Morphe Manager가 그 브랜치(`main`)에 고정해 버려서, **Pre-release 토글을 켜도 `dev` 브랜치로 전환되지 않습니다.** 저장소 주소 그대로 등록해야 토글에 따라 `main` ↔ `dev`가 자동 전환됩니다.

### ② 소스별 `Pre-release` 토글 확인

최신 Morphe Manager는 패치 소스마다 Pre-release 설정이 따로 있습니다. 공식 `Morphe Patches`가 아니라 **`YTM WireGuard Patches` 소스 자체**에서 Pre-release 토글이 켜져 있는지 확인한 뒤 새로고침하세요.

### ③ 체인지로그 10분 캐시

Morphe Manager는 `CHANGELOG.md`를 약 **10분간 캐시**합니다. GitHub에 푸시했는데 앱에서 바로 안 바뀐다면 10분 기다리거나 **앱을 강제종료 후 다시 실행**하면 즉시 반영됩니다.

---

## 3. GitHub Actions 릴리즈 입력값 치트시트

Actions → `Build & Release All-in-One .mpp Bundle` → **Run workflow** 실행 시 입력값 규칙입니다.

| 상황 | `morphe_tag` | `release_tag` | `prerelease` | 갱신되는 브랜치 |
| --- | --- | --- | --- | --- |
| **정식판 새 버전 빌드** | `v2.8.0` | *(빈칸)* | `false` | `main` |
| **내 패치 수정 후 재빌드** | `v2.8.0` | `v2.8.1` | `false` | `main` |
| **프리릴리즈 빌드** | `v2.9.0-dev.3` | *(빈칸)* | `true` (또는 `-dev` 자동 감지) | `dev` |

> **주의사항 2가지:**
> 1. **`morphe_tag`는 업스트림 `MorpheApp/morphe-patches`에 실제 존재하는 태그만 입력**해야 합니다. 커스텀 버전(`v2.8.1`)을 넣으면 `exit code 128 (Remote branch not found)`로 실패하므로, `morphe_tag`는 `v2.8.0`, **`release_tag`에 `v2.8.1`**을 넣어야 합니다.
> 2. **정식판 재빌드에는 하이픈(`-r1`) 대신 패치 숫자(`v2.8.1`, `v2.8.2`) 사용:** SemVer 규칙상 하이픈이 붙은 버전(`2.8.0-r1`)은 `2.8.0`보다 이전의 `Pre-release`로 취급되어 타임라인 순서가 `2.8.0` 아래로 내려갑니다.

---

## 4. `CHANGELOG.md` 타임라인 원리 및 자동 갱신

Morphe Manager의 버전 타임라인(`X 개의 기능 · Y 개의 수정`, `Pre-release` 배지)과 홈 화면 업데이트 알림 배지는 GitHub Releases 본문이 아니라 저장소 루트의 **`CHANGELOG.md`**를 파싱해서 표시합니다.

### Morphe Manager가 인식하는 형식

```markdown
## 2.9.0-dev.3 (2026-12-28)

### ✨ New Features

* **YouTube Music - WireGuard built-in proxy:** 기능 설명

### 🐛 Bug Fixes

* **YouTube Music - WireGuard built-in proxy:** 버그 수정 설명
```

* `### ✨ New Features` 아래 항목 수 → **`X 개의 기능`**
* `### 🐛 Bug Fixes` 아래 항목 수 → **`Y 개의 수정`**

### 자동 갱신 방식 (`scripts/update-changelog.py`)

릴리즈 워크플로(`release-allinone.yml`)가 끝나면 `scripts/update-changelog.py`가 자동으로 실행됩니다.

1. 직전 태그 이후 커밋 중 `feat:`, `fix:`, `style:`, `refactor:`, `perf:`로 시작하는 커밋 메시지를 모아 새 버전 블록을 만들어 `CHANGELOG.md` 맨 위에 추가합니다.
2. 내 코드 변경 없이 업스트림 Morphe 버전만 올라간 경우(자동 동기화 등)에는 업스트림 갱신 항목을 자동으로 한 줄 추가합니다.
3. 만약 `CHANGELOG.md`에 해당 버전 헤더를 **이미 직접 적어두었다면** 스크립트가 덮어쓰지 않고 그대로 유지합니다.

---

## 5. 자주 쓰는 Git 명령어 & 트러블슈팅

### 액션 성공 후 VS Code에서 작업하기 전에

릴리즈 액션이 성공하면 GitHub Actions 봇이 원격 `main`의 `patches-bundle.json`과 `CHANGELOG.md`를 자동 커밋합니다. 로컬에서 새 커밋을 푸시하기 전에 **Pull(또는 VS Code의 Sync)**을 한 번 받아두면 충돌 없이 깔끔하게 이어서 작업할 수 있습니다.

### `main`의 `CHANGELOG.md`를 `dev` 브랜치에 수동 복사할 때

`dev` 브랜치가 이미 만들어진 상태에서 `CHANGELOG.md` 내용만 수동으로 맞추고 싶을 때 VS Code 터미널(`Ctrl + ~`)에서 아래 명령어를 순서대로 실행합니다.

```bash
git fetch origin dev
git checkout -B dev origin/dev
git checkout main -- CHANGELOG.md
git add CHANGELOG.md && git commit -m "docs(changelog): sync CHANGELOG.md to dev" && git push origin dev
git checkout main
```

### 빠른 체크리스트 (앱에 안 뜰 때)

1. **"표시할 이전 릴리스가 없습니다"가 뜰 때** → 해당 브랜치(`main` 또는 `dev`) 루트에 `CHANGELOG.md`가 있는지 확인하고, Morphe Manager를 강제종료 후 재실행합니다.
2. **Pre-release를 켰는데 정식판만 보일 때** → 소스를 GitHub 저장소 기본 주소로 다시 등록하고, 해당 소스 안의 `Pre-release` 토글을 켠 뒤 새로고침합니다.
3. **릴리즈 액션이 초반에 `exit code 128`로 실패할 때** → `morphe_tag`에 업스트림에 없는 커스텀 태그(`v2.8.1`, `-r1` 등)를 넣지 않았는지 확인합니다.

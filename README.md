<div align="center">

<img src="docs/images/logo.png" alt="Open Wallpad Logo" width="96" height="96" />

# Open Wallpad

**멀티벤더 안드로이드 월패드와 일반 안드로이드 태블릿을 위한 오픈소스 네이티브 대시보드**

[![Release](https://img.shields.io/github/v/release/sobamemil/open-wallpad?style=for-the-badge&color=e7a73c&labelColor=1b2430)](https://github.com/sobamemil/open-wallpad/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/sobamemil/open-wallpad/release.yml?branch=main&style=for-the-badge&label=CI&labelColor=1b2430)](https://github.com/sobamemil/open-wallpad/actions/workflows/release.yml)
[![License: GPL-3.0](https://img.shields.io/github/license/sobamemil/open-wallpad?style=for-the-badge&color=1f7a53&labelColor=1b2430)](LICENSE)
[![Android API 25+](https://img.shields.io/badge/Android-7.1.1%2B%20(API%2025)-3DDC84?style=for-the-badge&logo=android&logoColor=white&labelColor=1b2430)](wallpad_app/AndroidManifest.xml)
[![Zero Dependencies](https://img.shields.io/badge/Dependencies-0%20External%20Libs-3B82F6?style=for-the-badge&labelColor=1b2430)](wallpad_app/build.sh)
[![GitHub Sponsors](https://img.shields.io/badge/Sponsor-sobamemil-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white&labelColor=1b2430)](https://github.com/sponsors/sobamemil)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-sobamemil-FFDD00?style=for-the-badge&logo=buy-me-a-coffee&logoColor=black&labelColor=1b2430)](https://buymeacoffee.com/sobamemil)

<p align="center">
  <a href="https://github.com/sobamemil/open-wallpad/releases/latest">
    <img src="https://img.shields.io/badge/APK_%EB%8B%A4%EC%9A%B4%EB%A1%9C%EB%93%9C-Latest_Release-1D1D1F?style=for-the-badge&logo=android&logoColor=3DDC84&labelColor=303136" alt="최신 APK 다운로드" />
  </a>
</p>

[빠른 설치](#-빠른-시작-3분-설치) · [설치 상세 가이드](docs/INSTALL.md) · [웹 설정·HA 연동](docs/CONFIGURATION.md) · [아키텍처](docs/ARCHITECTURE.md) · [문제 해결](docs/TROUBLESHOOTING.md)

</div>

---

**Open Wallpad**는 저사양 임베디드 안드로이드 월패드(Android 7.1.1 / Mali-400 GPU)에서도 60fps에 가깝게 동작하도록 **WebView 없이 100% 순수 네이티브 Canvas + OpenGL ES 2.0**으로 제작한 오픈소스 홈 대시보드입니다.

Home Assistant 없이 **단독 월패드 모드**로 설치 직후 바로 사용할 수 있으며, 필요할 때 스마트폰 브라우저(`:8090`)에서 **Home Assistant / MQTT 연동**으로 손쉽게 확장할 수 있습니다.

## 화면 미리보기

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/preview-home.jpg" alt="Open Wallpad 주간 홈 대시보드" width="100%" /><br />
        <sub><b>주간 홈 대시보드</b> (Ligne Claire 테마 · 실시간 날씨 히어로 · 최근 사용 조명 · 엘리베이터 · 실내환경)</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/preview-standby.jpg" alt="Open Wallpad 주간 대기 시계 화면" width="100%" /><br />
        <sub><b>주간 대기 시계</b> (OpenGL ES 2.0 실시간 하늘·구름·비·눈·테라스 고양이)</sub>
      </td>
    </tr>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/preview-night-home.jpg" alt="Open Wallpad 야간 홈 대시보드" width="100%" /><br />
        <sub><b>야간 홈 대시보드</b> (일출·일몰 자동 전환 · 에펠탑 야간 조명)</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/preview-night-standby.jpg" alt="Open Wallpad 야간 대기 시계 화면" width="100%" /><br />
        <sub><b>야간 대기 시계</b> (23시 이후 저휘도 시계 모드 자동 전환 지원)</sub>
      </td>
    </tr>
  </table>
</div>

## 지원 환경 및 동작 모드

| 모드 | 대상 기기 | 필요한 구성 | 제공 기능 |
| :--- | :--- | :--- | :--- |
| **단독 월패드 모드** | 코맥스(Commax) 안드로이드 월패드 | APK 설치만으로 즉시 사용 | 월패드 기기 자동 감지·제어, Open-Meteo 무료 날씨·미세먼지·예보, 대기 시계, 스마트폰 웹 설정 |
| **월패드 + HA 연동 모드** | 코맥스 안드로이드 월패드 + Home Assistant | 위 구성 + HA URL/토큰 (선택: MQTT) | 단독 모드 전체 + HA 조명·커튼·가전·센서 통합 제어, MQTT Auto-Discovery, 생활 알림 |
| **일반 태블릿 모드** | 일반 안드로이드 태블릿 (Android 7.1.1 이상) | APK 설치 + HA 연동 (선택) | `GenericTabletDriver` 자동 폴백, 다양한 화면 해상도 자동 맞춤, 날씨·대기 시계·HA 대시보드 |

> **멀티벤더 확장 구조**: `WallpadDriver` 인터페이스를 통해 코맥스(`PamManager`)를 우선 지원하며, 향후 다른 제조사 드라이버(`Kocom`, `Samsung`, `Hyundai`, `Bestin`)를 UI·서비스·웹 설정 수정 없이 추가할 수 있습니다. 자세한 내용은 [아키텍처 문서](docs/ARCHITECTURE.md)를 참고하세요.

## 주요 특징

- **순수 네이티브 렌더링 & 저사양 최적화**
  - 외부 라이브러리와 WebView가 전혀 없는 약 6 MB 단일 APK입니다.
  - 일출·일몰에 따라 주간·야간 테마가 자동 전환되며, `1920x1080` 네이티브 화면은 물론 `1280x800`·`1024x600`·`2560x1600` 등 다양한 가로 해상도에 비율을 유지하며 자동 맞춤됩니다.
- **월패드 기기 자동 감지 (제로 하드코딩)**
  - 소스 코드에 개인 IP, 토큰, 세대 정보, 특정 기기 엔티티가 전혀 포함되어 있지 않습니다.
  - 실행 시 조명, 디머, 일괄소등(소등/해제 토글), 난방, 시스템 에어컨, 커튼, 도어락, 전열교환기, 공기청정기, 가스밸브, 대기전력 콘센트, 실내 공기질, 방범 구역을 자동 탐지합니다.
- **스마트폰 웹 설정 UI (`http://<월패드IP>:8090`)**
  - 월패드 우측 상단 **설정 → QR · PIN 보기**에서 QR 코드를 스캔해 스마트폰으로 간편하게 설정할 수 있습니다.
  - 기기 이름·방 그룹·순서·숨김, 탭 표시, 날씨 지역(현재 위치 자동 감지 또는 도시 프리셋), HA 기기 체크박스, JSON 백업/복원, 진단 정보 복사를 지원합니다.
- **현실적인 홈 네트워크 보안 설계**
  - 웹 설정 서버는 아파트 공용망(`eth0`)을 차단하고 홈 Wi-Fi(`wlan0`) 내부망에만 바인딩됩니다.
  - 6–8자리 PIN 인증과 지수 백오프 잠금(5회 5분, 10회 15분, 15회 60분, 20회 하드 잠금), CSRF·Host 헤더 검증을 적용합니다.
  - 가스밸브 원격 열기는 코드 레벨에서 차단되며, MQTT 원격 문열기는 기본 비활성화 상태로 월패드 물리 터치스크린에서만 켤 수 있습니다.
  - 설정 백업 JSON에는 원본 토큰과 비밀번호가 포함되지 않습니다.
- **안전한 GitHub Releases 앱 업데이트**
  - 새 릴리즈가 게시되면 상단 배지로 알려주며, 다운로드 시 **SHA-256 체크섬**과 **APK 서명 인증서 일치 여부**를 검증한 뒤 1탭 설치를 진행합니다.

## 시스템 아키텍처

```mermaid
flowchart LR
    subgraph Device["월패드 / 안드로이드 태블릿 (Open Wallpad)"]
        UI["Native UI\nCanvas + OpenGL ES 2.0"]
        SVC["WallpadBridgeService"]
        DRV["WallpadDriver\nCommax PAM / GenericTablet"]
        WEB["LocalConfigServer\n:8090 (wlan0 전용)"]
        UPD["AppUpdater\nSHA-256 + 서명 검증"]
        UI <--> SVC
        SVC <--> DRV
        SVC <--> WEB
        SVC <--> UPD
    end

    PHONE["스마트폰 브라우저\n(홈 Wi-Fi)"] -- "PIN 인증 + HTTP" --> WEB
    SVC <--> HA["Home Assistant / MQTT\n(선택 연동)"]
    SVC --> OM["Open-Meteo\n(무료 날씨 · 미세먼지)"]
    UPD --> GH["GitHub Releases\n(APK + .sha256)"]
    DRV -. "아파트 단지망 (eth0 격리)" .- APT["월패드 하드웨어 / PAM"]
```

## 빠른 시작 (3분 설치)

> 처음 설치하신다면 ADB 설치부터 자세히 정리된 **[초보자용 설치 상세 가이드](docs/INSTALL.md)**와 **[블로그 설치·HA 연동 가이드](https://blog.sobamemil.com/posts/open-wallpad-commax-guide/)**를 함께 보시면 더 쉽습니다.

### 1. 월패드에서 ADB 잠시 켜기 (코맥스 월패드 기준)
1. 월패드 순정 설정에서 집 Wi-Fi를 연결하고 IP 주소를 확인합니다.
2. **설정 → 연결**에서 관리자 비밀번호(보통 `2580`)로 들어간 뒤, 맨 아래 **코맥스 설정**을 여러 번 연타해 `Enable SSH, FTP, ADB` 메뉴를 켭니다.

### 2. PC에서 명령어로 바로 다운로드 및 설치 (최초 1회)
월패드와 같은 Wi-Fi에 연결된 PC에서 명령 창을 엽니다. (브라우저로 APK를 따로 받아 폴더를 찾을 필요 없이 명령 창에서 한 번에 내려받아 설치할 수 있습니다.)
- **Windows**: 키보드 `Win + R` 누르기 → `cmd` 입력 → **엔터** (또는 시작 메뉴에서 `명령 프롬프트` 검색)
- **macOS**: `Command + Space` 누르기 → `터미널` 입력 → **엔터**

ADB가 처음이라면 먼저 `adb`를 1회 설치합니다. (`Windows`: `winget install Google.PlatformTools` 후 `cmd` 재실행 / `macOS`: `brew install --cask android-platform-tools`)

그다음 아래 명령을 차례대로 복사해 붙여 넣습니다. (`<월패드_WiFi_IP>`를 1단계에서 확인한 IP로 바꾸세요. USB 케이블 유선 연결 시 `adb connect` 줄은 생략합니다.)

```bash
curl -L -o wallpad-home.apk https://github.com/sobamemil/open-wallpad/releases/latest/download/wallpad-home.apk
adb connect <월패드_WiFi_IP>:8874
adb shell settings put secure install_non_market_apps 1
adb install -r wallpad-home.apk
```

> [!WARNING]
> **보안 경고**: APK 설치와 초기 확인이 끝나면 **반드시 월패드 설정에서 `Enable SSH, FTP, ADB`를 다시 꺼 주세요.** ADB·SSH·FTP를 켜 두면 같은 네트워크의 다른 기기에서 월패드 제어 권한에 접근할 수 있습니다.

> **일반 안드로이드 태블릿**은 PC 없이 태블릿 브라우저에서 [최신 APK](https://github.com/sobamemil/open-wallpad/releases/latest/download/wallpad-home.apk)를 바로 내려받아 설치할 수 있습니다.

### 3. 스마트폰으로 초기 설정
1. 월패드에서 **Open Wallpad**를 실행하고 우측 상단 **설정** 버튼을 누릅니다.
2. **QR · PIN 보기**를 눌러 접속 주소(`http://<월패드IP>:8090`)와 6자리 PIN을 확인합니다.
3. 홈 Wi-Fi에 연결된 스마트폰으로 QR 코드를 스캔해 기기 이름, 날씨 위치, Home Assistant 연동(선택)을 설정합니다.

## 문서 안내

- [설치 상세 가이드 (`docs/INSTALL.md`)](docs/INSTALL.md): Windows/macOS ADB 설치, 코맥스 월패드 설치, 일반 태블릿 설치, 업데이트 및 삭제
- [설정 및 HA·MQTT 연동 가이드 (`docs/CONFIGURATION.md`)](docs/CONFIGURATION.md): 웹 설정 탭별 안내, Home Assistant 장기 토큰, MQTT Auto-Discovery, 백업/복원
- [아키텍처 및 드라이버 확장 (`docs/ARCHITECTURE.md`)](docs/ARCHITECTURE.md): `WallpadDriver` 구현 방법, 보안 경계, 렌더링 구조
- [문제 해결 및 FAQ (`docs/TROUBLESHOOTING.md`)](docs/TROUBLESHOOTING.md): ADB 유휴 멈춤, QR 미표시, 알 수 없는 출처, 기기 미감지 진단 방법
- [변경 이력 (`CHANGELOG.md`)](CHANGELOG.md) · [기여 가이드 (`CONTRIBUTING.md`)](CONTRIBUTING.md) · [보안 정책 (`SECURITY.md`)](SECURITY.md)

## 직접 빌드 및 테스트

외부 빌드 도구(Gradle) 없이 JDK 17과 Android SDK(`platforms;android-35`, `build-tools;35.0.0`)만으로 바로 빌드할 수 있습니다.

```bash
git clone https://github.com/sobamemil/open-wallpad.git
cd open-wallpad/wallpad_app

# 클린 APK 빌드 (local_config.json 없이도 단독 모드 기본값으로 빌드)
./build.sh

# 전체 단위 테스트 및 루프백 HTTP E2E 테스트 실행
./test/run_tests.sh
```

- 자바 바이트코드 타깃: Java 8 (`javac --release 8`)
- 안드로이드 타깃: `minSdkVersion=25`, `targetSdkVersion=25`
- 개인 설정용 `local_config.json`은 `.gitignore` 처리되어 있으며, 없어도 빈 설정(`{}`)으로 깨끗하게 빌드됩니다.

## 로드맵

- [x] 코맥스(Commax) PAM 유니버설 기기 자동 감지 및 제어
- [x] 단독 모드 (Open-Meteo 무료 날씨·미세먼지·예보 + 현재 위치 자동 감지)
- [x] Home Assistant 실시간 WebSocket + MQTT Auto-Discovery 브리지
- [x] 스마트폰 웹 설정 UI (`wlan0` 전용) + QR·PIN 보호 + 백업/복원
- [x] GitHub Releases OTA 업데이트 (SHA-256 + 서명 검증)
- [x] 일반 안드로이드 태블릿 폴백 및 다해상도 화면 스케일링
- [ ] 추가 제조사 월패드 드라이버 (`Kocom`, `Samsung`, `Hyundai`, `Bestin`)
- [ ] 테마 팩 갤러리 및 커스텀 테마 지원

## 기여 및 후원

- 버그 제보나 기기 미감지 문의 시 스마트폰 웹 설정의 **백업·복원 → 진단 정보 전송** 버튼을 누르면 개인정보가 제거된 기기 구조 정보가 바로 전송됩니다(필요 시 **진단 정보 복사**로 GitHub 이슈에 직접 첨부할 수도 있습니다).
- 새로운 월패드 제조사 드라이버 기여와 PR을 환영합니다. 자세한 절차는 [CONTRIBUTING.md](CONTRIBUTING.md)를 확인해 주세요.
- 이 프로젝트가 도움이 되셨다면 저장소 상단의 **Star**를 눌러주시거나 아래 버튼으로 응원해 주세요!

<p align="left">
  <a href="https://buymeacoffee.com/sobamemil" target="_blank">
    <img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" height="44" />
  </a>
  &nbsp;
  <a href="https://github.com/sponsors/sobamemil" target="_blank">
    <img src="https://img.shields.io/badge/Sponsor_%40sobamemil-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white&labelColor=1b2430" alt="Sponsor @sobamemil on GitHub" height="44" />
  </a>
</p>

## 라이선스

이 프로젝트는 [GNU General Public License v3.0 (GPL-3.0)](LICENSE) 라이선스로 배포됩니다.

# 설치 상세 가이드

Open Wallpad는 **코맥스(Commax) 안드로이드 월패드**와 **일반 안드로이드 태블릿(Android 7.1.1 이상)** 모두에 설치할 수 있습니다.  
최초 1회 설치만 완료하면, 이후 버전 업그레이드는 월패드 화면의 **설정 → 업데이트 확인**에서 PC 없이 진행할 수 있습니다.

---

## 목차
1. [사전 준비](#1-사전-준비)
2. [코맥스 월패드 설치 (무선 ADB)](#2-코맥스-월패드-설치-무선-adb)
3. [일반 안드로이드 태블릿 설치](#3-일반-안드로이드-태블릿-설치)
4. [초기 실행 및 스마트폰 웹 설정 연결](#4-초기-실행-및-스마트폰-웹-설정-연결)
5. [업데이트 및 삭제](#5-업데이트-및-삭제)

---

## 1. 사전 준비 (PC 명령 창 열기 및 ADB 설치)

코맥스 월패드에 설치할 때만 최초 1회 PC가 필요합니다. APK 파일을 브라우저로 따로 내려받지 않고 명령 창에서 바로 다운로드해 설치할 수 있습니다.

1. **PC 명령 창 열기**
   - **Windows**: 키보드 `Win + R` 누르기 → `cmd` 입력 → **엔터** (또는 시작 메뉴에서 `명령 프롬프트` 검색)
   - **macOS**: `Command + Space` 누르기 → `터미널` 검색 → **엔터**
2. **ADB 도구 설치 (최초 1회)**
   - **Windows**: 위 `cmd` 창에 아래 명령을 입력한 뒤, 설치가 끝나면 `cmd` 창을 닫고 다시 엽니다.
     ```bash
     winget install Google.PlatformTools
     ```
     (만약 `winget`이 안 된다면 [Android Platform Tools 공식 다운로드](https://developer.android.com/tools/releases/platform-tools) 압축을 푼 폴더에서 명령 프롬프트를 여세요.)
   - **macOS**: 터미널에서 아래 명령을 실행합니다.
     ```bash
     brew install --cask android-platform-tools
     ```

---

## 2. 코맥스 월패드 설치 (유선 또는 무선 ADB)

> 무선 ADB를 쓰려면 월패드와 PC가 **같은 홈 Wi-Fi 공유기**에 연결되어 있어야 합니다. USB 케이블로 직접 연결한 경우 `adb connect` 줄만 건너뛰면 됩니다.

### Step 1. 월패드 Wi-Fi IP 확인 및 ADB 임시 활성화
1. 월패드 순정 홈 화면에서 **설정 → Wi-Fi**로 이동해 홈 공유기에 연결하고 할당된 IP 주소(예: `192.168.0.50`)를 메모합니다.
2. **설정 → 연결**에서 관리자 비밀번호(코맥스 기준 보통 `2580`)를 입력해 들어간 뒤, 맨 아래 **코맥스 설정**을 여러 번 연타해 `Enable SSH, FTP, ADB` 항목을 켭니다.

### Step 2. PC 명령 창에서 다운로드 및 설치
1단계에서 연 명령 창(`cmd` 또는 `터미널`)에 아래 명령을 순서대로 복사해 실행합니다. (`<월패드_WiFi_IP>`를 Step 1에서 확인한 IP로 바꾸세요.)

```bash
# 1. 최신 Open Wallpad APK 바로 내려받기
curl -L -o wallpad-home.apk https://github.com/sobamemil/open-wallpad/releases/latest/download/wallpad-home.apk

# 2. 월패드 무선 ADB 연결 (코맥스 기본 포트: 8874 / USB 유선 연결 시 생략)
adb connect <월패드_WiFi_IP>:8874

# 3. 연결 확인 ("<IP>:8874  device"가 표시되어야 함)
adb devices

# 4. 추후 앱 내 1탭 OTA 업데이트를 위해 알 수 없는 출처 허용 (최초 1회)
adb shell settings put secure install_non_market_apps 1

# 5. Open Wallpad APK 설치
adb install -r wallpad-home.apk
```

> (선택) 무결성을 직접 확인하려면 [GitHub Releases](https://github.com/sobamemil/open-wallpad/releases/latest)의 `wallpad-home.apk.sha256` 값과 비교하세요. (`macOS`: `shasum -a 256 wallpad-home.apk` / `Windows`: `certutil -hashfile wallpad-home.apk SHA256`)

> [!TIP]
> `adb connect`가 시간 초과로 멈추거나 `offline`으로 표시된다면, 월패드 설정에서 **`Enable SSH, FTP, ADB` 스위치를 한 번 껐다가 다시 켠 직후** 연결해 보세요. 코맥스 `adbd`는 일정 시간 유휴 상태가 되면 응답을 멈추는 특성이 있습니다.

### Step 3. 설치 후 필수 보안 조치

> [!CAUTION]
> **반드시 ADB를 다시 끄세요!**  
> Open Wallpad 앱 실행과 초기 화면 확인이 끝나면, 월패드 설정으로 돌아가 **`Enable SSH, FTP, ADB`를 반드시 꺼야 합니다.** ADB·SSH·FTP를 계속 열어두면 같은 Wi-Fi 네트워크의 다른 기기에서 월패드 제어 권한에 접근할 수 있습니다.

---

## 3. 일반 안드로이드 태블릿 설치

코맥스 월패드가 아닌 일반 안드로이드 태블릿(Galaxy Tab, Lenovo Tab 등 Android 7.1.1 이상)에서는 ADB 없이 바로 설치할 수 있습니다.

1. 태블릿 웹 브라우저에서 [GitHub Releases](https://github.com/sobamemil/open-wallpad/releases/latest)에 접속해 `wallpad-home.apk`를 다운로드합니다.
2. 다운로드한 APK 파일을 눌러 설치합니다. (최초 1회 **"이 출처 허용"** 권한을 켜야 합니다.)
3. 실행 시 비코맥스 환경을 자동 감지해 **`GenericTabletDriver`**로 안전하게 동작하며, 가로 해상도에 맞게 화면이 자동 맞춤됩니다.

---

## 4. 초기 실행 및 스마트폰 웹 설정 연결

1. 설치된 **Open Wallpad** 앱을 실행합니다.
   - 코맥스 월패드에서는 별도 설정 없이도 조명·난방·환기·콘센트 등 연결된 기기가 자동으로 표시되며, 현재 위치 기반 Open-Meteo 날씨가 자동으로 불러와집니다.
2. 기기 이름을 바꾸거나 Home Assistant를 연동하려면:
   - 화면 우측 상단 **설정** 버튼을 누릅니다.
   - **QR · PIN 보기**를 누릅니다. (보안을 위해 평소에는 `PIN ••••••`로 가려져 있습니다.)
   - 같은 홈 Wi-Fi에 연결된 스마트폰으로 QR 코드를 스캔하거나 표시된 `http://<월패드IP>:8090` 주소에 접속해 6자리 PIN을 입력합니다.

자세한 설정 항목은 [설정 및 HA·MQTT 연동 가이드](CONFIGURATION.md)를 참고하세요.

---

## 5. 업데이트 및 삭제

### 앱 내 업데이트 (권장)
- 새 버전이 출시되면 상단 바에 **업데이트** 배지가 표시됩니다.
- **설정 → 업데이트 확인 → 지금 업데이트**를 누르면 SHA-256과 서명 인증서를 자동 검증한 뒤 설치 화면이 열립니다.
- 안드로이드 7.1.1(API 25)에서 `알 수 없는 출처 허용 필요` 안내가 나오면 위 Step 2의 `install_non_market_apps 1` 명령을 1회만 실행해 주세요.

### 앱 삭제
- **코맥스 월패드**: ADB를 잠시 켠 뒤 `adb uninstall com.sobamemil.wallpad` 실행 후 ADB를 다시 끕니다. (순정 코맥스 홈 앱은 건드리지 않으므로 원래 상태로 그대로 돌아갑니다.)
- **일반 태블릿**: 안드로이드 설정 → 애플리케이션 → Open Wallpad → 제거.

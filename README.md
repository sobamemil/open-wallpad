# Open Wallpad (`open-wallpad`)

멀티벤더 안드로이드 월패드와 일반 안드로이드 태블릿을 위한 **오픈소스 네이티브 대시보드**입니다.  
`WallpadDriver` 플러그인 아키텍처를 기반으로 **코맥스(Commax) 월패드를 우선 지원**하며, 향후 다른 제조사 드라이버(`KocomDriver`, `SamsungDriver`, `HyundaiDriver`, `BestinDriver`)와 **일반 안드로이드 태블릿 모드(`GenericTabletDriver`)**를 UI·서비스·MQTT·웹 설정 수정 없이 확장할 수 있습니다.  
Home Assistant 없이 **단독 월패드 모드**로도 바로 사용할 수 있고, 필요하면 **Home Assistant / MQTT 연동 모드**로 확장할 수 있습니다.

## 주요 특징
- **화면 테마**는 에펠탑 일러스트가 있는 Ligne Claire를 사용합니다. 주간·야간 자동 전환과 고정 모드를 지원합니다.
- **멀티벤더 드라이버 & 일반 태블릿 모드**: 실행 시 코맥스 PAM 환경을 자동 감지(`PamManager`)하고, 비코맥스 안드로이드 태블릿에서는 `GenericTabletDriver`로 안전하게 폴백해 순정 홈/CCTV 버튼과 하드웨어 의존 호출을 숨깁니다.
- **단독 모드 & HA 연동 모드 지원**: HA가 없어도 월패드 드라이버 기기(조명, 디머, 난방, 시스템 에어컨, 커튼, 도어락, 전열교환기, 공기청정기, 가스밸브 잠금, 대기전력 콘센트, 방범 구역)와 무료 Open-Meteo 날씨·미세먼지·예보를 바로 표시합니다.
- **제로 하드코딩 / 개인정보 미포함**: 소스 코드에 개인 IP, 도메인, 토큰, 특정 기기 엔티티가 포함되어 있지 않습니다. `local_config.json` 없이도 빈 설정(`{}`)으로 깨끗하게 빌드됩니다.
- **스마트폰 웹 설정 UI (`http://<월패드IP>:8090`)**: 월패드 Wi-Fi(`wlan0`) 내부망에서만 열리며, 6–8자리 PIN 인증(5회 실패 시 5분 잠금)을 통해 기기 이름·방 그룹·숨김, HA 기기 선택, 날씨 지역, 앱 업데이트, JSON 백업/복원을 설정할 수 있습니다.
- **일괄 소등 / 소등 해제 토글**: 일괄 소등 후 다시 눌러 소등 상태를 해제할 수 있습니다.
- **GitHub Releases 앱 업데이트**: SHA-256 무결성 검증을 거쳐 1탭 설치 또는 Device Owner 무터치 자동 업데이트를 지원합니다.

## 빠른 설치 (무선 ADB)
1. 월패드 코맥스 설정에서 개발자 옵션의 `Enable SSH, FTP, ADB`를 잠시 켭니다.
2. 같은 공유기(Wi-Fi)에 연결된 PC에서 아래 명령으로 APK를 설치합니다.
   ```bash
   adb connect <월패드_WiFi_IP>:8874
   adb shell settings put secure install_non_market_apps 1
   adb install -r wallpad-home.apk
   ```
3. **보안 경고: 설치 및 초기 점검이 끝나면 반드시 월패드 설정에서 `Enable SSH, FTP, ADB`를 다시 끄세요.** ADB/SSH/FTP를 상시 열어두면 같은 네트워크의 다른 기기에서 월패드 제어 권한에 접근할 수 있습니다.

## 스마트폰 웹 설정 방법
1. 월패드 앱 우측 상단 **설정** 버튼을 누릅니다.
2. **QR · PIN 보기**를 눌러 접속 주소와 PIN을 확인합니다. 평소에는 PIN이 가려져 있습니다.
3. 홈 Wi-Fi에 연결된 스마트폰으로 QR 코드를 스캔하거나 표시된 주소에 접속해 PIN을 입력합니다.
4. 동작 모드(단독/HA 연동), 날씨 도시, 월패드 기기 이름·숨김, HA 기기 체크박스, GitHub 업데이트 저장소(`owner/repo`)를 설정합니다.

> **보안 안내**: 웹 설정 서버는 아파트 공용망(`eth0`)이 아닌 홈 Wi-Fi(`wlan0`) 인터페이스에만 바인딩되며, 백업 JSON에는 원본 토큰이나 비밀번호가 절대 포함되지 않습니다.

## 자동 업데이트 (선택: Device Owner 무터치 설치)
일반 설치에서는 새 버전이 감지되면 상단 알림 배지가 표시되고 **지금 업데이트** 버튼을 눌러 1탭으로 설치할 수 있습니다.  
`AppUpdater`는 `DevicePolicyManager.isDeviceOwnerApp()`이 활성화된 환경에서 `PackageInstaller.Session` 무터치 자동 설치를 지원합니다. *(Device Owner 프로비저닝용 `DeviceAdminReceiver` 컴포넌트는 추후 릴리즈에서 별도 추가 예정이며, 미등록 상태에서도 1탭 업데이트는 정상 동작합니다.)*

## 직접 빌드
```bash
cd wallpad_app
./build.sh
./test/run_tests.sh
```
- Java 8 타깃(`javac --release 8`), Android API 25(`minSdkVersion=25`, `targetSdkVersion=25`), 외부 라이브러리 0개.
- `local_config.json`은 `.gitignore` 처리되어 있으며 없어도 빌드됩니다.

## 후원 (GitHub Sponsors)
이 프로젝트가 도움이 되셨다면 저장소 상단의 **GitHub Sponsors**로 응원해 주세요. 이슈 제보와 PR도 환영합니다!

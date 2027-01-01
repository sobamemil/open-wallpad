# 시스템 아키텍처 및 드라이버 확장 가이드

Open Wallpad는 저사양 임베디드 안드로이드(Android 7.1.1 / Mali-400 MP2)에서도 빠르고 안정적으로 동작하면서, 여러 월패드 제조사로 쉽게 확장할 수 있도록 **무의존성(Zero External Dependencies) + 드라이버 플러그인 + FCIS(Functional Core, Imperative Shell)** 구조로 설계했습니다.

---

## 1. 전체 계층 구조

```mermaid
flowchart TB
    subgraph Presentation["UI 계층 (순수 네이티브, WebView 없음)"]
        MA["MainActivity\n다해상도 뷰포트 스케일링"]
        GL["WeatherSceneGlView\nOpenGL ES 2.0 날씨/대기 배경"]
        CV["WallpadCanvasView\n7-Layer DisplayList 호스트"]
        SM["WallpadStateModel\n동적 기기 모델 + Dirty Signature"]
        MA --> GL
        MA --> CV
        CV --> SM
    end

    subgraph Core["서비스 · 브리지 계층"]
        SVC["WallpadBridgeService\n상태 통합 및 이벤트 라우팅"]
        CFG["Config & DeviceCustomization\nSharedPreferences + 제로 하드코딩"]
        NG["NetworkGuard\n네트워크 경계 · 이스케이프 · 마스킹"]
        SVC --> CFG
        SVC --> NG
    end

    subgraph Drivers["월패드 드라이버 계층 (WallpadDriver)"]
        FAC["WallpadDriverFactory\n런타임 환경 자동 감지"]
        PAM["PamManager\n코맥스 PAM AIDL + cmxdb.db"]
        GEN["GenericTabletDriver\n일반 안드로이드 태블릿 폴백"]
        FUT["향후 드라이버\nKocom / Samsung / Hyundai / Bestin"]
        FAC --> PAM
        FAC --> GEN
        FAC -.-> FUT
    end

    subgraph External["외부 · 로컬 통신"]
        WEB["LocalConfigServer :8090\nwlan0 전용 + PIN 인증"]
        HA["HaRestClient\n실시간 WebSocket + REST"]
        MQTT["MqttBridgeClient\nHA Auto-Discovery"]
        OM["OpenMeteoWeatherClient\n무료 날씨 · 미세먼지"]
        UPD["AppUpdater\nGitHub Releases + SHA-256"]
    end

    MA <--> SVC
    SVC <--> FAC
    SVC <--> WEB
    SVC <--> HA
    SVC <--> MQTT
    SVC <--> OM
    SVC <--> UPD
```

---

## 2. `WallpadDriver` 멀티벤더 플러그인 구조

모든 UI 렌더러(`WallpadTabRenderer`, `WallpadModalRenderer`), 서비스(`WallpadBridgeService`), MQTT 브리지(`MqttBridgeClient`), 웹 설정 UI(`LocalConfigServer`)는 특정 제조사 클래스가 아닌 [`WallpadDriver`](../wallpad_app/src/com/sobamemil/wallpad/WallpadDriver.java) 인터페이스에만 의존합니다.

### 런타임 자동 선택 (`WallpadDriverFactory`)
앱 시작 시 [`WallpadDriverFactory.create()`](../wallpad_app/src/com/sobamemil/wallpad/WallpadDriver.java)가 실행 환경을 확인합니다.
- `com.commax.pam.service` 패키지 또는 `/data/commax/app/var/cmxdb.db`가 존재하면 **`PamManager`**(코맥스 드라이버)를 로드합니다.
- 비코맥스 환경(일반 안드로이드 태블릿 등)에서는 **`GenericTabletDriver`**로 안전하게 폴백하며, 코맥스 전용 SIP/방문자 감시 스레드와 순정 홈/CCTV 버튼을 자동으로 비활성화합니다.

### 새 제조사 드라이버 추가 절차
코콤(Kocom), 삼성(Samsung), 현대(Hyundai), 베스틴(Bestin) 등 새 제조사 드라이버를 추가할 때는 다음 3단계만 구현하면 됩니다.

1. `WallpadDriver` 인터페이스를 구현하는 클래스 작성 (예: `KocomDriver.java`)
   - `getDriverId()`, `getVendorName()`, `getVendorLabelKo()`, `getModelLabel()` 반환
   - `buildUiSnapshot()`이 표준 JSON 스키마(`lights`, `heaters`, `aircons`, `curtains`, `doorLock`, `fan`, `airCleaner`, `gas`, `outlets`, `airQuality`, `securityZones`, `capabilities`)를 반환하도록 매핑
   - `sendCommand()`에서 가스밸브 원격 열기 차단 등 안전 가드 유지
2. `WallpadDriverFactory`에 해당 제조사 감지 조건 추가
3. `UniversalWallpadTest.java`에 드라이버 선택 및 스냅샷 단위 테스트 추가

---

## 3. UI 렌더링 및 다해상도 지원

- **7-Child DisplayList 분리 (`WallpadCanvasView`)**:
  - 상단 바, 5개 탭, 홈 최근 조명 영역, 오버레이(대기·취침·모달·배너)를 별도 View로 분리하고 상태 해시(`compute*Sig`)가 바뀐 영역만 선택적으로 `invalidate()`합니다.
- **비동기 비트맵 캐시 (`NativeArtCache`)**:
  - 카드 배경 및 조명 타일 비트맵을 백그라운드 스레드에서 `RGB_565`로 디코딩하고, `onTrimMemory` 및 `detach` 시 안전하게 해제합니다.
- **다해상도 자동 맞춤 (`MainActivity.computeViewportLayout`)**:
  - 논리 좌표계 `1920x1080`을 기준으로 `1920x1080` 화면에서는 1:1 네이티브로 렌더링합니다.
  - `1280x800`, `1024x600`, `2560x1600` 등 다른 가로 해상도에서는 화면 비율을 유지하며 중앙 맞춤 스케일링하고, `WeatherSceneGlView`의 물리 Surface 크기도 동일 비율로 동기화합니다.

---

## 4. 보안 경계 요약

- **인터페이스 격리 (`NetworkGuard`)**: 웹 설정 서버(`:8090`)는 `wlan0` IPv4에만 바인딩되며, 아파트 공용망(`eth0`) 서브넷에서 들어오는 요청을 거부합니다.
- **아웃바운드 URL 검증**:
  - 사설 LAN 호스트(`10.x`, `172.16–31.x`, `192.168.x`, `.local`)만 평문 HTTP 허용
  - 외부 인터넷 요청(GitHub, Open-Meteo, 외부 HA, 크래시 엔드포인트)은 HTTPS만 허용
  - MQTT 브로커는 DNS 리바인딩 방지를 위해 해석된 IP를 검증한 뒤 직접 연결
- **API 25 최신 루트 CA 번들링**: Android 7.1.1의 만료된 시스템 인증서 문제를 해결하기 위해 `res/raw/bundled_roots.pem`(ISRG Root X1/X2, GTS Root R1/R4, Sectigo, DigiCert)을 `network_security_config.xml`에 신뢰 앵커로 포함합니다.
- **안전 가드**: 가스밸브 원격 열기 금지, MQTT 원격 문열기 물리 터치스크린 전용 ON/OFF 토글(기본 ON, 웹 API 쓰기 차단), OTA 업데이트 SHA-256 + 서명 인증서 일치 검증.

---

## 5. 빌드 파이프라인 (외부 의존성 0개)

`wallpad_app/build.sh`는 Gradle이나 외부 Maven 저장소 없이 Android SDK 표준 도구만으로 APK를 생성합니다.

1. `aapt2 compile` & `aapt2 link`: 리소스·에셋 패키징 및 `R.java` 생성 (`local_config.json`이 없으면 빈 `{}` 생성)
2. `javac --release 8`: Java 8 바이트코드 컴파일
3. `d8 --min-api 25`: DEX 변환
4. `zipalign` & `apksigner`: 정렬 및 APK 서명·검증

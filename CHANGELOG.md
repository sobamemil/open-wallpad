# Changelog

이 프로젝트의 주요 변경 사항을 [Keep a Changelog](https://keepachangelog.com/ko/1.1.0/) 형식으로 기록합니다.  
버전 번호는 [Semantic Versioning](https://semver.org/)을 따릅니다.

## [1.0.6] - 2026-12-26

### Fixed
- 가전 탭의 모든 카드가 전력계 배경과 고정 크기로 표시되던 버그 수정: 세탁기·건조기·로봇청소기·냉장고·음식물처리기·전기매트 등 기기별 전용 Ligne Claire 일러스트를 자동 매칭하고, 기기 수(1–6개)에 맞춰 화면 전체를 빈 공간 없이 동적 배치하도록 개선
- 대기화면 달 위상 계산 기준일(`knownNewMoonMs`)이 보름달 날짜로 반전되어 있던 버그 수정 (천문 삭 기준일 적용으로 실제 보름달·초승달 위상 실시간 정확 반영 및 보름달 경계선 정리)

## [1.0.5] - 2026-12-26

### Added
- 전용 월패드 환경에서 ADB 1회 설정으로 완전 무터치 자동 업데이트를 사용할 수 있도록 `WallpadDeviceAdminReceiver` 추가

### Changed
- 업데이트 시 버전별 파일명(`wallpad-home-v<ver>.apk`)을 사용하고 이전 임시 APK를 정리해 Android 7.1.1 패키지 설치기 캐시 충돌 방지
- 스마트폰 웹 설정(`:8090`) 업데이트 탭에서 일반 사용자에게 불필요한 기술 상태 문구 제거
- 포그라운드 알림 제목을 `Open Wallpad`로 통일

## [1.0.4] - 2026-12-26

### Fixed
- 자동 날씨 위치 감지가 반경 200 km 이내 수도권·지방 좌표를 무조건 `서울`로 덮어쓰던 버그 수정 (한국 주요 60+ 시·군 프리셋 확장, 반경 약 18 km 정밀 매칭, 영문 도시명 한글 변환)
- HA 연동 설정을 저장하거나 복원할 때 이전 IP 기반 위치 캐시를 즉시 비워 HA 홈 좌표를 바로 반영하도록 수정
- 로컬 빌드 내장 설정(`assets/config.json`)이 있는 기기에서 공개 OTA 업데이트 시 설정이 유실되지 않도록 `SharedPreferences` 자동 이관 추가

### Changed
- 스마트폰 웹 설정(`:8090`)에서 불필요한 HA/MQTT 별도 ON/OFF 체크박스를 제거하고, URL·호스트 입력 시 자동 연동(비우면 자동 해제)되도록 단순화
- 날씨 설정 탭에 현재 자동 감지된 지역 배지 표시 추가

## [1.0.3] - 2026-12-26

### Added
- 기본 선택형 오류·진단 리포트 수신 주소(Sentry DSN) 내장: 월패드 오류 팝업의 **보내기** 및 스마트폰 웹 설정 **백업·복원 → 진단 정보 전송** 버튼으로 개인정보가 제거된 리포트를 바로 전송 가능 (자동 전송 없음, 웹 설정에서 수신 주소 변경·삭제 가능)
- 프로젝트 후원 링크(`Buy Me a Coffee`, `GitHub Sponsors`) 추가

### Changed
- 냉난방 탭의 보조 HA 냉난방 카드 헤더 문구를 범용 표현(`HA 냉난방`)으로 정리

## [1.0.2] - 2026-12-26

### Added
- 비-1920x1080 월패드 및 안드로이드 태블릿(`1280x800`, `1024x600`, `2560x1600` 등)을 위한 비율 유지 자동 뷰포트 스케일링 추가
- 현재 위치 자동 날씨 감지(HA 홈 좌표 우선, 네트워크 IP 폴백) 및 웹 설정 토글 추가
- 온디맨드 **QR · PIN 보기** 전용 모달(평소 PIN 마스킹) 및 Android API 25 알 수 없는 출처 설치 가드 추가
- 프로젝트 설치 가이드(`docs/INSTALL.md`), 설정 가이드(`docs/CONFIGURATION.md`), 아키텍처(`docs/ARCHITECTURE.md`), 문제 해결(`docs/TROUBLESHOOTING.md`), 기여/보안 문서 및 GitHub 이슈·PR 템플릿 추가

### Changed
- 홈 화면 카드, 탭 패널, 대기 화면, 설정 모달 전체를 지원 기기·연동 상태 기반으로 동적 구성하도록 개선 (미지원·미연동 기능은 완전히 숨기고 지원 카드가 남은 영역을 자동 확장)
- 첫 공개 배포에서 기본 Ligne Claire 에펠탑 테마를 단일 기본 테마로 정리하고 원본 1920x1080 일러스트 및 선명한 텍스트 힌팅 적용
- `GenericTabletDriver` 실행 시 코맥스 전용 SIP/방문자 백그라운드 감시 스레드 비활성화 및 상단 상태 표시 개선
- `wallpad_app/test/run_tests.sh`가 클린 체크아웃 직후(`./build.sh` 실행 전)에도 단독 동작하도록 개선

### Fixed
- 메인 스레드 비트맵 캐시 미스를 비동기 로딩과 `attach`/`detach` 생명주기 정리로 개선
- 잘린 HTTP 본문(`Incomplete request body`) 즉시 `400` 차단 추가
- 웹 설정 로그인 화면의 PIN 확인 경로 안내 문구 동기화

## [1.0.1] - 2026-12-26

### Fixed
- `AppUpdater`의 `Accept` 헤더 설정 시점 오류(`IllegalStateException`) 수정
- Android 7.1.1(API 25) 환경을 위한 최신 루트 CA(`bundled_roots.pem`) 번들링 추가
- 기본 업데이트 저장소(`sobamemil/open-wallpad`) 및 API 25 설치 인텐트 호환성 보강

## [1.0.0] - 2026-12-25

### Added
- 순수 네이티브 Canvas + OpenGL ES 2.0 대시보드 최초 공개
- `WallpadDriver` 멀티벤더 추상화(`PamManager` 코맥스 드라이버, `GenericTabletDriver` 폴백)
- 단독 모드(Open-Meteo 무료 날씨·미세먼지·예보) 및 Home Assistant WebSocket / MQTT Auto-Discovery 연동
- 홈 Wi-Fi(`wlan0`) 전용 스마트폰 웹 설정 서버(`:8090`) 및 PIN 인증·백업/복원
- GitHub Releases OTA 업데이트(SHA-256 + 서명 인증서 검증) 및 선택형 크래시 리포트
- GNU GPL-3.0 라이선스 적용

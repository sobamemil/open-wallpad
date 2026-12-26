# Contributing to Open Wallpad

Open Wallpad 프로젝트에 관심을 가져 주셔서 감사합니다! 버그 제보, 문서 개선, 새 월패드 제조사 드라이버 구현 등 모든 기여를 환영합니다.

## 버그 제보 및 기기 지원 요청

- **버그 제보**: GitHub Issues의 **Bug Report** 템플릿을 사용해 주세요.
  - 스마트폰 웹 설정(`:8090`) → **백업·복원 → 진단 정보 복사** JSON을 함께 첨부해 주시면 원인 파악이 훨씬 빠릅니다. (진단 JSON에는 개인 IP, 토큰, 비밀번호, 세대 정보, 기기 별칭이 자동으로 제외됩니다.)
- **새 월패드 모델/제조사 지원**: **Device / Vendor Support** 템플릿으로 제조사, 모델명, 안드로이드 버전, 화면 해상도를 공유해 주세요.

## 로컬 개발 환경 준비

### 필수 도구
- **JDK 17 이상** (`javac --release 8` 지원)
- **Android SDK** (`ANDROID_SDK_ROOT` 또는 `ANDROID_HOME` 설정)
  - `platforms;android-35`
  - `build-tools;35.0.0`

### 빌드 및 테스트 실행

```bash
cd wallpad_app

# 단위 테스트 + 실제 루프백 HTTP E2E 테스트 (클린 체크아웃 상태에서 바로 실행 가능)
./test/run_tests.sh

# 클린 APK 빌드 (local_config.json 없이 단독 모드 기본값으로 빌드)
./build.sh
```

## 코드 및 PR 규칙

1. **제로 하드코딩 & 개인정보 금지**:
   - 소스 코드, 테스트, 스크린샷, 문서에 개인 IP, 도메인, 액세스 토큰, 키스토어, 동·호수, 개인 기기 엔티티 ID를 절대 포함하지 마세요.
   - 로컬 개발용 `wallpad_app/local_config.json`, `wallpad_app/assets/config.json`, `wallpad_app/keystore.jks`는 `.gitignore` 처리되어 있으며 커밋하면 안 됩니다.
2. **외부 라이브러리 무의존성 유지**:
   - 저사양 Android 7.1.1(API 25) 호환성과 작은 APK 크기를 위해 Java 8 표준 라이브러리와 Android SDK API만 사용합니다.
3. **보안 불변식 유지**:
   - `LocalConfigServer`의 `wlan0` 전용 바인딩과 PIN/CSRF/Host 검증을 우회하지 마세요.
   - 가스밸브 원격 열기 차단 및 MQTT 원격 문열기 물리 터치스크린 전용 가드를 유지하세요.
   - `NetworkGuard`의 사설 LAN / HTTPS 검증 정책을 약화시키지 마세요.
4. **커밋 메시지**:
   - 영어 Conventional Commits 형식을 사용합니다 (`feat:`, `fix:`, `refactor:`, `docs:`, `test:`, `chore:`, `perf:`).
5. **PR 제출 전 확인**:
   - `./build.sh` 및 `./test/run_tests.sh`가 로컬에서 오류 없이 통과해야 합니다.
   - 동작 변경 시 `README.md`와 `docs/` 문서를 함께 동기화해 주세요.

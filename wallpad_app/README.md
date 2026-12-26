# `wallpad_app` (Android Native Module)

`Open Wallpad`의 순수 네이티브 안드로이드 앱 소스 디렉터리입니다.  
프로젝트 전체 소개, 스크린샷, 사용자 설치 및 설정 방법은 루트 [README.md](../README.md)와 [docs/](../docs/) 문서를 참고하세요.

## 디렉터리 구조

```text
wallpad_app/
├── AndroidManifest.xml         # API 25 매니페스트, 서비스, FileProvider
├── build.sh                    # 무의존성 aapt2 + javac + d8 + apksigner 빌드 스크립트
├── local_config.example.json   # 로컬 개발용 선택 설정 예시 (실제 파일 local_config.json은 gitignored)
├── assets/                     # Pretendard 폰트 및 Ligne Claire 일러스트 에셋
├── res/                        # 앱 아이콘, 스타일, bundled_roots.pem(API 25 최신 루트 CA)
├── src/com/sobamemil/wallpad/  # 서비스, 드라이버, 네트워크 보안, 웹 설정 서버, 업데이터
│   └── ui/                     # Canvas 렌더러, 상태 모델, 모달, 비트맵 캐시, QR 인코더
└── test/                       # JVM 단위 테스트 + 실제 루프백 HTTP E2E 테스트
```

## 빌드 및 테스트

### 요구 사항
- JDK 17 이상 (`javac --release 8` 지원)
- Android SDK (`ANDROID_SDK_ROOT` 또는 `ANDROID_HOME` 환경 변수 설정)
  - `platforms;android-35`
  - `build-tools;35.0.0`

### 실행 명령

```bash
# 1) 테스트 실행 (빌드 전 클린 체크아웃 상태에서도 단독 실행 가능)
./test/run_tests.sh

# 2) APK 빌드 (build/wallpad-home.apk 생성)
./build.sh
```

- `keystore.jks`가 없으면 `build.sh`가 개발용 임시 키스토어를 자동 생성합니다.
- 기존 키스토어로 릴리즈 서명할 때는 `WALLPAD_KEYSTORE_PASS` 환경 변수(필요 시 `WALLPAD_KEY_ALIAS`)를 지정해야 합니다.
- `local_config.json`은 커밋하지 마세요(`.gitignore` 등록됨). 파일이 없으면 빈 설정(`{}`)으로 안전하게 빌드됩니다.

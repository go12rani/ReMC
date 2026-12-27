# ReMC

안 쓰는 안드로이드 폰으로 **Minecraft: Java Edition** 서버를 열어주는 오픈소스 앱. (개발 중)

- 서버 종류·버전 선택: Paper, Purpur, Folia, Fabric, Forge, NeoForge, 바닐라 (공식 배포처에서 실행 시 다운로드)
- 서버 여러 개(각자 폴더), 종류·버전 변경 시 자동 백업
- 상태 대시보드: 접속자·TPS·CPU·메모리·발열·배터리
- 게임 설정: 난이도·게임 모드·최대 인원·화이트리스트 등을 스위치/목록으로, 플레이어 관리(OP·화이트리스트·킥·차단) — 폰과 웹 제어판 모두
- 원격 제어(선택): 같은 Wi-Fi 웹 제어판(비밀번호), RCON
- 외부 접속: playit.gg 터널

설계/함정/진행 상황은 [CLAUDE.md](CLAUDE.md) 참고.

## 받기
[릴리즈 페이지](https://github.com/go12rani/remc/releases/latest)에서 APK를 내려받아 설치하세요 (Android 10 이상, 64비트 ARM).

## 빌드
```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties
./scripts/build-launcher.sh && ./scripts/build-playit.sh && ./scripts/fetch-termux-jre.sh   # NDK 런처 + playit 에이전트(소스 빌드) + JDK 25
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 테스트 (폰 없이)
```bash
./gradlew :app:testDebugUnitTest                          # Robolectric + 가짜 마크 서버 + (node/Playwright 있으면) 웹 제어판 E2E
./gradlew :app:testDebugUnitTest -Premc.shots=build/shots # 화면 PNG 저장
./gradlew :app:testDebugUnitTest -Premc.live=true --tests '*Live*'   # 실제 다운로드 API·실제 Paper 서버(네트워크 필요)
```

## 릴리즈
`app/build.gradle.kts`의 `versionCode`·`versionName`을 올리고 `docs/releases/vX.Y.Z.md`를 쓴 뒤 `vX.Y.Z` 태그를 푸시하거나 GitHub에서 그 이름으로 릴리즈를 만들면, GitHub Actions가 테스트 → 전체 APK 빌드 → 서명 → 릴리즈 게시까지 합니다.
서명 키는 `signing-key`라는 **초안(draft) 릴리즈**에 있습니다. 공개하거나 지우지 마세요(지우면 기존 사용자가 업데이트할 수 없음).

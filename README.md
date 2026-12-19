# ReMC

안 쓰는 안드로이드 폰으로 **Minecraft: Java Edition** 서버를 열어주는 오픈소스 앱. (개발 중)

- 서버 종류·버전 선택: Paper, Purpur, Folia, Fabric, Forge, NeoForge, 바닐라 (공식 배포처에서 실행 시 다운로드)
- 서버 여러 개(각자 폴더), 종류·버전 변경 시 자동 백업
- 상태 대시보드: 접속자·TPS·CPU·메모리·발열·배터리
- 게임 설정: 난이도·게임 모드·최대 인원·화이트리스트 등을 스위치/목록으로, 플레이어 관리(OP·화이트리스트·킥·차단) — 폰과 웹 제어판 모두
- 원격 제어(선택): 같은 Wi-Fi 웹 제어판(비밀번호), RCON
- 외부 접속: playit.gg 터널

설계/함정/진행 상황은 [CLAUDE.md](CLAUDE.md) 참고.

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


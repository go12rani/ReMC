# ReMC

안 쓰는 안드로이드 폰으로 **Minecraft: Java Edition** 서버를 열어주는 오픈소스 앱. (개발 중 — 현재 Step 2: JVM PoC)

설계/함정/진행 상황은 [CLAUDE.md](CLAUDE.md) 참고.

## 빌드
```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties
./scripts/build-launcher.sh && ./scripts/build-playit.sh && ./scripts/fetch-termux-jre.sh   # NDK 런처 + playit 에이전트(소스 빌드) + JDK 25
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

# ReMC

안 쓰는 안드로이드 폰으로 **Minecraft: Java Edition** 서버를 열어주는 오픈소스 앱. (개발 중 — 현재 Step 2: JRE PoC)

설계/함정/진행 상황은 [CLAUDE.md](CLAUDE.md) 참고.

## 빌드
```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties
./scripts/pack-jre.sh /path/to/jre21-aarch64.tar.xz   # JRE 번들 (아래 CLAUDE.md "JRE sourcing")
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

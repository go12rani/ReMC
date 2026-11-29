# CLAUDE.md — remc

안 쓰는 안드로이드 폰(aarch64, Android 10+)을 마인크래프트 **자바판** 서버로 만드는 앱. 베드락은 범위 밖.
목표: 설치 → 버튼 한 번 → 부팅 → 접속 주소 표시.

## 설계 결정
- **얇은 Kotlin 셸**: 포그라운드 서비스, wake lock, 서버 프로세스 관리만. UI는 웹.
- 앱 안 로컬 HTTP 서버(NanoHTTPD 또는 Ktor, 8080)가 React+Vite+shadcn/ui 대시보드를 서빙. WebView로 표시 + 같은 Wi-Fi PC 브라우저에서도 접속.
- **자바 실행**: aarch64 JRE를 `jniLibs`에 넣고 `nativeLibraryDir`에서 실행 (Android 10+ 앱 데이터 폴더 exec 금지 우회).
- 서버는 Paper 기본. 폰 RAM으로 `-Xmx`/`view-distance` 자동 결정.
- 외부 접속: playit.gg 에이전트를 같은 방식으로 번들.
- 배포: GitHub APK 우선, F-Droid 목표 (→ 번들 바이너리의 출처/재현성/라이선스를 명시해야 함).
- minSdk 29, targetSdk 34, arm64-v8a only. 패키지 `dev.remc.app`.

## JRE 실행 방식 (Step 2에서 구현)
nativeLibraryDir 은 **평평**하고 파일명이 `lib*.so` 여야만 설치 시 추출된다. JRE 는 트리가 필요하다.
1. `scripts/pack-jre.sh` 가 JRE 를 평탄화해 `jniLibs/arm64-v8a/` 에 넣고 `assets/jre-manifest.txt`(원래 경로 → lib 이름)를 생성.
   - `bin/java`→`libjava_exec.so`, `lib/modules`→`libmodules.so`, 고유한 `*.so`는 이름 유지(DT_NEEDED soname 때문에 필수), 나머지 데이터는 `libjrefileN.so`.
2. 런타임에 `JreManager.prepare()` 가 `filesDir/jre/` 아래 **심볼릭 링크 트리**를 재구성 (nativeLibraryDir 경로는 재설치마다 바뀌므로 마커로 재생성).
3. `libjava_exec.so` 를 `JAVA_HOME=filesDir/jre`, `LD_LIBRARY_PATH=nativeLibraryDir` 로 실행.
   - 근거: OpenJDK-mobile 계열 패치(Pojav jdk8u_android.diff 에서 확인)는 `SetExecname()` 이 Android 에서 argv[0] 이름이 `java` 가 아니면 `$JAVA_HOME/bin/java` 를 자기 위치로 간주한다. 그래서 `libjava_exec.so` 라는 이름이 오히려 필요함. **JDK 17/21 빌드에서도 유지되는지는 미검증** — PoC 가 확인한다.
   - 추가 보험 플래그: `-Djava.home`, `-Dsun.boot.library.path`, `-Djava.library.path`, `-Xshare:off`, `-XX:-UsePerfData`.
4. 실패 시 로그: `_JAVA_LAUNCHER_DEBUG=1` 트레이스 포함 리포트(JavaProbe)가 앱에 표시됨.

### 대안 (PoC 실패 시 순서대로)
- **Plan B — 자체 네이티브 런처(자식 프로세스 유지)**: NDK 로 작은 C 실행파일(`libremc_launcher.so`)을 만들어 `dlopen(libjvm.so)` + `JNI_CreateJavaVM` 으로 `-Djava.home` 등을 직접 지정하고 `main` 호출. JLI 의 home 탐지에 의존하지 않음. 여전히 별도 프로세스라 stdin/stdout 파이프·kill 관리가 쉬움. Paper `-jar` 의미(Main-Class/클래스패스)는 런처가 직접 처리해야 함.
- **Plan B′ — JNI 인프로세스**: Pojav 방식(`dlopen(libjli)`→`JLI_Launch`). `android:process=":server"` 서비스에서만 JVM 을 띄우고, 재시작 = 프로세스 kill 후 서비스 재기동 (JVM 은 프로세스당 1회만 생성 가능). 크래시가 앱 전체를 죽이지 않게 분리 필수.
- **Plan C — targetSdk 28 (Termux 방식)**: exec 금지는 targetSdk 29+ 에만 적용. targetSdk ≤28 이면 앱 데이터에서 직접 exec 가능. 단 Play 배포 불가(GitHub/F-Droid 는 가능), 최신 Android 에서 경고 표시, 정책 리스크 → 최후 수단.

## JRE sourcing (미해결 — 사용자 결정 필요)
- 필요: **JDK 21 aarch64 Android(bionic) 런타임** (Paper 1.20.5+ 는 Java 21, 이전은 17). jlink 로 줄인 런타임 권장 (java.base, java.logging, java.management, java.naming, java.sql, java.xml, jdk.unsupported, jdk.zipfs, jdk.crypto.ec 등; APK 크기 ↓).
- Pojav 의 JRE 바이너리는 저장소에 없고 `PojavLauncherTeam/android-openjdk-build-multiarch` 의 GitHub Actions 아티팩트(`jre17-pojav`, `jre21-pojav`, branch `buildjre17-21`)로만 존재 → 다운로드에 GitHub 로그인 필요. Pojav 쪽 JRE 는 LGPL 계열이라 라이선스/재배포 조건 확인 필요.
- 대안: Termux `openjdk-21` 패키지(.deb, aarch64) — Termux prefix 경로 가정 가능성 있음(미검증). 직접 빌드: `android-openjdk-build-multiarch` 스크립트(JDK21 은 `openjdk-multiarch-jdk21u`).
- 어느 쪽이든 `scripts/pack-jre.sh <dir|tar|zip>` 로 번들.

## 알려진 함정
- `android:extractNativeLibs="true"` + `packaging.jniLibs.useLegacyPackaging = true` + `keepDebugSymbols += "**/*.so"` (AGP 가 데이터 파일/JRE 를 strip 하지 않게). ✅ 적용·APK 로 검증됨.
- 설치기는 `lib/<abi>/lib*.so` 만 추출 → 모든 JRE 파일이 `lib*.so` 이름이어야 함.
- java 런처의 home 탐지 문제 → 위 "JRE 실행 방식".
- Android 12+ phantom process killer 가 자식 프로세스를 죽일 수 있음 → 배터리 최적화 제외 안내 + (adb `settings put global settings_enable_monitor_phantom_procs false` / `device_config ... max_phantom_processes` 안내).
- 마크 EULA: 사용자가 동의한 뒤에만 `eula.txt` 에 `eula=true`.
- RAM 3~4GB 폰: Paper `-Xmx1.5G`, 친구 3~5명이 한계. 발열/배터리 주의 화면 필수.
- Android 14+ 포그라운드 서비스는 타입 선언 필요 (`specialUse` 예정).

## 작업 순서 / 상태
1. [x] 프로젝트 생성 + 빌드 확인 (AGP 8.11.1, Kotlin 2.1.21, Gradle 8.14.3, compileSdk 35)
2. [~] **JRE PoC** — 코드/패키징 스크립트 완료, **실기기 검증 대기** (JRE 바이너리 필요)
3. [~] 포그라운드 서비스(`ServerService`, specialUse, wake+wifi lock), `ServerManager`(자식 프로세스, graceful stop), 콘솔 링버퍼 + `/api/console?since=` 폴링 — **빌드만 검증, 실기기 미검증**
4. [~] `PaperDownloader`(Fill v3 API, SHA-256 검증) + EULA(`POST /api/eula` 후에만 eula.txt 작성) — **Fill API 응답 형태는 문서 기억 기반, 실제 호출 미검증** (실패 시 콘솔에 오류 표시)
5. [ ] shadcn 대시보드 (React+Vite → assets 로 빌드, NanoHTTPD 서빙)
6. [ ] playit 터널 연동
7. [ ] RAM 자동 튜닝 + 첫 실행 안내 (배터리 최적화, 발열 경고)

## 개발 환경 메모
- Android SDK: `/opt/android-sdk` (platforms;android-35, build-tools;35.0.0). `local.properties` 의 `sdk.dir` 로 지정(커밋 금지).
- 이 클라우드 샌드박스는 네트워크 허용 목록이 있어 `dl.google.com`, GitHub 릴리스/아티팩트 접근이 별도 설정 필요. 폰이 없어 **실행 검증은 사용자 폰에서만** 가능.
- 빌드: `gradle :app:assembleDebug` (또는 `./gradlew`).

## 빈 곳 / TODO
- 라이선스 미정 (JRE·playit 번들 재배포 조건과 함께 결정).
- 런처 아이콘/브랜딩 없음.

## 구조 메모 (Step 3-4)
- `server/ServerManager` 가 서버 프로세스 유일 소유자. 실행 명령은 `JreManager` 에서만 조립 → 런처 방식(A/B/C)이 바뀌어도 이 계층은 불변.
- HTTP API(`HttpApi`, NanoHTTPD 8080, 전 인터페이스 바인딩): `/api/status|start|stop|eula|command|console`. 임시 대시보드는 `assets/web/index.html` (Step 5 에서 React 빌드 산출물로 교체).
- 서버 데이터: `filesDir/server`. 메모리는 임시 휴리스틱(RAM 40%, 768~3072MB) — Step 7 에서 교체.
- 보안 TODO: HTTP API 가 LAN 에 무인증 노출됨 → Step 5 에서 토큰/PIN 필요.

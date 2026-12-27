# CLAUDE.md — ReMC

안 쓰는 안드로이드 폰(aarch64, Android 10+)을 마인크래프트 **자바판** 서버로 만드는 앱. 베드락은 범위 밖.
목표: 설치 → 버튼 한 번 → 부팅 → 접속 주소 표시.

## 설계 결정
- **얇은 Kotlin 셸**: 포그라운드 서비스, wake lock, 서버 프로세스 관리만. UI는 네이티브 Views.
- **(변경됨, 사용자 결정)** 로컬 HTTP 서버·WebView·React/shadcn 전부 제거. UI 는 순수 네이티브 Views(`DashboardActivity`)가 `ServerManager` 를 직접 호출. 의존성 0, APK 작음.
- **(Step 8, 사용자 결정)** 원격 제어는 **선택 기능**: 같은 Wi-Fi 웹 제어판(`web/WebPanel`, 기본 꺼짐, 비밀번호) + RCON(마크 표준, 기본 꺼짐). 인터넷 노출은 하지 않음(요청 안 받음). 웹 패널은 프레임워크 없는 정적 HTML/JS 3개 파일.
- **자바 실행**: aarch64 JRE를 `jniLibs`에 넣고 `nativeLibraryDir`에서 실행 (Android 10+ 앱 데이터 폴더 exec 금지 우회).
- 서버는 Paper 기본, Purpur·Folia·Fabric·Forge·NeoForge·바닐라 선택 가능(Step 8). 폰 RAM으로 `-Xmx`/`view-distance` 자동 결정.
- 외부 접속: playit.gg 에이전트(`playitd`)를 **소스에서 빌드**해 같은 방식으로 번들. 서드파티 목록은 NOTICE.md.
- 배포: GitHub APK 우선, F-Droid 목표 (→ 번들 바이너리의 출처/재현성/라이선스를 명시해야 함).
- minSdk 29, targetSdk 34, arm64-v8a only. 패키지 `dev.remc.app`.

## JRE 실행 방식 (Step 2 — Plan B 채택, 실기기 검증 대기)
nativeLibraryDir 은 **평평**하고 파일명이 `lib*.so` 여야만 설치 시 추출된다. JRE 는 트리가 필요하다.
1. `scripts/pack-jre.sh` 가 JRE 를 평탄화해 `jniLibs/arm64-v8a/` 에 넣고 `assets/jre-manifest.txt`(원래 경로 → lib 이름)를 생성.
   - `lib/modules`→`libmodules.so`, 고유한 `*.so`는 이름 유지(DT_NEEDED soname 때문에 필수), 나머지 데이터는 `libjrefileN.so`.
2. 런타임에 `JreManager.prepare()` 가 `filesDir/jre/` 아래 **심볼릭 링크 트리**를 재구성 (java.home 으로 사용; nativeLibraryDir 경로는 재설치마다 바뀌므로 마커로 재생성).
3. **자체 네이티브 런처** `libremc_launcher.so`(`app/src/main/native/remc_launcher.c`, `scripts/build-launcher.sh` 가 NDK clang 으로 빌드)를 자식 프로세스로 실행:
   `launcher <libjvm.so> <-D/-X 옵션...> --main <Class> [args]` → dlopen(libjvm) + `JNI_CreateJavaVM` + main(). 16MB 스택 스레드에서 실행, stdin/stdout 은 그대로 파이프.
   - 서버는 `-Djava.class.path=paper.jar` + jar manifest 의 Main-Class(Paperclip)로 실행 (`ServerManager`).
   - **libjvm 복사 (실기기에서 검증된 필수 단계)**: HotSpot 은 `-Djava.home` 과 무관하게 libjvm.so 의 위치(dladdr, 이 빌드는 realpath 도 안 거침)에서 java.home 을 유도하고 `<home>/lib/modules` 를 요구한다(`os::init_system_properties_values`). nativeLibraryDir 에서 로드하면 `Failed setting boot class path`. → `JreManager.prepare()` 가 libjvm.so 를 `filesDir/jre/lib/server/libjvm.so` 로 **실제 복사**(읽기 전용, ~20MB)하고 런처는 그걸 dlopen. 앱 데이터에서의 dlopen(mmap exec)은 targetSdk 34 에서도 허용됨(금지는 execve 만). 런처 실행 파일 자체는 여전히 nativeLibraryDir 에서 exec.
   - realpath 인터포저는 시도했으나 무효로 판명(libjvm 경로에 대해 realpath 호출이 없음) → 제거.
4. 실패 시 리포트(JavaProbe): P1(Probe 클래스 실행) → 실패하면 P2(-Xint, -Xlog 상세 + hs_err 덤프).

### Plan A 폐기 이유 (검증됨)
Termux JDK 21 의 `libjli.so` 에는 `JAVA_HOME` 처리가 없고 `/proc/self/exe` 로만 home 을 찾는다(strings 확인). Pojav jdk8u 패치의 `SetExecname` Android 분기가 이 빌드에는 없음 → 스톡 런처+JAVA_HOME 트릭 불가. 그래서 libjli 를 우회하는 Plan B.

### 남은 대안
- **Plan B′ — JNI 인프로세스**: `android:process=":server"` 서비스에서 같은 JNI_CreateJavaVM 을 앱 프로세스 안에서 호출. 재시작 = 프로세스 kill.
- **Plan C — targetSdk 28 (Termux 방식)**: exec 금지는 targetSdk 29+ 에만 적용. Play 불가, 정책 리스크 → 최후 수단.

## JRE sourcing (현재: Termux openjdk-25, 풀 JDK)
- **Java 25 필수**: Minecraft 26.1+ (현재 Paper 최신) 는 Java 25 요구 — 실기기에서 JDK 21 로 Paperclip 실행 시 확인됨. `JDK=21 scripts/fetch-termux-jre.sh` 로 21 도 가능(1.21.x 까지).
- `scripts/fetch-termux-jre.sh`: packages.termux.dev 에서 openjdk-$JDK(기본 25) + libandroid-shmem + libandroid-spawn + ca-certificates-java 를 받아 SHA-256 검증 후 조립 → `pack-jre.sh`.
  - 보정: ① dangling `cacerts` 심볼릭 링크를 실제 파일로 교체 ② 모든 ELF 의 DT_NEEDED `libz.so.1`→`libz.so`(동일 길이 패치, 시스템 libz 사용; 현재 libjli·libzip) ③ `libc++_shared.so` 는 NDK 에서(build-launcher.sh).
  - 해결 안 한 의존성(헤드리스 서버엔 불필요, 로드 시에만 실패): libinstrument·libjdwp→libiconv, libjsound→libasound, libjavajpeg→libjpeg.so.8, liblcms→liblcms2. **주의**: ICC 프로필이 든 PNG 를 ImageIO 로 읽으면 lcms 가 필요할 수 있음(server-icon.png) — 문제 생기면 Termux littlecms 번들.
  - Android 엔 /etc/localtime 이 없어 JVM 이 GMT 로 잡음 → `-Duser.timezone=<Android 기본 TZ>` 전달.
  - 풀 JDK(modules 136MB, APK 65MB). TODO: Termux `jmods/` 로 호스트 jlink 크로스 링크해 축소.
- 라이선스: OpenJDK(GPLv2+Classpath Exception) 재배포 → 고지/소스 제공 필요. F-Droid 는 재현 가능한 빌드 요구 → 이 스크립트가 출처 기록. 앱 라이선스는 미정.
- Pojav 아티팩트(`jre21-pojav`)는 GitHub 로그인 필요 → 사용 안 함.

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
2. [x] **JVM PoC** — 실기기(SM-S731N, Android 17/API 37)에서 JDK 21 로 `RESULT: OK` (런처 exec, libjvm 복사본 dlopen, Probe, HTTPS). JDK 25 로 Paper 서버 부팅까지 사용자 확인("된다").
3. [x] 포그라운드 서비스(`ServerService`, specialUse, wake+wifi lock), `ServerManager`(자식 프로세스, graceful stop), 콘솔 링버퍼 — 실기기에서 Paper 서버 동작 확인.
4. [x] ~~`PaperDownloader`~~ → Step 8 의 `Distros`/`Installer` 로 대체 + EULA(동의 버튼 후에만 eula.txt 작성).
5. [x] ~~shadcn 대시보드~~ → 네이티브 `DashboardActivity` 로 대체 (설정 화면은 Step 7 과 함께)
6. [~] playit 터널 연동 — `PlayitManager`/`PlayitApi`(claim 링크 승인 → 에이전트 키 저장 → `libplayitd.so` 실행 → `/agents/rundata` 폴링으로 주소 표시, minecraft-java 터널 없으면 `/tunnels/create` 자동 시도). **빌드만 검증, 실기기 미검증**
7. [x] RAM 자동 튜닝(`Tuning`: 힙/view-distance/simulation-distance/max-players 티어, 사용자가 바꾼 server.properties 값은 보존) + 첫 실행 안내(`GuideActivity`: 배터리 최적화 제외, 발열/충전, 권장 인원). **빌드·로직 검증만, 화면 실기기 미검증**
8. [~] **서버 종류·버전 선택 + 여러 서버 + 원격 제어 + 상태 대시보드** (아래 "Step 8" 절). 호스트 테스트(아래 "호스트 테스트")로 앱 코드 전 경로 검증, **실기기 미검증**.
9. [~] **게임 설정 간편 변경** (아래 "게임 설정" 절): server.properties 주요 항목 + 플레이어 관리(OP/화이트리스트/킥/차단), 폰·웹 모두. 호스트 테스트로 검증, **실기기 미검증**.

## 개발 환경 메모
- Android SDK: `/opt/android-sdk` (platforms;android-35, build-tools;35.0.0). `local.properties` 의 `sdk.dir` 로 지정(커밋 금지).
- 이 클라우드 샌드박스는 네트워크 허용 목록이 있어 `dl.google.com`, GitHub 릴리스/아티팩트 접근이 별도 설정 필요. 폰이 없어 **실행 검증은 사용자 폰에서만** 가능.
- 전체 빌드: `./scripts/build-launcher.sh && ./scripts/build-playit.sh && ./scripts/fetch-termux-jre.sh && ./tools/build-probe.sh && gradle :app:assembleDebug` (NDK: `sdkmanager "ndk;27.0.12077973"`).
- 샌드박스는 aarch64/bionic 실행 불가 → 런처/JVM 은 컴파일·패키징만 검증됨. 나머지 앱 코드는 "호스트 테스트" 로 검증.

## 호스트 테스트 (`gradle :app:testDebugUnitTest`)
폰 없이 앱 코드를 실제로 돌려 보는 장치. `-Premc.shots=<dir>` 로 화면 PNG 저장, `-Premc.live=true` 로 실제 네트워크 테스트(기본 건너뜀).
- **Robolectric 4.18.1 (sdk 34)**: Activity·서비스 없이 `ServerManager`/`WebPanel`/화면을 JVM 에서 실행. 화면은 `@GraphicsMode(NATIVE)` 로 실제 렌더링 → `testing/Shots`(PNG, `click(text)` 는 클릭 리스너가 있는 조상까지 올라감, `allText()` 는 보이는 글자만).
- **`jre/JavaRuntime` 경계**: `ServerManager.runtimeFactory` 를 테스트에서 `testing/HostJava`(호스트 `java`, `env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS` 로 "Picked up…" 제거)로 바꿈. 번들 JRE·런처만 빼고 실행 명령 조립부터 전부 실제 코드.
- **가짜 마크 서버 `resources/fakemc/FakeMc.java.txt`**: 테스트 중 호스트 `javac` 로 컴파일(AGP 가 리소스의 `*.java` 를 빼므로 `.txt`). 콘솔 줄 형식, Server List Ping, `tps`(ANSI 코드 포함), save-off/save-all/save-on, whitelist on 때 server.properties 를 메모리 값으로 다시 쓰기(바닐라 동작), op/whitelist/ban JSON 파일, fake-join/crash 등.
- **웹 패널 E2E**: `WebPanelTest.browserEndToEnd` 가 실제 Kotlin `WebPanel` 을 띄우고 `resources/e2e/web-panel.js`(node + Playwright, 없으면 건너뜀)로 로그인→시작→명령→게임 설정(오류 표시·접힌 그룹 펼침)→플레이어→재시작 적용→정지.
- 테스트 JVM 은 `LC_ALL=C.UTF-8` 필수(한글 폴더 이름).
- **live**: `LiveDistrosTest`(7종 실제 API → 기본 버전 선택 → 해시 검증 다운로드 → Main-Class 확인, 2026-12-19 전부 통과: Paper/Purpur 기본 26.3·Folia 26.3·바닐라/Fabric/Forge/NeoForge 26.4.1; NeoForge 설치기 Main-Class 는 `net.minecraftforge.installer.SimpleInstaller`). `LiveServerTest`(실제 Paper 를 호스트 Java 21 로 → SLP/TPS/RCON/백업/재시작 적용)는 **이 샌드박스 정책상 내려받은 jar 실행이 막혀 미실행** — 사람이 직접 돌려야 함.

### CI (`.github/workflows/build.yml`)
- 푸시·PR 마다 `test`(호스트 테스트 + Playwright E2E)와 `apk`(NDK 런처 + playitd + Termux JDK 25 까지 든 **전체 APK**, `scripts/check-apk.sh` 로 검사). `v*` 태그면 `release` 잡이 서명한 `ReMC-<버전>.apk` 를 GitHub 릴리즈로 게시(본문은 `docs/releases/<태그>.md` 필수). 태그가 아닌 푸시에서는 같은 단계를 일회용 키로 연습만 함. Claude 세션은 태그 푸시·릴리즈 생성이 막혀 있음(403) → 사람이 GitHub 의 "Draft a new release" 에서 태그를 만들어 게시하면 워크플로가 APK 를 붙임.
- 서명 키: `scripts/release-key.sh` 가 `signing-key` **초안 릴리즈**의 `remc-release.p12` 를 받음(없고 공개 릴리즈도 없으면 생성). 초안은 푸시 권한자만 볼 수 있음. 공개·삭제 금지.
- 테스트 코드는 android.jar 로 컴파일되므로 `ProcessHandle` 같은 JDK 전용 API 를 쓸 수 없음.

### 테스트로 찾은 함정 (다시 만들지 말 것)
- 서버는 첫 실행 때 `enable-rcon=false`, 빈 `rcon.password=` 를 스스로 씀 → 빈 값은 "사용자 값"이 아님(`Props.applyManaged`), RCON 스위치가 켜져 있으면 `enable-rcon` 은 강제.
- 가로 `LinearLayout` 줄에서 자식 하나라도 고정 높이면 `match_parent` 칸들이 그 높이로 접힘(`Ui.grid` 의 채움 칸).
- 재시작 때 이전 playit 스레드가 늦게 끝남 → 공유 필드는 `generation` 이 같을 때만 건드림.
- 웹 제어판: 브라우저가 빈 연결을 열어 두므로 스레드 4개로는 멈춤. 없는 서버 이름을 현재 서버로 대신하면 안 됨.
- 실행 중 백업은 파일이 사라지거나 바뀌는 게 정상(`Backup.open`).

## playit (Step 6) 설계 메모
- 바이너리: GitHub 릴리스는 샌드박스에서 막혀 있고 소스 빌드가 F-Droid 에도 맞음 → `scripts/build-playit.sh` 가 **고정 커밋(bddcbed, v2.0.2)** 을 `--locked` 로 aarch64-linux-android 크로스 빌드(Rust+NDK clang, rustls/ring) → `libplayitd.so`(5.6MB, bionic 전용 의존성). 업스트림 Docker 모드와 동일하게 `playitd --secret=<키> --platform-docker` 로 헤드리스 실행, 로그는 stdout → 서버 콘솔에 `[playit]` 접두사. IPC 소켓/인증서 경로는 앱 데이터로 지정.
- 연결: 앱이 직접 claim API(`/claim/setup`,`/claim/exchange`, agent_type=self-managed)로 코드를 만들고 `https://playit.gg/claim/<code>` 를 브라우저로 열어 사용자가 승인 → 키를 `filesDir/playit/secret` 에 저장(앱 전용 권한). 비밀번호는 앱이 다루지 않음.
- 주소: 데몬 로그엔 터널 개수만 나옴 → 앱이 `/agents/rundata`(헤더 `Authorization: Agent-Key <키>`)로 `tunnel_type=minecraft-java && local_port==server-port` 터널의 `assigned_domain`(+포트≠25565 면 `:port`)을 읽음. 터널이 없으면 `/tunnels/create`(origin agent, 127.0.0.1:<port>) 1회 시도, 실패(이메일 인증/프리미엄 등)하면 웹 대시보드 안내.
- 수명: `ServerService` 가 서버와 함께 데몬을 띄우고 서비스 종료 시 내림. 서버 포트는 `server.properties`(최초엔 25565).
- **미검증 가정**: JSON 응답 포장(`{"status":"success","data":…}`, 단위 enum 은 문자열)과 에이전트 키로 `/tunnels/create` 가 허용되는지는 소스 기반 추정. 데몬이 안드로이드에서 문제없이 뜨는지(unix_account/uzers, 소켓 경로)도 실기기 확인 필요.
- playit 계정 필요(무료). 무료 계정의 터널 수/지역 제한은 playit 정책을 따름.

## 빈 곳 / TODO
- 라이선스 미정 (JRE·playit 번들 재배포 조건과 함께 결정).
- 런처 아이콘/브랜딩 없음.

## 구조 메모 (Step 3-4)
- `server/ServerManager` 가 서버 프로세스 유일 소유자. 실행 명령은 `JreManager` 에서만 조립 → 런처 방식(A/B/C)이 바뀌어도 이 계층은 불변.
- 대시보드: `DashboardActivity`(네이티브, 1초 폴링) — 시작/정지, EULA 동의, 실시간 콘솔, 명령 입력.
- **서버 파일 접근**: `ServerDocumentsProvider`(DocumentsProvider, authority `dev.remc.app.documents`)가 `filesDir/remc`(servers/·backups/) 를 시스템 파일 앱 사이드바("ReMC 서버 파일")에 노출 → 월드/플러그인/server.properties 복사·편집·삭제 가능. 외부 저장소(Android/data)는 느리고 Android 11+ 에서 파일 앱 접근이 막혀 채택 안 함. 대시보드의 "서버 폴더 열기" 버튼이 `vnd.android.document/root` 인텐트로 연다(기기별 동작 미검증 — 안 되면 사이드바 안내 토스트).
- **접속 주소 표시**: `Net.lanAddresses()`(site-local IPv4) + `server.properties` 의 server-port. 5초마다 갱신, "주소 복사" 버튼.
- **시작 화면 = `DashboardActivity`** (MainActivity 는 '진단' 화면으로 강등). 최초 1회 `GuideActivity` 자동 표시, 배터리 최적화가 켜져 있으면 대시보드에 빨간 경고.
- **서비스 수명**: 시작 버튼이 `ServerService`(포그라운드, wake+wifi lock)를 띄우고, 서버 프로세스가 끝나면 `ServerManager.onChange` 로 서비스가 상태를 다시 보고 **서버도 꺼져 있고 웹 제어판도 꺼져 있으면** 스스로 종료 → 그때는 wake lock 없음. 웹 제어판이 켜져 있으면 서버가 꺼져도 서비스 유지(원격으로 켤 수 있게) + `START_STICKY`, 아니면 `START_NOT_STICKY`.
- 서버 데이터: `filesDir/remc/servers/<이름>/` (Step 8). 예전 `filesDir/server` 는 첫 실행 때 "기본 서버"로 자동 이동. 메모리 티어는 `Tuning.plan()` (3GB 미만 1024MB / 4.5GB 미만 1536 / 6.5GB 미만 2048 / 9.5GB 미만 3072 / 이상 4096; Android 가 보고하는 totalMem 은 광고 용량보다 작음). Xms≤1024MB 로 LMK 위험 완화.

## Step 8 — 서버 종류·버전, 여러 서버, 원격 제어, 상태 대시보드
사용자 결정: 종류 = Paper·Purpur·Folia·Fabric·Forge·NeoForge·바닐라 전부 / 월드 = "둘 다"(서버 여러 개 각자 폴더 + 기존 서버의 종류·버전 변경 시 경고·자동 백업) / 원격 = 같은 Wi-Fi 웹 제어판 + RCON.

### 배포판 API (`server/Distros.kt`, 2026-12 실제 응답으로 확인 → `app/src/test/resources/fixtures/`)
- Paper·Folia: Fill v3 `fill.papermc.io/v3/projects/{p}/versions` (최신순, rc/pre 포함, `java.version.minimum`) → `/versions/{v}/builds` (최신순, `channel` STABLE/BETA/ALPHA, `downloads["server:default"]` sha256). **최신 MC(26.4.x)는 ALPHA 빌드만 있음** → 권장 = Java≤25 이면서 STABLE 빌드가 있는 최신 버전(현재 26.3). ALPHA 만 있으면 받되 경고 문구.
- Purpur: `api.purpurmc.org/v2/purpur` (오래된순, `metadata.current`) → `/{v}` → `/{v}/{build}` md5 → `/download`.
- Fabric: `meta.fabricmc.net/v2/versions/{game,loader/{mc},installer}` → `/loader/{mc}/{loader}/{installer}/server/jar` (**해시 없음** — HTTPS 만). 이 jar(Main `net.fabricmc.installer.ServerLauncher`)가 첫 실행 때 바닐라 서버·라이브러리를 스스로 받음.
- 바닐라: `piston-meta.mojang.com/mc/game/version_manifest_v2.json` → 버전 json `downloads.server` sha1 + `javaVersion.majorVersion`.
- Forge: `files.minecraftforge.net/.../promotions_slim.json`(권장/최신) + `maven.minecraftforge.net/.../maven-metadata.xml` → `{mc}-{v}/forge-{mc}-{v}-installer.jar` + `.sha1`. MC 1.17 미만은 목록에서 제외(설치기 구조가 달라 run.sh 없음).
- NeoForge: `maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml`. 버전→MC: `X.Y.Z`→1.X.Y(Y=0 이면 1.X), 연도식 `A.B.C.D`→A.B(C=0) / A.B.C. `+snapshot`·alpha·craftmine 제외.
- 공통: 번들 JDK 는 25 → 버전 `javaMin` > 25 면 저장 불가. 1.17 미만(레거시)은 경고.

### Forge/NeoForge 설치 (`server/Installer.kt`, `server/JavaArgs.kt`)
- 폰에서 공식 설치기를 우리 런처로 실행: `-jar installer --installServer <dir>` (두 설치기 모두 `SimpleInstaller`, 이 옵션 지원 — 소스로 확인). 결과물 `run.sh` + `user_jvm_args.txt` + `libraries/.../unix_args.txt`.
- 우리 런처엔 `java` 명령이 없으므로 **run.sh 를 해석**: 마지막 `java` 줄(`--onlyCheckJava` 줄 제외) → `@argfile` 전개(JDK argfile 문법) → JNI 옵션으로 번역(`-cp`→`-Djava.class.path`, `-p`→`--module-path=`, 공백형 `--add-opens X`→`--add-opens=X` — libjvm 은 `=` 형만 받음, `-jar`→클래스패스+매니페스트 Main-Class/Class-Path/Add-Opens/Enable-Native-Access).
  - Forge 1.20.1: 모듈 패스 + BootstrapLauncher. Forge 26.x: `-jar forge-…-shim.jar`(매니페스트 Class-Path 로 libraries 참조). NeoForge 26.x: `-classpath` + `net.neoforged.fml.startup.Server`. 세 경우 모두 실제 설치기 출력 픽스처로 `JavaArgsTest` 검증.
  - **함정**: 이 샌드박스에서 다운로드한 설치기 jar 실행은 정책상 금지 → 검증은 소스·jar 내부 파일·javap 로만 함. 설치기가 폰에서 실제로 끝까지 도는지는 미검증.
- `-javaagent` 는 지원 안 함(경고 후 무시). `-m module/class` 는 오류.

### 여러 서버 (`server/Instances.kt`, `server/Backup.kt`)
- 폴더: `filesDir/remc/servers/<이름>/` + 각 폴더의 `remc.properties`(type/version/loader/installed). 활성 서버는 SharedPreferences. 백업: `filesDir/remc/backups/<이름>_<시각>_<auto|manual>.zip` (서버당 최근 10개).
- `installed` ≠ 원하는 조합이면 다음 시작 때 설치(다른 종류의 jar 는 삭제). "다시 설치" = installed 지움 → 최신 빌드.
- 종류/버전 변경: 월드가 있으면 확인 대화상자 → 자동 백업 → 변경. 경고: 다운그레이드, Paper 계열→기타(네더/엔드 폴더 구조 다름), 모드 서버→다른 종류(모드 블록 소실).
- 실행 중 백업: `save-off` → `save-all flush` + "Saved the game" 대기 → zip → `save-on`.
- 이전 `filesDir/server` + `paper.version` → "기본 서버"(PAPER, installed 기록)로 이동, `eula=true` 였으면 앱 설정으로 옮김.

### server.properties 관리 (`server/Props.kt`)
- 앱이 쓰는 키(view-distance 등 튜닝 + RCON)는 `.remc-tune` 에 마지막으로 쓴 값을 기록하고, 파일 값이 그 기록과 같거나 없을 때만 덮어씀 → 사용자가 직접 바꾼 값은 보존.

### 원격 제어
- **웹 제어판** (`web/WebPanel.kt` + `assets/web/`): 기본 꺼짐, 포트 8080, 비밀번호 10자(앱이 생성, 재발급 시 모든 세션 로그아웃). 보안 모델:
  - 소켓은 모든 인터페이스에 바인드하되 **사설/링크로컬/루프백/ULA 주소 클라이언트만** 받음. Host 헤더는 IP 리터럴/localhost 만(DNS 리바인딩 차단).
  - 로그인: 상수 시간 비교, IP 당 5회 실패 → 60초 잠금. 세션 쿠키 32바이트, HttpOnly + SameSite=Strict, 7일.
  - 모든 POST 는 `X-ReMC: 1` 헤더 필수(CSRF), CSP self-only, 프레이밍 금지. 평문 HTTP 이므로 공용 Wi-Fi 비권장 문구 표시.
  - API: `/api/{session,login,logout,status,console?since=,command,start,stop,restart}`.
  - 서버가 꺼져 있어도 원격으로 켤 수 있도록 웹 패널이 켜져 있으면 포그라운드 서비스 유지.
- **RCON**: 켜면 `enable-rcon=true`, `rcon.port=25575`, `rcon.password=<16자>` 를 관리 키로 기록(위 Props 규칙). 끄면 `enable-rcon=false`. 사용자가 server.properties 에서 비밀번호를 바꾸면 대시보드가 그 값을 표시.

### 상태 대시보드 (`server/Metrics.kt`, `Status.kt`, `ui/Ui.kt`)
- 5초마다 샘플(최근 15분): 서버 프로세스 CPU(`/proc/<pid>/stat`, 전체 코어 대비 %), RSS(`VmRSS`), 접속자(로컬 Server List Ping). pid 는 `Process.toString()` 의 `pid=` → 실패 시 `/proc` 에서 우리 자식 중 런처 cmdline 탐색.
- TPS: Paper/Purpur 에만 15초마다 `tps` 명령을 보내고 그 응답 줄은 콘솔에서 숨김(5초 창).
- 폰: RAM(ActivityManager), 배터리/온도(ACTION_BATTERY_CHANGED), 발열 단계(PowerManager.currentThermalStatus, 3 이상이면 경고), 저장공간(StatFs), 서버 폴더 크기(60초 캐시).
- 시각 규칙(dataviz): 강조색 1개(라이트 #257de0 / 다크 #338ced, 검증기 통과), 상태색은 항상 점+글자와 함께, 스파크라인은 터치로 값·시점 읽기, 미터는 75%/90% 에서 경고/위험색. 앱은 `Theme.DeviceDefault.DayNight`, 웹은 `prefers-color-scheme`.

### 실기기 미검증 (Step 8)
- Forge/NeoForge 설치기가 폰에서 끝까지 도는지(메모리·시간), Fabric 첫 실행 다운로드, 레거시 MC 버전.
- 웹 제어판이 같은 Wi-Fi PC 에서 열리는지(기기/공유기 격리 설정), RCON 접속.
- `/proc/<pid>` 읽기 권한(자식 프로세스라 될 것으로 예상), 배터리 온도·thermal status 값.
- 기존 `filesDir/server` → "기본 서버" 이동.

## 게임 설정 (`server/GameSettings.kt`, `GameSettingsActivity`, 웹 `/api/settings`·`/api/players`)
- 항목 모델 하나(`FIELDS`: key·한글 이름·종류 BOOL/INT/CHOICE/TEXT·범위·도움말·그룹·즉시 명령)를 폰 화면과 웹 폼이 같이 씀. 그룹 순서: 기본 → 접속 → (플레이어) → 월드(접힘) → 새 월드를 만들 때만(접힘). 검증 오류가 접힌 그룹 안이면 그룹을 펼치고 그 칸을 표시.
- **실행 중 저장의 함정**: 바닐라/Paper 는 시작 시·`/whitelist on` 때 server.properties 를 메모리 값으로 통째로 다시 씀 → 실행 중 바꾼 값은 `remc-pending.properties` 에도 기록하고 다음 시작 직전(`ServerManager.launch` 의 `applyPending`)에 다시 적용. 난이도·기본 게임 모드·화이트리스트는 콘솔 명령으로 즉시 적용, 나머지는 "다시 시작해서 적용".
- 사용자가 고친 키는 `Props.release` 로 ReMC 자동 관리(`.remc-tune`)에서 빠짐 → RAM 튜닝이 덮어쓰지 않음. 값 우선순위: pending > 파일 > 튜닝값 > 기본값.
- server.properties 쓰기: 제자리 수정(주석·순서 보존), ASCII + `\uXXXX` 이스케이프(`:`/`=`/`#`/`!` 포함). `white-list=true` 면 `enforce-whitelist=true` 도.
- 서버 포트는 25575(RCON)·8080(웹) 금지. 플레이어 이름 `^[A-Za-z0-9_]{1,16}$` 만 명령으로 보냄(명령 주입 방지). 플레이어 목록은 ops/whitelist/banned-players.json + SLP 접속자.
- 첫 설치: 서버가 없을 때 [시작] = Paper 권장 버전으로 "기본 서버" 만들고 바로 켬(원탭).

### 실기기 미검증 (게임 설정)
- 실제 Paper/Fabric/Forge 의 명령 응답·파일 재작성 타이밍(가짜 서버로만 확인), online-mode 에서 op/whitelist add 가 Mojang 조회 실패 시 메시지.


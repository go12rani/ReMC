---
name: instagram-card-news
description: Makes Instagram card news (카드 뉴스) — a carousel of 1080×1350 promo slides for an app, project, product or announcement. Writes the slide copy from what is actually true about the thing, lays it out in HTML with a clean Korean font (Pretendard) and a restrained black/white/gray + one-color palette, renders PNGs with Playwright, auto-checks the layout, and drafts the post caption with hashtags. Use this whenever the user wants 카드뉴스, 인스타 홍보 이미지/게시물, 캐러셀, 홍보 카드, SNS 홍보 슬라이드, a launch or release announcement for Instagram, or "인스타에 올릴 거 만들어 줘" — even if they never say "card news". Default account @surdo.dev.
---

# 인스타그램 카드 뉴스

결과물: 바로 올릴 수 있는 PNG 여러 장(1080×1350) + 게시글 본문(`caption.txt`) + 다시 고칠 수 있는 HTML 원본.

## 기본값 (사용자가 다르게 말하지 않으면)

| 항목 | 값 | 이유 |
|---|---|---|
| 계정 | `@surdo.dev` | 사용자의 계정. 모든 장 하단에 표시 |
| 규격 | 1080×1350 (4:5), 6~10장 | 캐러셀 표준. 모든 장 같은 비율이어야 함(첫 장 비율로 전부 잘림) |
| 폰트 | Pretendard (`assets/fonts`, OFL) | 깔끔한 한글 고딕, 상업적 사용 가능 |
| 색 | 검정·흰색·회색 + 브랜드색 1개 | 사용자가 "색 많이 쓰지 마"를 원함. 강조는 한 단어·숫자·버튼에만 |
| 언어 | 한국어 | |

규격은 바뀔 수 있다. 웹 검색이 되면 "Instagram carousel size <올해>"로 한 번 확인하고, 4:5 가 여전히 표준이면 그대로 간다. 프로필 그리드는 3:4 로 좌우를 약 34px 씩 자르므로 중요한 내용은 좌우 92px 여백 안에 둔다(스타일시트가 이미 그렇게 되어 있음).

## 작업 순서

### 1. 무엇을 홍보하는지 파악
README, CLAUDE.md, 앱 화면 문구, 릴리스 노트를 읽고 **사실인 것만** 뽑는다. 동시에 메모해 둘 것:
- 아직 검증 안 된 기능, 필요 조건(계정·기기·요금), 라이선스 유무, 링크(다운로드 주소, GitHub)
- 제3자 상표(Minecraft 등)를 쓰는지

### 2. 원고(스토리보드) 먼저
한 장에 메시지 하나. 이 순서가 잘 먹힌다:
1. **표지**(어두운 장): 한 줄 훅 + 한 문장 설명 + 제품이 보이는 그림(앱이면 오른쪽 아래로 잘려 들어오는 폰 목업). 그림이 없으면 표지 아래 절반이 텅 비어 보인다 — 피드에서 멈추게 하는 건 표지 한 장뿐이다.
2. **문제**: 사람들이 겪는 번거로움 3개 → "그래서 이것" 결론
3. **사용법**: 3단계
4. **기능** 2~4장: 기능 하나에 한 장, 가능하면 화면 목업과 함께
5. **CTA**(어두운 장): 링크, 요구 사항, 필요하면 면책 문구

분량 기준: 제목 2줄 이내(줄당 한글 ~9자, 92px 기준), 본문 1~3줄, 목록 3~4개. 넘치면 문장을 줄이지 글자를 줄이지 않는다 — 인스타에선 폰 화면에서 작게 보이기 때문.

### 3. 준비
덱 폴더(보통 `<프로젝트>/promo/`)에 자산을 복사한다:
```bash
SKILL=<이 스킬 폴더>
mkdir -p promo && cp -r $SKILL/assets/fonts $SKILL/assets/cards.css promo/
cp $SKILL/assets/example-deck.html promo/cards.html     # 예시를 뼈대로 쓰고 글은 전부 바꾼다
```
`cards.html` 의 `<style>:root { --brand: …; --brand-on-dark: …; }</style>` 에 브랜드색을 넣는다(앱·로고 색이 있으면 그것, 없으면 기본 파랑 `#257de0`/`#4596ee`). `--brand-on-dark` 는 같은 색을 조금 밝게.

### 4. 슬라이드 작성
`assets/example-deck.html` 은 실제로 게시한 8장짜리 덱(ReMC 앱)이고, 각 장 위 주석에 쓰인 패턴이 적혀 있다. 거기서 필요한 패턴을 골라 쓴다:

| 패턴 | 주요 클래스 |
|---|---|
| 표지 | `.slide.dark`, `.chips/.chip(.on)`, `h1` + `<em>` 한 단어, `.lead`, `.handle.hint`("옆으로 넘겨보세요 →") |
| 문제 | `.label`, `h2`, `.rows`(번호 목록), `.punch`(결론) |
| 단계 | `.steps > .step`(`.n`, `h3`, 한 줄 `p`), 버튼 이름은 `.key` |
| 기능 + 폰 목업 | `.side`(왼쪽 목록, `style="top:580px"`), `.phone[data-bleed]` + `.screen` 안에 `.ah .st .btns .mc .tiles .set-row .sel .tog .pl` |
| 선택지 격자 | `.grid > .type`(설명은 한 줄), 마지막 칸 `.type.more` |
| 흐름도 | `.flow`(`.node` 3개 + `.wire` 2개), `.note`(+조건은 `<small>`), `.feat` |
| CTA | `.url .big`, `.url .gh`, `.req`, `.legal` |

모든 장에 같은 틀: `.top`(브랜드 + `NN / 총장수`), 맨 아래 `.handle`(`@surdo.dev`). 새 패턴이 필요하면 `cards.css` 의 토큰(`--ink`, `--ink2`, `--line`, `--accent` …)만 써서 덱의 `<style>` 에 추가한다 — 새 색을 만들지 않는다.

**폰 목업**: 실제 앱 스크린샷이 깨끗하면(실제 데이터, 테스트 흔적 없음) 그걸 `<img>` 로 `.screen` 안에 넣는다. 테스트 환경 스크린샷엔 "Wi-Fi 연결 안 됨", 빈 값, 경고 배너 같은 흔적이 남기 쉬워 광고에 못 쓴다 — 그럴 땐 실제 앱의 화면 구성과 문구를 그대로 따라 HTML 로 그리고, 숫자만 그럴듯한 예시로 넣는다. 폰은 화면 아래로 잘려 나가므로 **보여야 하는 내용은 화면 위쪽 약 830px 안에** 둔다(팝업·대화상자를 아래쪽에 두면 잘림).

### 5. 렌더 + 확인
```bash
node $SKILL/scripts/render.js promo/cards.html --out promo/out --prefix <이름>
```
- `<이름>-01.png …` 와 검토용 `_overview.png`(전체 한 장)를 만든다. Playwright 가 없으면 `npm i playwright`.
- 종료 코드 3 = 레이아웃 경고(하단 계정 줄 침범, 좌우로 튀어나옴, 고정 크기 상자 넘침, 폰트 미로딩). 경고가 없어질 때까지 고친다.
- 그다음 `_overview.png` 로 전체 흐름·일관성을 보고, **모든 장을 한 장씩** 열어 본다. 검사기가 못 잡는 것: 어색한 줄바꿈, 한 단어만 남은 줄, 비어 보이는 영역, 목업 속 잘린 내용, 한글 조사(영단어 뒤 을/를: "playit.gg를"처럼 읽는 소리 기준).

### 6. 게시글 본문 (`promo/caption.txt`)
- 첫 줄 = 훅(피드에서 "더 보기" 전에 보이는 부분)
- 기능 3~4줄(`·` 목록), 필요한 조건은 같이
- 링크는 본문에서 눌리지 않으니 "(프로필 링크)"라고 쓰고 주소를 적는다
- 상표 면책 문구(해당 시), 해시태그 5~10개
- 이모지는 최소한(색을 아끼는 이미지와 톤을 맞춤)

### 7. 전달
- PNG 전부(순서대로)와 caption.txt 를 사용자에게 보낸다.
- `promo/README.md` 에 다시 그리는 법(`node … render.js …`)과 폰트 라이선스를 적는다. 폰트를 커밋하면 `fonts/OFL-Pretendard.txt` 도 같이(OFL 조건).
- 보고에 꼭: 사용한 규격과 근거, 그린 목업이면 그렇다는 것, 확인이 필요한 주장(아래).

## 정직성 — 광고라서 더 중요

홍보물은 한 번 퍼지면 고칠 수 없고, 과장은 프로젝트 신뢰를 깎는다. 그래서:
- **확인된 것만 기능으로 쓴다.** 실기기/실서비스에서 검증 안 된 기능이 있으면 표지에 "베타" 칩을 달거나, 최소한 보고에서 "게시 전 확인 필요"로 짚는다.
- **조건을 숨기지 않는다.** 외부 계정·유료 플랜·기기 요구 사항이 있으면 그 장에 작게라도 적는다(예: "* 무료 playit.gg 계정이 필요해요").
- **"오픈소스"는 라이선스가 있을 때만.** 없으면 "GitHub 에 공개" 정도로. "무료"도 사실일 때만.
- **제3자 상표**: 로고·게임 아트·고유 서체를 쓰지 않고, 마지막 장과 본문에 "○○는 △△의 상표이며, 이 앱은 △△와 관련 없는 비공식 앱입니다"를 넣는다.
- **목업 숫자**는 그 기기에서 실제로 나올 법한 값으로(권장 인원·성능 수치를 부풀리지 않는다). 수치 주장(예: 권장 인원)은 앱/문서에 있는 값을 그대로 쓴다.

## 겪었던 함정
- 마지막 목록이 하단 계정 줄(`.handle`)과 겹침 → 렌더 검사기가 잡는다. 줄이기: 문장 한 줄로, 여백(`padding`) 축소.
- 고정 높이 카드에서 설명이 두 줄이 되며 넘침 → 카드 설명은 한 줄.
- 폰 목업 아래쪽 팝업이 잘림 → 화면 위쪽에 두거나 빼고, 기능은 옆 목록 글로 설명.
- `word-break: keep-all` 이 없으면 한글이 단어 중간에서 끊김(스타일시트에 이미 있음).
- 첫 장 비율이 모든 장에 적용됨 → 전부 1080×1350.

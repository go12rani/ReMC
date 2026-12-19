# 인스타그램 카드 뉴스

- `cards.html` — 카드 8장 원본 (1080×1350, 인스타그램 4:5). 문구를 고치려면 이 파일을 수정.
- `node promo/render.js` — `out/remc-01.png` … `remc-08.png` 로 다시 그림 (Playwright + Chromium 필요).
- `caption.txt` — 게시글 본문 초안.
- 폰트: Pretendard 1.3.9 (SIL OFL 1.1, `fonts/OFL-Pretendard.txt`). npm 패키지 `pretendard@1.3.9` 에서 가져옴.
- 폰 화면은 실제 앱 화면을 본떠 그린 그림이며 숫자는 예시입니다.
- 같은 방식으로 새 카드 뉴스를 만들 땐 스킬 `.claude/skills/instagram-card-news` 를 쓴다("카드뉴스 만들어 줘").

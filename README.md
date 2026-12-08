# DK Slicer

Offline 3D-printing slicer for Android, built for an **Anet A8** on an **MKS TinyBee**
(ESP32, Marlin 2.x + ESP3DLib web UI). Slice STL / 3MF on the phone, then save the
G-code to the SD card or upload it to the board over its Wi-Fi — no PC, no internet.

> UI language: Korean (한국어). Launcher name: "DK Slicer".

---

## English

### Features
- **Import** STL (binary + ASCII) and 3MF (multiple objects, components, build-item
  transforms, `unit` → mm). Open from the file picker, or via *Open with* / *Share*.
- **Plate**: 220×220 bed, auto-centre / auto-arrange, drop to bed, uniform scale,
  rotate Z (slider, ±90°) and X/Y 90° buttons, move, duplicate, delete. Isometric 3D view
  with drag-to-orbit and pinch zoom.
- **Slicing engine** (pure Kotlin, background coroutine with progress):
  triangle/plane intersection → gap-tolerant loop stitching (handles flipped facets
  and small holes) → EvenOdd per object / NonZero between objects → perimeters by
  inward offsets → rectilinear sparse infill alternating ±45° → solid top/bottom
  detection by polygon difference with the layers above/below → skirt → nearest-
  neighbour ordering, inner walls before the outer wall → retraction only on travels
  that cross a wall. Polygon maths via [Clipper2-java](https://github.com/micycle1/Clipper2-java).
- **G-code**: Marlin flavour, absolute XYZ, **relative E (M83)**, M140/M104 → M190/M109,
  G28, purge line at the bed edge, `;LAYER:` / `;TYPE:` comments, `M73 P.. R..`
  progress, fan from layer 2, end: retract, lift Z, park X0 Y200, heaters off, M84.
  Estimated print time and filament length/weight.
- **Preview**: layer slider with walls / infill / solid / skirt / travel colours.
- **Output**: save `.gcode` through the system file picker (SD card), or
  **send to printer** over Wi-Fi with progress and optional *print after upload*.
- Presets: Anet A8 **PLA** (default) and **PETG**. Settings are persisted.

| Default (PLA) | |
|---|---|
| Layer / first layer | 0.2 mm (0.1–0.3) / 0.25 mm |
| Walls, top, bottom | 2, 4, 4 |
| Infill | 20 % rectilinear, ±45° alternating |
| Speeds | print 50, walls 40, first layer 20, travel 120 mm/s |
| Temperatures | 200 °C / 60 °C |
| Retraction | 4 mm @ 40 mm/s, no Z-hop |
| Skirt | 2 loops at 3 mm |
| Fan | 100 % from layer 2 |
| Extrusion width | 0.45 mm |

### Limitations
- **No supports**, no brim/raft, no bridges detection, no ironing, no variable layer height.
- Single extruder, Cartesian printers only; infill pattern is rectilinear (±45° per layer).
- No minimum-layer-time slowdown; time estimate is approximate (heat-up not included).
- No "thin wall"/gap fill: features narrower than ~2 extrusion widths may be skipped.
- Very large models (millions of triangles, thousands of layers) can use a lot of memory
  for the preview.

### Install
1. Download `DK_Slicer.apk` from the Releases page.
2. Open it on the phone and allow *Install unknown apps* for your browser / file manager.
3. Requires Android 8.0+ (minSdk 26). Universal APK (no native code).

### TinyBee Wi-Fi upload
1. Connect the phone to the board's access point (default SSID `MARLIN_ESP`).
   When Android says *"no internet"*, choose **keep connection**.
2. In **설정 → 프린터**, keep IP `192.168.0.1` (or the board's IP on your network) and
   tap **연결 테스트** (sends `[ESP800]`).
3. Slice, open **미리보기·출력**, tap **프린터로 전송**. Tick **업로드 후 바로 출력** to start
   the print automatically.

How it talks to ESP3D (all requests are bound to the Wi-Fi network, so Android won't
route them over mobile data):
- **Upload**: `POST http://<ip>/upload?path=/` (ESP3DLib 1.x, used by Marlin's
  `ESP3D_WIFISUPPORT`), `multipart/form-data` with fields `path=/`, `/<NAME>.GCOS=<size>`
  and the file part `myfile[]` with `filename="/<NAME>.GCO"`. The board stores files with
  8.3 names, so the app generates an 8.3 name itself. If `/upload` returns 404 it retries
  `/sdfiles` (ESP3D 3.x); the endpoint can also be chosen in settings.
- **Verify on SD (1.0.1+)**: the MKS TinyBee can report 100% while leaving no file on the card,
  so after the upload the app reads the SD listing back — `GET /upload?path=/` (ESP3DLib 1.x) or
  `GET /sdfiles?path=/` (ESP3D 3.x) — and checks that `<NAME>.GCO` is listed with the size that
  was sent (the board prints sizes like `12.34 KB`, so a ±0.01-unit rounding margin is allowed).
  A missing file is re-checked up to 3 times. If the file is missing or the size is wrong, the
  app shows *"업로드는 끝났지만 SD카드에 파일이 없어요"* with **다시 업로드** / **휴대폰에 G-code 저장**.
  If the listing can't be read, it says the upload could not be verified and offers
  **그래도 출력 시작**.
- **Start print**: `GET /command?commandText=M23%20/name.gco` then `M24`
  (`cmd=` is sent as well for ESP3D 3.x) — only after the SD check passed (or when you
  choose *그래도 출력 시작*).

### Build
```
# JDK 17 + Android SDK (platform 34, build-tools 34)
./gradlew :core:test            # JVM tests of the slicing engine
./gradlew :app:assembleRelease  # needs keystore/keystore.properties for signing
```
`keystore/keystore.properties` (not committed):
```
storeFile=keystore/dk-slicer-release.jks
storePassword=...
keyAlias=dkslicer
keyPassword=...
```
Without it, the release APK is built unsigned.

---

## 한국어

### 기능
- **불러오기**: STL(바이너리/ASCII), 3MF(여러 객체, 컴포넌트, 변환 행렬, 단위 변환). 파일 선택,
  "다른 앱으로 열기", "공유"로 열 수 있습니다.
- **플레이트**: 220×220 베드, 자동 중앙 정렬·자동 배치, 바닥에 붙이기, 배율, Z 회전(슬라이더/±90°),
  X·Y 90° 회전, 이동, 복제, 삭제. 3D 보기(드래그 회전, 핀치 확대).
- **슬라이싱 엔진**(Kotlin, 백그라운드 + 진행률): 단면 계산 → 틈새에 강한 윤곽 연결 → 벽(안쪽 오프셋)
  → ±45° 교차 직선 채우기 → 윗면/바닥 솔리드 자동 판별 → 스커트 → 최단 이동 순서, 벽을 가로지르는
  이동에서만 리트랙션.
- **G-code**: Marlin, 절대 XYZ, 상대 E(M83), 예열/대기, G28, 퍼지 라인, 레이어 주석, M73 진행률,
  종료 시 리트랙션·Z 상승·X0 Y200 파킹·히터 끄기·M84. 예상 시간과 필라멘트 길이/무게 표시.
- **미리보기**: 레이어 슬라이더, 경로 종류별 색상.
- **출력**: G-code 저장(SD 카드 등) 또는 Wi-Fi로 **프린터로 전송**(진행률, "업로드 후 바로 출력").
- 프리셋: Anet A8 **PLA**(기본), **PETG**. 설정은 자동 저장됩니다.

### 제한 사항
- **서포트 없음**, 브림/래프트·브리지 처리·다림질·가변 레이어 없음.
- 단일 노즐, 직교(Cartesian) 프린터 전용. 채우기 패턴은 직선(±45°)만.
- 최소 레이어 시간 감속 없음. 예상 시간은 대략치(예열 시간 제외).
- 압출 폭 2배보다 얇은 부분은 출력되지 않을 수 있습니다.

### 설치
1. Releases에서 `DK_Slicer.apk`를 받습니다.
2. 휴대폰에서 열고 "출처를 알 수 없는 앱 설치"를 허용합니다.
3. Android 8.0 이상.

### TinyBee Wi-Fi 업로드 사용법
1. 휴대폰을 보드 Wi-Fi(기본 `MARLIN_ESP`)에 연결합니다. "인터넷 없음" 알림이 뜨면 **연결 유지**를 선택하세요.
2. **설정 → 프린터**에서 IP(기본 `192.168.0.1`)를 확인하고 **연결 테스트**를 누릅니다.
3. 슬라이스 후 **미리보기·출력 → 프린터로 전송**. **업로드 후 바로 출력**을 켜면 바로 출력이 시작됩니다.
   파일 이름은 보드 규칙에 맞게 8.3 형식(예: `CUBE.GCO`)으로 바뀝니다.
4. 업로드가 끝나면 앱이 보드의 SD카드 목록을 다시 읽어 파일과 크기를 확인합니다. 파일이 없거나 크기가
   다르면 "업로드는 끝났지만 SD카드에 파일이 없어요" 창이 뜨고 출력은 시작하지 않습니다(**다시 업로드** /
   **휴대폰에 G-code 저장**). 목록을 읽지 못하면 확인할 수 없었다고 알려주고 **그래도 출력 시작**을 고를 수 있습니다.

## Changelog
- **1.0.1** — After a Wi-Fi upload, the app checks the board's SD listing for the file and its size
  (works around the MKS TinyBee "100% but no file" bug). The print is never auto-started unless that
  check passes. 업로드 후 SD카드에 파일이 실제로 있는지 확인하고, 확인되지 않으면 자동 출력하지 않습니다.
- **1.0.0** — First release.

## License
MIT — see [LICENSE](LICENSE). Third-party components: see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
(Clipper2-java is under the Boost Software License 1.0, which is MIT-compatible).

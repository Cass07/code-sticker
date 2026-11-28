# code-sticker

![image](/image/img1.png)

IntelliJ 에디터의 코드 위에 이미지 스티커를 겹쳐 표시하는 플러그인.

## 환경

| 항목 | 버전 | 설정 위치 |
| --- | --- | --- |
| 지원 범위 | IntelliJ IDEA 2026.1 ~ 2026.2 (`261` ~ `262.*`) | `gradle.properties` |
| 빌드용 SDK | IntelliJ IDEA 2026.2.2 | `gradle.properties` |
| JDK toolchain | 25 (바이트코드·JDK API는 21로 제한) | `gradle.properties` |
| Kotlin API·언어 버전 | 2.3 (2026.1 번들 stdlib 2.3.20) | `gradle.properties` |
| Kotlin | 2.3.21 | `build.gradle.kts` |
| IntelliJ Platform Gradle Plugin | 2.20.1 | `build.gradle.kts` |
| Gradle | 9.6.0 (Wrapper) | `gradle/wrapper/gradle-wrapper.properties` |

IDE 실행에는 SDK 배포본에 포함된 JetBrains Runtime을 사용한다.

## 테스트 & 빌드

```shell
./gradlew build        # 컴파일, 테스트, 플러그인 검증
./gradlew runIde       # 샌드박스 IDE에서 플러그인 실행
./gradlew buildPlugin  # build/distributions 에 설치용 zip 생성
./gradlew verifyPlugin # Plugin Verifier: 2026.1.5.2(verifyIdeVersions)와 빌드 대상 플랫폼에서 호환성 확인
./gradlew test -PplatformVersion=2026.1.5.2  # 지원 하한 플랫폼에서 테스트
```

설치된 IDE를 SDK로 쓰려면 `-PlocalIdeaPath="C:/Program Files/JetBrains/IntelliJ IDEA 2026.2.2"`처럼 경로를 넘기거나 `gradle.properties`의 주석을 푼다. 지정하지 않으면 `platformVersion`의 IDE를 내려받는다.

## 데이터 저장 위치

```
.idea/code-sticker/              공유: Git에 커밋한다
  stickers.json                  폴더, 이미지
  images/<sha256>.<ext>          이미지 파일 (개인 배치만 쓰는 이미지도 여기에 둔다)
  placements/<pathHash>.json     소스 파일 하나의 공유 배치
.idea/code-sticker-personal/     개인: 필요하면 직접 .gitignore에 추가한다
  placements/<pathHash>.json     소스 파일 하나의 개인 배치, 공유 배치의 "위치 잃음" 상태
```

- 배치는 소스 파일마다 파일 하나에 둔다. 파일 이름(`pathHash`)은 소스 파일 상대 경로의 SHA-256 앞 32자라서, 경로만 알면 바로 찾고 누가 계산해도 같다. 파일 안에도 `path`가 있다.
- 배치를 바꾸면 그 소스 파일의 배치 파일만 다시 쓴다. 배치가 모두 사라지면 그 파일을 지운다. `stickers.json`은 폴더나 이미지가 바뀔 때만 쓴다.

- 배치를 바꾸면 잠시 뒤(0.3초) 저장한다. 코드를 고쳐 앵커 줄이 움직인 것은 소스 파일을 저장하거나 에디터를 닫을 때 반영한다.
- JSON이 깨졌거나 지원하지 않는 데이터 버전이면(배포 전 형식 포함) 알림을 띄우고 그 파일은 덮어쓰지 않는다. 배치 파일 안의 `path`가 파일 이름과 맞지 않을 때도 같다. 항목 하나만 잘못되었으면 그 항목만 건너뛴다(다음 저장 때 빠진다).
- Git pull 등으로 JSON이 밖에서 바뀌면 바뀐 파일만 다시 읽는다. 외부 내용이 우선한다.
- `stickers.json`을 읽을 때마다(시작할 때와 외부 변경 시) 어떤 이미지 기록에도 연결되지 않은 `images/` 파일을 지운다. `stickers.json`이 없거나 깨졌으면 지우지 않고, 플러그인 이름 형식(`<sha256>.png|jpg|webp`)이 아닌 파일은 건드리지 않는다.
- 같은 조건에서, `stickers.json`에서 사라진 이미지를 쓰던 개인 배치도 지운다(팀원이 이미지를 삭제한 경우).
- IDE 안에서 파일·디렉터리 이름을 바꾸거나 옮기면 배치의 경로도 바뀐다. 파일이 지워지거나 IDE 밖에서 옮겨지면 "위치 잃음"이 되고, 파일이 다시 생기면(예: 브랜치를 되돌림) 열지 않아도 복구된다. 공유 배치의 "위치 잃음" 상태는 개인 배치 파일에만 기록한다.
- 배치를 지우면 보이는 쪽 기록만 지운다. 공유 배치를 개인으로 복사한 뒤 지우면 개인 복사본만 지워지고, 남아 있던 공유 배치가 다시 보인다.

## 팀과 공유 가능

- **커밋할 것:** `.idea/code-sticker/` 전체(`stickers.json`, `images/`, `placements/`).
- **커밋하지 않을 것:** `.idea/code-sticker-personal/`. 플러그인이 `.gitignore`를 고치지 않으므로 직접 추가한다.

  ```gitignore
  .idea/code-sticker-personal/
  ```

- `.idea/` 전체를 무시하는 프로젝트라면 공유 디렉터리만 예외로 둔다.

  ```gitignore
  /.idea/*
  !/.idea/code-sticker/
  ```

- **개인 상태로 남는 것:** 편집 모드, 새 배치 공유/개인 토글(`workspace.xml`), 공유 배치의 "위치 잃음" 상태(개인 배치 파일). 그래서 브랜치를 전환해도 `stickers.json`에 diff가 생기지 않는다.
- **충돌:** 배치는 소스 파일별 파일이라, 서로 다른 소스 파일에 스티커를 붙이면 충돌하지 않는다. 같은 소스 파일이어도 ID 순으로 정렬된 고정 포맷이라 대개 줄 단위로 합쳐진다. 충돌을 손으로 풀다가 JSON이 깨지면 플러그인이 알림을 띄우고 그 파일을 덮어쓰지 않으니, 고친 뒤 저장하면 다시 읽는다.
- 플러그인이 없는 팀원에게는 파일만 있고 아무 영향이 없다.

## 성능

- 스티커가 없는 에디터에는 레이어를 붙이지 않고, 편집·스크롤해도 아무 작업을 하지 않는다.
- 위치는 문서·접기·소프트 랩·inlay·글꼴 변경 이벤트가 있을 때만 다시 계산하고, 스크롤할 때는 계산하지 않는다. 상시 타이머가 없다(캐시 정리는 캐시에 이미지가 있을 때만 5분마다).
- 화면에 보이는 스티커만 그리고, 바뀐 영역만 다시 그린다.
- 이미지는 이미지당 한 번, 긴 변 600px 이하로 디코딩해 에디터끼리 공유한다. 마지막으로 그린 뒤 30분이 지나거나 합계가 64 MiB를 넘으면 오래 안 그린 것부터 해제한다.
- Tool Window는 변경을 0.15초 모아서 다시 그리고, 드래그처럼 위치만 바뀌면 다시 만들지 않는다.

측정 결과(`StickerPerformanceTest`, 화면 없는 소프트웨어 렌더링, 2026-11-27):

| 항목 | 결과 | 기준 |
| --- | --- | --- |
| 스크롤 한 프레임에 스티커 레이어가 더하는 그리기 (50개/2000줄) | 0.011 ms | 5 ms 이하 |
| 같은 조건, 450개 (한 화면에 약 9개) | 0.075 ms | 5 ms 이하 |
| 참고: 같은 뷰포트의 에디터 전체 그리기 | 0.715 ms | - |
| 편집 한 번에 따른 위치 재계산 (파일당 50개) | 0.28 ms | - |
| 스티커 없는 에디터에서 편집 50번 | 재계산 0회 | 0회 |
| 스티커 50개, 1초 유휴 | 재계산 0회 | 0회 |
| 이미지 캐시 (500개 배치, 300×300 이미지 20종) | 6.6 MiB | 64 MiB 상한 |
| 500개 배치 저장 (JSON 생성과 파일 쓰기) | 15.6 ms | - |


## 사용법

### Tool Window (오른쪽 사이드바의 **Code Sticker**)

- **+ (Add Images…)**: PNG, JPEG, WebP 파일을 여러 개 골라 가져온다. 선택한 폴더에 들어간다. 2 MiB 이상이면 300×300 안으로 줄여 PNG로 저장한다. 같은 이미지를 다시 가져오면 기존 것을 쓴다.
- **New Folder…**, 우클릭 메뉴의 **Rename…**, **Move to Folder…**: 논리 폴더로 정리한다. 폴더는 공유와 개인이 함께 쓴다.
- **Delete**: 선택한 이미지·폴더와 그것을 쓰는 모든 배치를 지운다. 확인 창에 지워질 공유/개인 배치 수를 따로 보여준다.
- **Edit Stickers** 토글(연필): 현재 선택된 에디터의 편집 모드를 켜고 끈다. 그 에디터에 스티커가 없으면 비활성화된다. 스티커 위 우클릭 메뉴, ESC와 같은 상태를 바꾼다.
- **New Stickers: Shared / Personal** 토글: 새로 놓는 배치를 공유로 할지 개인으로 할지. 기본은 개인이며 개인 설정(`workspace.xml`)에 저장한다.
- 이미지 옆에 공유/개인 사용 개수가 나온다.
- 이미지를 **더블클릭**하거나 Enter를 누르면 현재 에디터의 캐럿 위치에 놓는다. 일반 텍스트 에디터가 아니면 아무 일도 일어나지 않는다.
- 아래 **Lost placements** 목록: 위치를 잃은 배치. **Clean Up**으로 지운다. 잃은 배치가 없으면 숨는다.

### 에디터

- 에디터 우클릭 **Add Sticker Here…**: 이미지를 골라 우클릭한 지점에 놓는다. 목록의 **Import Image…**로 새 이미지를 가져와 바로 놓을 수도 있다.
- 스티커 위 우클릭:
  - **Edit Stickers**: 이 에디터의 편집 모드. 드래그로 이동, 오른쪽 아래 핸들로 크기 조절(비율 고정, 10~300), 맨 앞/맨 뒤/삭제. 드래그 중 **ESC**는 드래그를 취소하고, 그 밖에는 편집 모드를 끈다.
  - **Personal Sticker**: 공유/개인 전환. 공유에서 개인으로 바꾸면 개인에 복사하고 공유 기록은 남긴다.
## License

[MIT](LICENSE)

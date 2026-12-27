# MYiTH Core

자가진단 답변과 Worker의 역량 분석 결과로 학습 로드맵을 만드는 Spring Boot API 서버입니다. Core가 퀘스트를 구성하고 대시보드에 보여 줄 완료율을 계산합니다.

[STAR 보완안 저장](#star-보완안-저장) · [공통 보안 점검](#공통-보안-점검) · [파일 업로드](#파일을-첨부할-때) · [이벤트와 복구](#이번-브랜치에서-달라진-점) · [조회 개선](#화면에서-반복되던-조회-줄이기) · [검증 방법](#직접-검증하기) · [병합 전 확인](#병합-전-확인과-되돌리기)

## 요청을 보낸 사용자와 결과를 보는 사용자가 같은지 확인하기

**예를 들어 A가 로드맵을 만들었다면 진행률과 자기소개서 보완 결과도 A만 볼 수 있어야 합니다.** 로그인한 사람을 확인한 다음 대상 로드맵을 실제로 소유하는지 확인합니다. 서버 메모리에 결과가 이미 있어도 이 순서를 지킵니다.

```mermaid
flowchart TD
    A["로드맵 화면"] --> B["로그인 토큰 검증"]
    B --> C{"어떤 기능인가요?"}
    C -->|"파일 첨부"| D["계정별 경로와 임시 업로드 주소 발급"]
    D --> E["브라우저에서 S3로 직접 전송"]
    E --> F["로드맵 생성 시 파일 경로 재검사"]
    C -->|"첨부 없이 생성"| F
    F --> G[("로드맵과 보낼 이벤트 저장")]
    G --> H["RabbitMQ를 통해 Worker에 분석 요청"]
    H --> I["분석 결과를 받아 중복 여부 확인"]
    I --> J["로드맵 조립 후 저장 확정"]
    C -->|"진행률 구독"| K["로드맵 주인 확인 후 실시간 연결"]
    J --> K
    C -->|"보완 결과 조회"| L["요청과 퀘스트, 로드맵 소유자 확인"]
    L --> M["캐시 조회 후 결과 식별자 대조"]
    M --> N["처리 중, 완료, 실패 상태 반환"]
```

### 공통 보안 점검

| 점검할 질문 | 적용한 기준 | 확인할 코드 |
| --- | --- | --- |
| 누가 접근하나요? | 진행률 구독 직전에 로드맵 소유권을 확인합니다. 보완 결과는 보낸 요청의 기록과 삭제되지 않은 퀘스트, 로드맵, 로그인 계정이 연결될 때만 조회합니다. 기존 인증, 데모, 상태 확인, 문서 공개 경로는 유지합니다. | [접근 규칙](src/main/java/com/myith/core/config/SecurityConfig.java), [실시간 연결](src/main/java/com/myith/core/adapter/in/web/SseController.java), [소유자 조회](src/main/java/com/myith/core/adapter/out/persistence/OutboxJpaRepository.java) |
| 어떤 입력까지 받나요? | API 요청 본문과 메시지 본문은 각각 1 MiB까지 받습니다. 자가진단 답변은 200개, 경험 카드는 3개, 각 경험 본문은 20,000자, 주소는 2,048자까지 처리합니다. | [본문 제한](src/main/java/com/myith/core/common/JsonBodyLimit.java), [로드맵 입력](src/main/java/com/myith/core/adapter/in/web/RoadmapController.java), [이벤트 수신](src/main/java/com/myith/core/adapter/in/messaging/WorkerEventConsumer.java) |
| 비밀과 기록은 어떻게 관리하나요? | 공용 기본 서명 키를 제거했습니다. 인증 오류나 메시지 전송 실패를 기록할 때 외부 응답과 예외 원문을 제외합니다. 요청 추적 번호는 영문, 숫자, 밑줄과 하이픈만 1~64자 허용합니다. 그 외에는 서버에서 새 번호를 발급합니다. | [토큰](src/main/java/com/myith/core/application/auth/JwtProvider.java), [요청 추적](src/main/java/com/myith/core/common/TraceIdFilter.java), [이벤트 발행](src/main/java/com/myith/core/scheduler/OutboxRelayScheduler.java) |
| 오류와 응답은 어떻게 처리하나요? | 잘못된 JSON은 400, 초과 본문은 413, 입력 항목 검증 실패는 422로 구분합니다. 브라우저 출처는 전체 주소로 등록하고 이전 페이지 주소 전달을 제한합니다. 만료된 결과는 조회 시 즉시 제외하고 조회되지 않은 결과도 1분 간격으로 정리합니다. | [오류 응답](src/main/java/com/myith/core/common/GlobalExceptionHandler.java), [출처 설정](src/main/java/com/myith/core/config/CorsConfig.java), [캐시 정리](src/main/java/com/myith/core/adapter/out/cache/InMemoryAiEnhancementResultStore.java) |
| 어디까지 자동 검증했나요? | 테스트 계정 간 분리, 서명 요청, 처리 크기, 결과 재조회와 동시 처리를 검사했습니다. 임시 RabbitMQ로 Worker와 메시지를 주고받았습니다. 실제 소셜 로그인, S3 전송과 브라우저 실시간 연결은 별도 확인이 필요합니다. | [API 테스트](src/test/java/com/myith/core/config/ApiBoundaryTest.java), [파일 테스트](src/test/java/com/myith/core/application/upload/PortfolioKeyTest.java), [결과 조회 테스트](src/test/java/com/myith/core/adapter/in/web/AiEnhancementControllerTest.java) |

#### 토큰과 브라우저 설정

- 서버 시작 전에 `JWT_SECRET`에 UTF-8 기준 32바이트 이상의 무작위 서명 키를 주입하세요. 키를 바꾸면 기존 토큰은 사용할 수 없습니다. 테스트에서는 별도의 테스트 설정을 사용합니다.
- API에 사용하는 접근 토큰과 재발급용 토큰은 용도를 구분하고 서명, 만료, 사용자 번호를 검사합니다. 같은 초에도 서로 다른 토큰을 발급합니다. 재발급 API는 기존처럼 새 접근 토큰만 반환합니다. 재발급용 토큰을 한 번 쓰고 폐기하는 기능은 포함하지 않습니다.
- `CORS_ALLOWED_ORIGINS`에 브라우저의 출처를 쉼표로 구분해 지정하세요. 프리뷰 주소도 정확한 주소를 등록합니다. 별표가 있는 설정은 시작할 때 거부합니다. 브라우저 출처 확인은 로그인이나 소유권 확인을 대신하지 않습니다.
- Gradle 8.13 래퍼 JAR을 [공식 체크섬](https://gradle.org/release-checksums/)과 대조하고 [배포 파일 검증값](gradle/wrapper/gradle-wrapper.properties)을 고정했습니다. 로컬 비밀 파일의 실수 방지를 위해 `.gitignore`를 보완했습니다. 이미 추적되는 파일에는 적용되지 않습니다.

### 파일을 첨부할 때

1. 로그인 후 `POST /api/uploads/presign`에 파일명, 파일 형식, 선택 사항인 크기를 보냅니다. 예를 들어 `{"fileName":"경험 정리.pdf","contentType":"application/pdf","sizeBytes":2048}`입니다. Core가 유효 시간이 정해진 업로드 주소와 파일 경로를 발급합니다.
2. 브라우저는 발급된 주소에 파일을 직접 전송합니다. 요청한 파일 형식과 동일한 `Content-Type`을 사용하세요. 크기를 제공하면 1바이트부터 기본 10 MiB까지만 허용하고 해당 길이도 서명합니다. 주소 자체가 일시적인 쓰기 권한을 담고 있으므로 로그나 이슈에 붙이지 마세요.
3. `POST /api/roadmaps`의 `experiences[].fileKey`에는 발급받은 경로를 그대로 보냅니다. 기존 최상위 `fileKey` 입력도 유지합니다. 다른 계정의 경로나 예전 형식은 400 `UNSUPPORTED_FILE_TYPE`으로 처리하므로 현재 계정으로 다시 업로드하세요.

[경로 규칙](src/main/java/com/myith/core/application/upload/PortfolioKey.java)은 `uploads/<사용자 번호>/<소문자 UUID v4>/<파일명>`입니다. 파일명은 확장자 포함 150자까지이며 한글, 영문, 숫자, 공백, 밑줄, 괄호, 마침표, 하이픈을 허용합니다. 처음과 끝의 공백, 연속 마침표와 경로 구분자는 허용하지 않습니다. PDF, PNG, JPG, JPEG, ZIP, TAR.GZ를 파일 형식과 대조합니다.

**확인 범위**는 발급할 때의 파일 정보와 [로드맵 생성 시 계정별 경로 검사](src/main/java/com/myith/core/application/roadmap/RoadmapCreateService.java)입니다. 실제 파일의 존재 여부와 내용은 이 검사로 판정할 수 없습니다. 기존 클라이언트가 `sizeBytes`를 생략하면 길이가 서명되지 않습니다. 파일 형식과 크기를 읽는 쪽에서도 확인해야 합니다.

**전환 순서**는 Core를 먼저 적용하고 새 경로의 업로드를 확인한 다음 Worker를 전환하는 것입니다. 사용자 번호가 없는 과거 경로를 계정에 임의로 연결하지 마세요. 변경된 Worker는 이전 경로의 파일을 가져오지 않고 텍스트로 진행합니다. PDF와 이미지 파일만 분석 대상이며 ZIP과 TAR.GZ도 텍스트로 진행합니다. 과거 파일이 필요하다면 새로 올린 뒤 분석을 요청하세요.

### 진행률과 보완 결과를 확인할 때

- 진행률은 서버가 화면에 새 값을 보내는 SSE 방식입니다. `GET /api/roadmaps/rmp_42/progress`에서 해당 로드맵이 없으면 404, 다른 사용자의 로드맵이면 403입니다. 이전 연결이 늦게 끝나도 새 연결을 지우지 않습니다.
- 보완 요청은 `202` 응답에서 받은 `aie_<UUID>`로 `GET /api/ai-enhancements/{requestId}`를 조회합니다. 보낸 이벤트 기록이 없거나 소유자가 다르거나 관련 데이터가 삭제되면 404입니다. 요청 기록을 삭제하는 보존 정책을 도입할 때는 결과 조회 가능 시간도 함께 검토하세요.
- [보완 요청](src/main/java/com/myith/core/application/quest/QuestDetailService.java)의 메시지 본문은 접두사 없는 UUID 문자열 `requestId`와 숫자 `userId`, `questId`, `roadmapId`를 사용합니다. [결과 응답](src/main/java/com/myith/core/adapter/in/web/AiEnhancementController.java)에서 식별자가 서로 다르면 본문을 반환하지 않고 `FAILED`와 `INTERNAL_ERROR`를 전달합니다. 일부 식별자가 없던 과거 응답도 DB에서 요청 소유권을 먼저 확인합니다.
- HTTP와 브로커의 본문 한도는 각각 1,048,576바이트입니다. 글자 수와 실제 전송 바이트 수가 다르므로 보낼 이벤트도 UTF-8 직렬화 후 검사합니다. 이미 저장된 초과 건은 발행 단계에서 실패로 표시하고, 수신한 초과 건은 처리 이력을 남기기 전에 건너뜁니다. 한도를 넘은 이전 메시지는 원문을 로그에 남기지 말고 입력 크기를 줄여 다시 요청하세요.

## STAR 보완안 저장

**보완을 기다리는 사이에 다른 창에서 경험을 고쳤다면 먼저 저장한 글을 지킵니다.** STAR는 상황, 과제, 행동, 결과를 네 칸에 적는 경험 기록입니다. 퀘스트 진행 상태가 그대로인 채 글만 수정되면 기존 `version`도 그대로일 수 있습니다. 새 경로에서는 저장된 글, 입력창의 현재 내용, 사용자가 검토한 보완안을 각각 확인합니다. **화면이 아래 절차로 전환한 경우에만** 이 검사가 적용됩니다.

```mermaid
flowchart TD
    A["상세에서 글과 starVersion 읽기"] --> B["편집 중인 원문과 버전으로 보완 요청"]
    B --> C["요청 번호와 baseVersion 보관"]
    C --> D["완료된 제안을 원문 옆에 표시"]
    D --> E["사용자가 적용 선택"]
    E --> F{"내 요청이고 저장본과 원문이 그대로인가요?"}
    F -->|아니요| G["저장 중단, 입력창 유지"]
    F -->|예| H{"서버에 남은 완료본이 검토한 제안과 같나요?"}
    H -->|아니요| G
    H -->|예| I["보완안을 저장하고 상세 다시 읽기"]
```

### 화면에서 연결하는 순서

1. `GET /api/quests/qst_42` 응답의 `data.star`와 `data.starVersion`을 한 쌍으로 보관합니다. 처음 작성해 `star`가 `null`이어도 버전값은 있습니다. 예시의 꺾쇠 부분은 실제 응답값으로 바꾸세요.
2. `POST /api/quests/qst_42/ai-enhancements`에 **아직 저장하지 않은 편집 내용**과 상세에서 받은 버전값을 보냅니다. 화면에 보관한 버전만 새로 바꿔 보내면 원래 보던 글과 연결이 끊깁니다.

```json
{
  "expectedStarVersion": "<상세의 starVersion>",
  "star": {"situation":"지원 요청","task":"목록 조회","action":"인덱스 검토","result":"지연 감소"}
}
```

3. 응답이 `202`이면 `{"data":{"requestId":"aie_<UUID>","baseVersion":"<적용용 버전>"}}`에서 두 값을 함께 보관합니다. `GET /api/ai-enhancements/{requestId}`로 제안을 조회합니다. 예를 들어 `data.status`가 `COMPLETED`이고 `data.enhancedStar`가 있을 때 원문 옆에 제안을 보여 줍니다. 실패 문구, 피드백, 자기소개서 초안은 저장 대상에서 제외합니다.
4. 사용자가 확인하면 `POST /api/quests/qst_42/ai-enhancements/{requestId}/apply`를 호출합니다. `currentStar`는 **지금 입력창의 네 칸**입니다. 요청 당시 복사해 둔 원문을 대신 보내거나 먼저 제안으로 덮어쓰면 편집 여부를 판단할 수 없습니다. `reviewedStar`에는 확인한 `enhancedStar`를 그대로 넣습니다.

```json
{
  "baseVersion": "<202의 baseVersion>",
  "currentStar": {"situation":"지원 요청","task":"목록 조회","action":"인덱스 검토","result":"지연 감소"},
  "reviewedStar": {"situation":"지원 요청","task":"목록 조회","action":"인덱스를 검토했습니다.","result":"지연 감소"}
}
```

5. 성공 예시는 `200`과 `{"data":{"questId":"qst_42","status":"OPEN"}}`입니다. 적용 중 추가 편집을 막고 성공 후 상세를 다시 읽어 글과 버전을 함께 갱신하세요. 응답이 끊기면 먼저 상세를 읽어 저장 여부를 확인하세요. 이 호출로 퀘스트가 완료되지는 않습니다.

| 응답 | 화면에서 할 일 |
| --- | --- |
| `409 STAR_CHANGED` | 저장본, 입력 내용 또는 요청별 버전이 달라졌습니다. 임시 입력을 보관하고 최신본과 다시 비교하세요. 일반 저장으로 자동 재시도하지 마세요. |
| `409 PROPOSAL_UNAVAILABLE` | 제안이 만료됐거나 완료본, 식별자, 검토 내용이 맞지 않습니다. 결과를 다시 확인하고 필요하면 새로 요청하세요. |
| `404 NOT_FOUND` / `409 QUEST_LOCKED` | 현재 계정과 퀘스트에 해당하는 요청이 없거나 퀘스트가 잠겼습니다. 해당 화면을 다시 확인하세요. |
| `400` / `422` | 요청 번호 형식, 필수값, 버전값 또는 항목별 2,000자 제한을 확인하세요. |

### 검증 결과와 적용 범위

| [같은 DB에서 비교한 사례](src/test/java/com/myith/core/application/quest/StarEnhancementReviewTest.java) | 결과 |
| --- | --- |
| 다른 창이 글을 고친 뒤 같은 제안을 저장 | 기존 호환용 `PUT /star`는 1건 중 1건을 덮어썼습니다. 새 `/apply`는 1건 중 0건을 덮어썼고 409를 반환했습니다. 두 경로가 같은 코드와 데이터에서 보이는 동작을 비교했습니다. |
| 아직 저장한 글이 없을 때 서로 다른 제안 4건을 동시에 적용 | 한 건만 저장했고 나머지 3건은 `STAR_CHANGED`로 중단됐습니다. DB에 남은 글도 한 건입니다. |
| 검토 중 원문 수정, 다른 요청의 버전 사용, 다른 사용자나 퀘스트의 결과, 만료된 결과 | 해당 제안으로 저장되지 않았습니다. 보완 요청 단계에서 이미 지난 버전을 보내면 Worker에 보낼 이벤트도 추가하지 않습니다. |

- [버전 확인](src/main/java/com/myith/core/application/quest/StarEnhancementReview.java)은 기존 서명 비밀값에서 용도를 구분해 만든 키로 HMAC을 계산합니다. 서버만 만들 수 있는 확인값으로 사용자, 퀘스트, 저장된 글과 수정 시각을 묶고, 적용용 값에는 요청 번호와 네 칸의 입력을 추가로 묶습니다. 빈 입력은 Worker에 보낼 때처럼 빈 문자열로 맞춥니다. 키 교체 후에는 다시 조회하고 새로 요청하세요. 별도 원문 이력이나 테이블은 추가하지 않습니다.
- [저장 처리](src/main/java/com/myith/core/application/quest/QuestDetailService.java)는 같은 퀘스트의 DB 행을 잠근 뒤 저장본을 다시 읽고 한 트랜잭션에서 확인과 저장을 마칩니다. 첫 작성에는 잠글 STAR 행이 없어 부모인 퀘스트를 사용합니다. 같은 퀘스트의 동시 저장은 앞선 처리가 끝날 때까지 대기합니다.
- 캐시에서 `COMPLETED`, 요청 번호와 사용자, 로드맵, 퀘스트 번호가 모두 일치해야 합니다. 제안은 네 문자열로 구성되며 최소 한 칸에 내용이 있어야 합니다. 캐시 기본 보관 시간은 30분입니다. 서버 재시작이나 다른 인스턴스에서 조회해 결과를 찾을 수 없으면 적용을 중단합니다. 이 검사는 제안 내용의 사실 여부까지 판단하지 않습니다.
- **전환과 되돌리기**는 Core를 먼저 반영하고 화면에서 위 경로를 선택하도록 연결합니다. Worker 메시지와 DB 스키마는 유지합니다. 기존 요청이 `expectedStarVersion`을 생략하면 `202`의 `data`에는 예전처럼 `requestId`만 있습니다. 수동 저장용 `PATCH /complete`의 `star`와 이전 화면의 `PUT /star`도 계속 동작하며 과거 보완 요청의 버전은 확인하지 않습니다. 되돌릴 때는 화면에서 새 적용 호출을 먼저 끄세요. 이미 저장된 글은 자동으로 복원되지 않습니다.

## 이번 브랜치에서 달라진 점

`test/worker-event-consistency`는 `main`의 `dcb341a`에서 시작했습니다. 리뷰할 때는 **같은 로드맵을 두 번 만드는 상황**과 **저장 도중 실패한 경우**를 먼저 확인해 주세요.

예를 들어 Worker가 로드맵 42번의 분석을 끝낸 시점에 복구 스케줄러도 42번을 발견할 수 있습니다. 먼저 처리한 쪽이 퀘스트와 대시보드를 저장하면 뒤에서 기다리던 쪽은 최신 상태를 확인하고 종료합니다. 저장이 실패하면 미완성 퀘스트와 처리 기록이 함께 취소됩니다. 사용자에게는 저장이 완료된 뒤에만 `done`이 전달됩니다.

| 상황 | 기존 main | 이번 변경 |
|---|---|---|
| 같은 이벤트를 여러 서버가 수신 | 처리 여부를 조회한 다음 별도로 저장 | 고유한 이벤트 ID를 한 번의 INSERT로 선점합니다. 이미 처리한 ID면 변경을 생략합니다. |
| 다른 이벤트가 동일 로드맵을 가리킴 | 서로 다른 이벤트 ID여서 동시에 조립 가능 | 해당 로드맵 행을 잠그고 최신 상태가 `ANALYZING`일 때만 조립합니다. |
| 진행률과 이전 형식의 피드백 | 처리 기록을 먼저 조회 | 현재 서버의 연결만 확인합니다. 진행률을 위한 처리 이력 조회는 0회입니다. Worker의 최종 진행률 뒤에 90%를 다시 보내지 않습니다. |
| 복구 대상 조회 | 후보 전체를 한 트랜잭션에서 처리하고 조립 시 역량을 다시 조회 | 후보 ID만 가져오고 한 건씩 독립적으로 처리합니다. 역량을 한 번 읽어 대기 판단과 조립에 함께 사용합니다. |
| 스냅샷 저장 실패 | 즉시 조립에서 예외를 내부 처리하거나 복구 배치 전체에 영향을 줄 수 있음 | 해당 건의 쓰기만 취소합니다. 다음 후보는 계속 처리합니다. |
| 완료 알림과 AI 보완 결과 | DB 커밋 전에 사용자에게 결과가 보일 수 있음 | 커밋 이후에만 연결된 화면에 알림을 보냅니다. 메모리 캐시도 커밋 후에 채웁니다. |

### 이벤트 하나가 처리되는 순서

1. [WorkerEventConsumer](src/main/java/com/myith/core/adapter/in/messaging/WorkerEventConsumer.java)가 헤더의 이벤트 종류와 UUID, JSON 본문, 작업별 ID를 확인합니다. 형식이 잘못된 메시지는 처리 기록을 만들지 않습니다. 원문이나 AI 답변을 로그에 출력하지 않습니다.
2. [WorkerEventService](src/main/java/com/myith/core/application/roadmap/WorkerEventService.java)가 [processed_event에 INSERT](src/main/java/com/myith/core/adapter/out/persistence/ProcessedEventJpaRepository.java)합니다. 이미 처리한 키는 PostgreSQL의 `ON CONFLICT DO NOTHING`으로 건너뜁니다. 이 구문은 기존 기본 키를 사용합니다.
3. [로드맵 행 잠금](src/main/java/com/myith/core/adapter/out/persistence/RoadmapJpaRepository.java)을 확보한 뒤 삭제 여부와 상태를 확인합니다. 이미 `READY` 또는 `FAILED`이면 다시 조립하지 않습니다. 작업 중 다른 로드맵은 각자 처리할 수 있습니다.
4. [RoadmapCreateService](src/main/java/com/myith/core/application/roadmap/RoadmapCreateService.java)가 자가진단과 근거 있는 역량을 결합합니다. 처리 기록, 퀘스트, 스냅샷, 로드맵 상태는 한 트랜잭션에서 저장됩니다.
5. 성공한 뒤에만 서버에서 화면으로 보내는 단방향 알림인 SSE로 `done`과 `{"roadmapId":"rmp_42"}`를 전달합니다. 프로필이 없으면 기존 규칙대로 `FAILED`와 오류 알림을 처리합니다.

### 늦어진 분석을 복구하는 기준

[ConsistencyScheduler](src/main/java/com/myith/core/scheduler/ConsistencyScheduler.java)는 1분마다 지연 후보를 찾습니다. 잠금을 기다리는 동안 다른 서버가 재시도했을 수도 있어서 마지막 변경 시각과 재시도 횟수를 다시 읽습니다.

- `CompetencyExtracted`가 도착했으면 추출 결과가 빈 배열이어도 자가진단으로 바로 조립합니다.
- 이벤트가 도착하지 않았어도 역량 데이터가 있으면 복구 시 바로 조립합니다.
- 두 신호가 모두 없으면 기본 180초 이상 지연된 건을 대상으로 재시도합니다. 세 번째 시도에서 자가진단으로 조립합니다. 기다리는 동안 마지막 변경 시각도 갱신됩니다.
- 기본값은 [application.yml](src/main/resources/application.yml)의 `policy.analysis.timeout-seconds`, `policy.consistency.max-retries`, `policy.ai-enhancement.result-ttl-minutes`에서 확인할 수 있습니다.

## 화면에서 반복되던 조회 줄이기

한 번에 여러 항목을 표시할 때 각 항목을 순회하며 같은 종류의 조회를 반복하던 부분을 정리했습니다. 아래 횟수는 해당 단계의 저장소 호출을 기준으로 합니다. 실제 운영 응답 시간은 별도 측정이 필요합니다.

| 화면과 작업 | 기존 동작 | 변경 후 |
|---|---|---|
| [직무 목록](src/main/java/com/myith/core/application/roadmap/JobQueryService.java) | 직무마다 최신 프로필의 전체 데이터를 조회 | 직무 코드와 최신 버전의 역량 축만 한 번에 가져옵니다. 직무 목록이 비면 조회를 건너뜁니다. |
| 직무 프로필 생성 요청 | 누락된 직무마다 최근 한 시간의 요청 이력을 확인 | 누락된 직무의 요청 이력을 한 번에 확인합니다. 이미 요청한 직무를 제외하고 기존 순서로 발행합니다. 주간 갱신도 한 번의 조회를 공유합니다. |
| [대시보드 경험 카드](src/main/java/com/myith/core/application/dashboard/DashboardQueryService.java) | 완료 퀘스트마다 STAR 기록을 읽고 필요한 NCS 이름을 각각 조회 | 본인 소유이며 삭제되지 않은 기록을 한 번에 읽습니다. 실제 카드에 필요한 NCS 코드만 중복을 제거해 한 번 더 읽습니다. 카드가 없으면 해당 조회를 생략합니다. |
| [스냅샷 재계산](src/main/java/com/myith/core/application/dashboard/SnapshotService.java) | 최고 성장 단계와 버전 필드를 따로 조회 | 한 번 읽은 스냅샷에서 두 값을 함께 사용합니다. |

[조회 테스트](src/test/java/com/myith/core/application/BatchReadTest.java)는 여러 퀘스트의 카드 순서, 누락된 자료 처리, 같은 NCS 코드 중복 제거, 직무 프로필 생성 요청 재발행 방지를 확인합니다. 실제 JPA 쿼리도 테스트용 스키마에서 최신 버전, 사용자, 삭제 여부를 구분하는지 검사합니다.

## 직접 검증하기

### 보안 동작만 먼저 확인하기

Java 21에서 아래 테스트를 실행합니다. 외부 서비스 계정 없이 로컬 테스트 대역과 테스트용 데이터로 확인할 수 있습니다.

```bash
./gradlew test --tests '*ApiBoundaryTest' --tests '*PortfolioKeyTest' \
  --tests '*AiEnhancementControllerTest' --tests '*InMemoryAiEnhancementResultStoreTest' \
  --tests '*WorkerEventConsumerTest' --tests '*OutboxSizeTest' --rerun-tasks
```

| 테스트 조건 | 기대하는 결과 |
| --- | --- |
| 본인과 다른 계정으로 같은 로드맵의 진행률 구독 | 소유자의 연결만 등록합니다. |
| 결과가 캐시에 있지만 소유권 조회 결과가 없음 | 404로 응답하고 캐시의 내용을 돌려주지 않습니다. |
| 등록한 계정의 새 파일 경로와 과거 경로 비교 | 새 경로만 허용합니다. 파일 형식과 선택한 길이가 업로드 서명에 포함되는지 확인합니다. |
| 잘못된 JSON과 1 MiB를 넘는 요청 | 각각 400과 413을 반환하고 오류에 입력값을 싣지 않습니다. |
| 한글을 포함해 UTF-8 바이트 한도를 넘는 이벤트 | 전송 대상 기록을 새로 저장하지 않습니다. |

### 전체 테스트와 동시 처리 확인

Java 21에서 다음 명령을 실행합니다. Gradle 8.13 래퍼 파일과 실행 스크립트를 복구했습니다. 기본 테스트에는 H2의 PostgreSQL 호환 모드가 사용됩니다. 외부 브로커나 운영 데이터가 필요 없습니다.

```bash
./gradlew test --rerun-tasks
./gradlew test --tests '*WorkerEventTransactionTest' --rerun-tasks
./gradlew test --tests '*StarEnhancementReviewTest' --rerun-tasks
```

실제 PostgreSQL에서도 재현하려면 별도 로컬 서버에 테스트 전용 `myith_core_test` DB와 스키마 생성 권한이 있는 `myith_test` 계정을 준비합니다. `MYITH_TEST_PG_PASSWORD`는 로컬 환경에서만 주입하세요. 아래 예시는 55478 포트를 사용합니다. 테스트는 127.0.0.1의 해당 DB에 임의 이름의 전용 스키마를 만들고 테스트가 끝나면 그 스키마만 제거합니다.

```bash
MYITH_TEST_PG_PORT=55478 ./gradlew test --rerun-tasks
```

| 확인 항목 | 관찰한 결과 |
|---|---|
| Java 21 전체 테스트 | H2 2.3.232와 PostgreSQL 17.5에서 각각 88건 통과, 건너뛴 테스트 0건 |
| STAR 적용 경로 8건 | 요청과 결과 조회, 저장은 MockMvc와 JPA로 확인하고 로그인 사용자와 Worker 응답은 테스트용 값으로 넣었습니다. 실제 브라우저와 모델은 연결하지 않았습니다. |
| 같은 이벤트 2건, 새 이벤트 1건, 복구 1건 동시 시작 | 서로 다른 이벤트 ID 2개가 기록되고 퀘스트 저장은 1회입니다. 완료 알림도 1회입니다. |
| 스냅샷 저장 실패 | 실패한 로드맵의 퀘스트 쓰기와 이벤트 선점이 취소되고 다음 후보는 정상 완료됩니다. |
| 재시도와 만료 기준 | 같은 기준 시각으로 두 번 복구해도 재시도 횟수는 한 번 증가합니다. |
| 기존 정책 확인 | [자가진단만 있는 축의 완료율](https://github.com/myith-sw/myith-core/commit/f2dbf1b)과 [동일 레벨 해금](https://github.com/myith-sw/myith-core/commit/074a211)에 맞춰 오래된 테스트 기대값을 갱신했습니다. |

[트랜잭션 테스트](src/test/java/com/myith/core/application/roadmap/WorkerEventTransactionTest.java)는 실제 JPA 조회, 잠금, 로드맵 조립과 상태 저장을 실행합니다. 외부 역량 조회와 알림은 테스트 대역으로 대체하고 퀘스트 저장은 같은 DB의 검증용 테이블에 기록합니다. [메시지 테스트](src/test/java/com/myith/core/adapter/in/messaging/WorkerEventConsumerTest.java)는 잘못된 UUID, 숫자 범위, 중복 JSON 필드, 진행률 경로를 확인합니다. JPA 초기화 과정에서 발견한 소프트 삭제 쿼리 5곳의 시각 타입도 `Instant`로 맞췄습니다.

### Worker와 메시지 왕복 확인하기

두 저장소가 같은 상위 폴더에 있다고 가정합니다. Core는 이 브랜치, [Worker](https://github.com/myith-sw/myith-worker/tree/test/competency-evidence)는 `test/competency-evidence`를 사용하세요. JDK 21로 위의 전체 테스트를 먼저 실행해 Gradle 의존성을 준비하고, Worker README에 따라 가상환경을 만듭니다. Docker에는 `rabbitmq:3-management-alpine` 이미지가 있어야 합니다.

```sh
# myith-core 폴더에서 시작
cd ../myith-worker
.venv/bin/python -m scripts.check_delivery --core ../myith-core
```

[검사 코드](src/test/java/com/myith/core/adapter/in/messaging/WorkerDeliveryCheck.java)는 Core 발행기에서 가상 요청 두 건을 보내고 Python Worker가 처리한 결과를 Core 수신기로 받습니다. 임시 브로커는 로컬에만 열리고 실행 후 종료됩니다. 로그의 **ids=matched**는 진행률 25 → 60 → 90 → 100, 역량 결과 한 건, 모델 미연결 시 보완 실패 한 건이 도착했고 요청 번호와 사용자, 퀘스트 및 로드맵 번호가 일치한다는 뜻입니다.

이 검사는 DB 저장소, 도메인 서비스와 브라우저 알림에는 대역을 사용합니다. 실제 DB의 동시 처리 검사는 위 트랜잭션 테스트에서 별도로 실행합니다.

## 병합 전 확인과 되돌리기

- 기존 HTTP 경로와 테이블 스키마를 유지하고 검토한 STAR 보완안을 적용하는 경로를 추가했습니다. 파일 경로와 조회 권한 변경, 사용자 번호가 추가되는 보완 응답은 Core와 Worker의 적용 순서를 함께 확인하세요. Worker 소유 테이블에는 쓰지 않습니다.
- DB 상태와 실시간 알림은 분리됩니다. 커밋 직후 서버가 종료되면 알림이 유실될 수 있습니다. SSE 연결과 AI 보완 결과 캐시가 서버 메모리에 있어 여러 인스턴스 사이의 알림 전달과 재시작 후 결과 보존은 별도 검증이 필요합니다.
- 로컬 RabbitMQ 전달은 확인했습니다. 여러 서버에 연결된 브라우저, 운영 브로커 설정과 실제 처리량은 별도로 확인해야 합니다.
- 검토 단계에서는 `main`으로 돌아가면 됩니다. 배포 후 복구할 경우 소비와 스케줄러를 잠시 멈추고 진행 중 트랜잭션을 마친 뒤 이전 버전으로 교체합니다. 처리 기록을 삭제할 필요가 없습니다. PR은 테스트만 수행하고 `main`에 병합하면 기존 배포 워크플로가 실행될 수 있습니다.

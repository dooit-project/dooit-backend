# 개인 기록함에 캡처 한 장 저장하기

2026-12-30 · 서버 기술 설계 v2 · B2 수정 후 독립 재검토 전

등록 계정으로 캡처 한 장을 선택해 저장하면 제목을 쓰지 않아도 개인 기록함에 **캡처한 이미지**가 생긴다. 다른 기기에서 같은 계정으로 새로고침하면 같은 할 일에서 사진을 열 수 있다. 오늘로 옮기거나 완료해도 그 사진이 남는다. 삭제하면 다시 보낼 수 있는 이전 요청이 와도 살아나지 않는다.

이 문서는 구현할 계약이다. API, DDL, 테스트는 아직 적용하거나 실행하지 않았다. [설계 JSON](./inbox-image-design-2026-12-30.json)에 원래 B1~B5와 검증 준비 조건을 고정했다. 기준 소스 12개에 대한 workflow snapshot은 `ee68844a6b5b65dad2af5d489c1b73b8cfe48581b30f94f743a63e0f7f7c6f1c`다.

## 1. 기존 할 일에 저장하는 이유

| 현재 코드에서 확인한 동작 | 이번 계약과 실패를 피하는 방법 |
|---|---|
| `task/dto/TaskRequest`는 제목을 요구한다. `task/service/TaskCreationService.createForOwner`는 반복이 없는 단건도 저장한다. `Task.applyInitialStatus`는 시간 없는 항목을 INBOX로 둔다. | 이미지 전용 POST가 고정 제목과 선택 메모로 일반 개인 Task를 만든다. 제목 필수 검증을 전역으로 바꾸지 않는다. `quickCaptureForOwner`를 거치면 메모 속 날짜가 해석될 수 있다. |
| `dooit-mobile/src/features/today/inbox-capture.ts`는 날짜 없는 TODO, 알림 끔과 일반 `description`에 원문을 담는다. `TaskRequest`와 모바일은 설명 300자를 허용하지만 `schema.sql`의 `TASK.DESCRIPTION`은 VARCHAR(255)이고 `Task.description`에 별도 길이 지정이 없다. | 이미지 메모는 원문 UTF-16 255단위까지로 제한한다. 메모에서 제목이나 URL을 추출하지 않는다. 기존 메모·링크 POST나 300자 계약은 건드리지 않는다. 일반 설명 256~300자의 저장 격차는 별도 확인 대상이다. |
| `TaskService.getInboxTasksForOwner`는 `TaskRepositoryImpl.findByStatus`의 owner·PERSONAL 조건으로 조회하고 `TaskResponse.from`을 호출한다. 검색은 소유 Task 전체를 읽어 필터링한다. | 목록에서 Task 한 행의 표시 값만 읽는다. Task에 BLOB을 직접 넣거나 역방향 이미지 연관을 달면 검색·추천·목록까지 큰 데이터나 행별 추가 조회가 번질 수 있다. |
| `TaskTxService.moveToTodayTxForOwner`, `completeTxForOwner`, `updateTxForOwner`는 같은 Task를 갱신한다. `Task.moveScheduleTo`는 미정 항목을 종일 일정으로 바꿀 수 있다. | 이미지 참조 기준은 변하지 않는 Task ID다. 생성 때만 날짜를 비운다. 오늘 이동 뒤에도 `startAt=null`이라고 가정하지 않는다. 편집·완료·다시 열기·기록함 복귀도 원래 경로를 쓴다. |
| `build.gradle`은 Java 25, Spring Boot 4.0.6, JPA, MySQL과 test H2를 사용한다. | 현재 DB에서 Task와 사진을 같이 커밋한다. 단말 URI·서버 로컬 파일은 다른 기기나 인스턴스에서 접근을 보장하기 어렵다. 별도 오브젝트 저장소는 파일과 DB 사이의 보상 삭제와 별도 자격 증명이 필요하다. |

서버 파일 경로의 Java 기준은 `src/main/java/pj/dooit`다. 한 Task당 한 장만 생성 시에 연결한다. 기존 Task에 나중에 첨부, 사진만 교체·삭제, 다중 파일, OCR, URL 미리보기 요청, 공유, 외부 서비스, 새 회원탈퇴 API는 이번 범위 밖이다.

## 2. 모바일과 서버의 HTTP 계약

### 저장과 재전송

신규 `POST /api/v1/tasks/inbox-image`는 앱에서 직접 입력할 필드를 요구하지 않는다. 화면에서 고른 사진으로 `imageBase64`와 요청 키를 준비한다. 아래 픽셀은 테스트용으로 만든 1×1 PNG다. 같은 예에서 `note`를 빼면 이미지 단독 저장이다.

```http
POST /api/v1/tasks/inbox-image HTTP/1.1
Authorization: Bearer <A의 accessToken>
Idempotency-Key: 4b74b6fd-eed8-4def-b6da-bb8ef0be2aa1
Content-Type: application/json
Accept: application/json

{"imageBase64":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGN42GQDAAPnAaCXHCC7AAAAAElFTkSuQmCC","note":"주말에 다시 볼 자료"}
```

- 헤더 `Idempotency-Key`는 의도한 등록 한 번에 소문자 표준 UUID v4 한 개다. 여러 값, 공백, 잘못된 형식은 400이다. `Authorization`은 요청마다 확인한다. 소유자, Task ID, 공간, 제목, 날짜, 파일명, URI, MIME은 받지 않는다.
- JSON 객체에는 필수 문자열 `imageBase64`와 선택 `note`만 허용한다. `note` 생략·null·`String.isBlank()`는 `description=null`이다. 그 외 문자열은 앞뒤 공백과 줄바꿈도 그대로 보존한다. 정리 전 길이 255 초과, 짝 없는 surrogate, 중복 키, 알 수 없는 필드, 숫자 등의 암묵적 문자열 변환, 추가 JSON 값이나 query는 거절한다.
- 모바일은 사진을 붙인 뒤에도 입력 원문과 선택을 유지한다. 전송 전에 공백·줄바꿈을 포함한 `draft.length`가 255를 넘으면 “사진 메모는 255자까지 담을 수 있어요. 글을 줄이거나 사진을 빼 주세요.”라고 안내하고 요청을 보내지 않는다. 자동 자르기·trim은 하지 않는다. 사진만으로도 담을 수 있고 해제하면 기존 `buildInboxTask`의 메모·링크 규칙을 쓴다.
- 생성값은 `title="캡처한 이미지"`, `type=TODO`, `status=INBOX`, `scope=PERSONAL`, `workspace=null`, `allDay=false`, `notificationEnabled=false`다. 시작·종료·계획일·알림 시각·카테고리·목표·반복은 없다. 메모는 기존 Task 설명이므로 소유자가 검색·편집할 수 있다. 제목에 메모·파일명을 노출하지 않는다.

최초와 동일 요청 재전송은 모두 HTTP 201, `ApiResponse<TaskResponse>`다. 재전송에만 `Idempotency-Replayed: true`를 추가한다. `GoalDirectLogV1Controller`와 같은 방식으로 **현재 상태의 동일 Task**를 돌려준다. 응답 시각이나 이후 변경된 필드까지 처음 값으로 되돌리지 않는다.

```json
{
  "status": "success",
  "data": {
    "id": 73, "type": "TODO", "title": "캡처한 이미지",
    "description": "주말에 다시 볼 자료", "hasImage": true,
    "startAt": null, "endAt": null, "allDay": false, "unscheduled": true,
    "category": null, "estimatedDurationMinutes": null,
    "notificationEnabled": false, "notifyAt": null,
    "status": "INBOX", "plannedDate": null, "targetDate": null,
    "todayOrder": null, "completedAt": null, "carryOverCount": 0, "staleCarryOver": false,
    "deferReason": null, "deferReasonLabel": null,
    "ddayGoalId": null, "ddayGoalTitle": null, "ddayGoalTargetDate": null, "ddayDaysLeft": null,
    "recurrenceSeriesId": null, "occurrenceDate": null, "originalOccurrenceDate": null,
    "recurrenceException": null, "recurrence": null, "linkedGoalId": null,
    "createdAt": "2026-12-30T09:15:00", "updatedAt": null
  },
  "timestamp": "2026-12-30T09:15:00"
}
```

### 다른 기기에서 찾고 열기

1. `GET /api/v1/tasks/inbox`의 `data[]`와 `GET /api/v1/tasks/73`의 `data`에서 `id=73, hasImage=true`를 확인한다. `TaskResponse`가 쓰이는 개인 Today·Done·검색·상태 변경도 같은 규칙이다. `hasImage?: boolean`은 읽기 전용이다. true인 개인 사진 Task에만 직렬화하고 일반·공유·구버전 응답의 누락은 사진 표시 없음으로 처리한다. 기존 `TaskUpsertRequest`에 이 값을 복사하지 않는다.
2. 목록에는 아이콘과 제목·메모를 보이고 메모 없는 사진은 기존 `createdAt` 등으로 구별한다. `app/today/inbox.tsx`에서 기록함을 다시 열거나 초점을 되찾으면 `use-today-overview.ts`와 공유하는 `taskQueryKeys.inbox()`를 직접 재조회한다. `query-provider.tsx`의 30초 `staleTime` 안에도 다른 기기의 저장을 반영한다. 선택 직후에는 단말에서 미리 보고, 저장 후 사용자가 사진을 열 때 **한 건만** 내려받아 화면 크기에 맞춘다. 목록마다 미리보기 요청을 보내거나 base64, URL, 파일명, 해시, 크기, MIME을 싣지 않는다. 첫 버전은 별도 썸네일을 저장하지 않는다.
3. 새 경로 `GET /api/v1/tasks/{id}/image`는 같은 Bearer 인증을 거쳐 200 JSON을 반환한다. `taskId`와 현재 계정·화면이 여전히 일치하고 `mediaType`이 `image/png` 또는 `image/jpeg`일 때만 메모리에서 렌더링한다. 문자열은 서버에서 다시 인코딩한 픽셀이다. 다음은 가능한 형식 예시다. 입력과 출력의 바이트 동일성을 약속하지 않는다.

```http
GET /api/v1/tasks/73/image HTTP/1.1
Authorization: Bearer <A의 다른 세션 accessToken>
Accept: application/json
```

```json
{
  "status": "success",
  "data": {
    "taskId": 73,
    "mediaType": "image/png",
    "imageBase64": "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGN42GQDAAPnAaCXHCC7AAAAAElFTkSuQmCC"
  },
  "timestamp": "2026-12-30T09:18:00"
}
```

4. `PATCH /api/v1/tasks/73/today?date=2026-12-30` → `PATCH /api/v1/tasks/73/done`는 기존처럼 body 없이 보낸다. 각 200 응답의 `data.id=73`과 `hasImage=true`가 유지된다. 이동 후 기록함에서는 빠지므로 `/today?date=...`, 완료한 날의 `/done?date=...` 또는 단건을 다시 읽는다. `DELETE /api/v1/tasks/73` 성공은 200, `data=null`이다. 이후 이미지 GET은 404다.

### 실패 응답과 단말 처리

신규 경로도 `common/api/ApiResponse.failure` 형식을 따른다. 예시는 다른 사람의 ID로 조회한 경우와 크기 초과다.

```json
{"status":"fail","data":null,"error":{"code":20001,"message":"일정을 찾을 수 없습니다."},"timestamp":"2026-12-30T09:20:00"}
```

```json
{"status":"fail","data":null,"error":{"code":20005,"message":"이미지 용량이나 해상도를 줄여 주세요."},"timestamp":"2026-12-30T09:21:00"}
```

| HTTP / code | 조건 | 모바일 처리 |
|---|---|---|
| 400 / 10001 | 잘못된 키, JSON, note, base64, 손상·절단된 PNG/JPEG, 잘못된 경로 값 형식 | 입력을 유지하고 수정한다. 유효한 재시도와 구분한다. |
| 401 / 11002 또는 기존 11010 | 무인증·만료·삭제된 사용자·유효하지 않은 주체·유형 누락/불일치 또는 만료·병합 게스트 | 같은 사용자임을 보장할 때만 인증 갱신 후 같은 키로 재시도한다. |
| 403 / 11003 | 유효한 게스트의 이미지 POST·GET | 등록 계정 로그인을 안내한다. 로그인 직후 자동 업로드하지 않는다. |
| 404 / 20001 | 없는 양의 ID, 타인 소유, 공유 Task, 사진 없음, 삭제됨, 유효하지 않은 소유 관계 | 동일 응답을 사용한다. 로컬 표시를 지우고 목록을 갱신한다. 삭제된 키의 재전송도 404다. |
| 409 / 10004 | 같은 계정과 키에 다른 유효 사진 또는 메모 | 새 키 자동 발급을 중단한다. 기존 저장 결과를 확인하고 별도 신규 저장 의사를 받는다. |
| 413 / **20005** | 요청·원본·해상도·정제 결과 상한 초과 | 축소·재선택을 안내한다. |
| 415 / **20006** | JSON 이외 요청, 지원하지 않는 전송 인코딩·이미지 형식·애니메이션 | “PNG 또는 JPEG 이미지 한 장을 선택해 주세요.” |
| 503 / **20007** | 이미지 처리 용량 포화, DB 잠금 대기 초과 등 일시적 충돌 | “잠시 후 다시 시도해 주세요.” 같은 키와 원문으로 제한 재시도한다. |
| 500 / 99999, 연결 중단 또는 응답 해석 실패 | 결과 미확정 | 저장 실패를 단정하지 않는다. 같은 요청으로 확인하거나 목록을 새로 읽는다. |

굵은 세 코드는 `ErrorCode`에 추가한다. 입력·코덱·용량 오류를 국소적으로 매핑하고 원본 예외·필드값·DB 정보를 반환하지 않는다. 프록시가 MVC 진입 전에 본문을 거절하면 envelope가 없을 수도 있어 HTTP 상태도 처리한다. 사진 GET만 실패했을 때는 같은 GET을 다시 시도한다. POST를 새로 보내지 않는다.

## 3. 소유권과 개인정보 경계

### 같은 ID로 승격해도 진행 중인 게스트 요청의 권한은 그대로다

`TaskV1Controller`에서 게스트로 `CurrentUserService.requireUser(jwt)`를 마친 직후 멈춘 요청을 생각한다. `AuthService.promoteGuest`가 같은 ID를 등록 계정으로 바꾸고 새 토큰으로 사진 저장까지 커밋하면 `TaskRepositoryImpl.findByStatus`의 소유자·PERSONAL·INBOX 조건은 모두 맞는다. 현재 계정만 다시 보면 등록 사용자로 오인하고, 조회 직전 한 번 더 비교해도 그 다음에 승격할 수 있다. `hasImage`만 지우면 `TaskResponse.description`과 검색 강조문이 남는다. **게스트 권한으로는 사진 Task 행 전체를 읽거나 변경할 수 없어야 한다.**

1. 아래 개인 Task 진입점은 공통 서비스 `PersonalTaskAccess.withOwner(jwt, action)`에서 인증 후 기존 서비스를 호출한다. 예를 들어 목록은 `withOwner(jwt, taskService::getInboxTasksForOwner)`로 실행한다. 서명을 검증한 JWT의 `sub`와 `accountType`을 불변 값으로 잡고 `requireUser` 결과와 대조한다. 기존 `requireUser`는 유형이 없으면 비교를 건너뛴다. 이 경계와 사진 전용 경로에서는 유형 누락·미상·불일치 시 401/11002로 재인증을 요구한다. 현재 `JwtTokenService`는 두 유형을 모두 명시한다. 정상 등록 토큰은 기존 서비스 트랜잭션을 그대로 쓴다.
2. **게스트만** 최초 확인이 끝난 뒤 쓰기 가능한 `TransactionTemplate` 안에서 첫 DB 작업으로 `UserRepository.findWithLockById(sub)`를 호출한다. `GuestAccountCleanupService`처럼 `EntityManager.refresh(user, PESSIMISTIC_WRITE)`로 1차 캐시까지 갱신하고 동일 ID·GUEST·미병합·만료 전을 다시 확인한다. 승격이면 401/11002, 병합·만료·사라진 게스트는 기존 401/11010으로 종료한다. 잠금 실패도 작업을 실행하지 않는다. 회원 분기로 재진입하거나 병합 대상 ID를 따라가지 않는다.
3. 잠근 사용자로만 `action`을 실행하고 조회·집계·쓰기·반환 DTO 구성이 끝나 커밋할 때까지 잠금을 유지한다. 기존 `REQUIRED`가 참여하며 별도 트랜잭션·지연 조회·비동기 후속 조회를 두지 않는다. 실패는 롤백하고 커밋 후에만 HTTP 응답을 쓴다. 같은 `APP_USER` 행을 잠그는 승격·병합과 순서가 정해진다. 게스트가 먼저면 일반 Task 결과가 확정된 뒤에야 승격과 사진 생성이 가능하다. 승격이 먼저면 게스트는 Task 접근 전에 거절된다. 게스트가 사진을 소유하거나 이관받는 경로는 없다.

| 적용 위치 | 잠금 안에서 마칠 게스트 작업 |
|---|---|
| `TaskV1Controller`의 모든 개인 Task 호출 | `TaskService.getInboxTasksForOwner`·`searchTasksForOwner`·`getTaskForOwner` 및 기간·미정·Today·지연·Done·추천·분류·알림 후보 조회. `findByOwnerId` 후 검색 매칭·강조·커서와 집계, 중첩 DTO까지 포함한다. |
| 같은 컨트롤러의 생성·수정·삭제와 연결 | `TaskTxService.findTaskForOwner`를 쓰는 편집·이동·완료·복구·삭제뿐 아니라 `reorderTodayTxForOwner`의 전체 집합과 이웃 갱신, 반복 규칙, D-Day 연결, `TaskGoalPlanOccurrenceReadService.getForOwner`의 존재 확인까지 포함한다. |
| 다른 진입점 | `DdayGoalV1Controller`의 연결 Task 조회·생성·목표 삭제 시 연결 해제, `GoalTaskV1Controller`의 생성·연결·해제, `TaskTemplateV1Controller.createTask`, `DailyPlanV1Controller`의 집중 Task ID·검증·요약, `TaskChecklistItemV1Controller`의 읽기·쓰기도 같은 경계를 거친다. |

기존 소유자·개인 범위 검사는 유지한다. 체크리스트의 `requireReadableTask`·`requireEditableTask`에서 개인 조회 실패 뒤 `findById`로 읽은 행은 기존 WORKSPACE·멤버 권한을 만족하는 일반 공유 Task만 허용한다. 게스트별로 일반 요청도 직렬화되고 검색이 길면 승격이 기다리는 비용이 있다. 대신 `personalScope` 한 군데의 사진 제외 조건이 놓치는 Spring Data 조회, 집계 및 변경을 같은 원칙으로 보호한다. 사용자 → 기존 회차 → Task 잠금 순서를 지키고 HTTP 전송이나 이미지 변환 동안 잠그지 않는다.

### 사진 읽기와 파생 경로

- `SecurityConfig.apiSecurityFilterChain`의 인증 범위인 `/api/v1/tasks` 아래에 `TaskImageV1Controller`를 둔다. 위 JWT와 현재 계정이 모두 `REGISTERED`일 때만 POST·재전송·GET을 허용한다. 유효 게스트는 403이다. 승격 뒤 새로 보낸 이전 게스트 토큰은 401이다. 회원 가입 뒤 발급된 등록 토큰을 사용한다.
- 읽기 전용 트랜잭션에서 **한 번의 소유자 조회**로 바이트를 가져온다. `TASK_IMAGE i JOIN TASK t ON t.ID=i.TASK_ID JOIN TASK_IMAGE_RECEIPT r ON r.TASK_ID=t.ID JOIN APP_USER u ON u.ID=r.OWNER_USER_ID`에서 `t.ID=:taskId AND t.OWNER_USER_ID=:uid AND u.ID=:uid AND u.ACCOUNT_TYPE='REGISTERED' AND u.MERGED_INTO_USER_ID IS NULL AND t.SCOPE='PERSONAL' AND t.WORKSPACE_ID IS NULL AND t.HAS_IMAGE=TRUE`를 모두 만족해야 한다. `:uid`는 인증 결과에서만 얻는다. `taskId, mediaType, content`만 투영한다. 인증된 등록 사용자의 조회에서 조건에 맞는 행이 없으면 404다. 이미지 행을 먼저 가져와 자바에서 걸러내지 않는다. 재전송도 동일한 소유 경계를 적용한다.
- 사진 행은 등록 본인·PERSONAL·workspace 없음 조건에서만 일반 조회·수정에 포함한다. `TaskRepository.findByIdAndOwnerId`·`findByOwnerId`·`findForGoalLinkUpdate`와 `TaskRepositoryImpl.personalScope`, `DailyPlanService.getSummaryForOwner`의 `findAllById` 결과에서 범위 밖 행은 집계·수정 전에 제외한다. 공유 쿼리에서는 사진 행을 제외한다. `TaskResponse.from`은 허용된 개인 사진에만 `hasImage=true`를 쓴다. 공간 OWNER·멤버·관리자나 ID만으로 접근할 수 없다. `AuthService.reassignTasks`는 사진 없는 게스트 데이터만 이관한다. 개인 사진의 소유자 변경·공유 전환은 지원하지 않는다.
- `IdempotencyFilter`는 컨트롤러보다 먼저 `USER:<sub>`로 기존 POST 응답을 재생할 수 있다. 사진 POST는 계속 제외한다. 위 개인 Task 관련 POST는 검증된 JWT의 사용자 범위에서만 기록을 찾는다. IP로 대체하지 않는다. 적중한 기록을 재생하거나 409를 쓰기 **전에** 같은 인증 경계로 현재 주체를 확인한다. 게스트이면 잠금 안에서 판정하며 체크리스트는 대상 Task 접근도 다시 확인한다. 일반 생성의 기존 키와 정상 재전송은 보존한다.
- `SecurityConfig`의 구 `/api/tasks/**`·`/api/ddays/**` 차단을 유지한다. 오늘로 옮긴 사진도 공개 ICS의 `TaskRepository.findCalendarFeedTasks`·`findWorkspaceCalendarFeedTasks`에서 제외해 `CalendarFeedService.appendEvent`로 보내지 않는다. 소유자 없는 `DailyScheduleMailSectionReader`가 쓰는 `TaskMailRow.from(List)`에서도 행째 제외한다.
- 목표에 연결하고 완료하면 `GoalJourneyService.fromTask`가 설명을 note에 복사하고 `GoalJourneySummaryService.summarize`가 이를 외부 제공자에게 보낼 수 있다. 공통 `findGoalJourneyCompletions`에서 `hasImage=false`로 한정한다. 사진 Task의 개인 목표 연결과 완료는 남지만 여정 집계·요약에는 들어가지 않는다. 일반 Task는 유지한다.
- 알림은 생성 시 끈다. 나중에 직접 켜면 인증한 본인의 알림 후보와 기기 로컬 제목 표시만 허용한다. 승격 전 등록한 기기 토큰으로도 제목·ID가 나갈 수 있어 `PushNotificationDispatchService.dispatchForOwner`에서 사진 후보를 발송·이력 작성 전에 제외하고 해당 후보의 `suppressLocalNotification`은 false로 둔다. 사진·메모·표시 값·주소·키를 외부로 보내지 않는다.
- `application.yml`에는 payload 로깅과 빈 마스킹 목록이 있다. `ApiRequestLoggingFilter`의 설정과 무관한 보호 경로에 `/api/v1/tasks`, 개인 Task와 집중 ID를 담는 `/api/v1/dday-goals`·`/api/v1/daily-plans`, 토큰을 주고받는 `/api/v1/auth` 및 그 하위 경로를 넣는다. 목표·실천 경로는 기존 보호를 유지한다. context path를 제거하고 MVC와 같은 경로로 판정하며 인코딩된 경로 등 판정이 모호하면 본문을 숨긴다. 요청·응답에 캐싱 wrapper를 만들지 않고 query와 본문을 제외한다. Authorization·쿠키·`Idempotency-Key`를 항상 가린다. 이미지 값·메모·본문 해시·토큰·파서 예외 원문을 로그나 추적 속성에 싣지 않는다. `ApiExceptionHandler.handleException`이 원본 예외를 기록하므로 이 경로의 오류는 먼저 안전한 코드로 변환한다. 공유·공개 API에 이미지를 추가하지 않는다. 인증은 HTTPS로 설정된 Dooit 서버에만 전송하고 응답의 외부 주소를 따라가지 않는다. SQL bind 로그도 끈 상태에서 검증한다.
- `ApiNoStoreCacheControlFilter`는 context path를 뺀 경로로 매칭하고 현재 finally에 있는 헤더 설정을 앞당긴다. 큰 응답은 그 전에 커밋될 수 있어 새 경로와 개인 Task 응답에 **본문 쓰기 전** 기존 `Cache-Control: no-store, no-cache, max-age=0, must-revalidate`를 적용한다. 오류도 보호하며 ETag, 공개 URL, 정적 파일, 서버 응답 캐시를 만들지 않는다. `IdempotencyFilter`의 일반 응답 기록에 이미지 POST를 등록하지 않는다.
- `AuthService.logout`과 `docs/api/AUTH_CONTRACT.md`의 로그아웃은 refresh session을 폐기한다. 이미 발급된 정상 access JWT는 만료까지 유효할 수 있고 이미 내려간 바이트는 회수할 수 없다. 즉각적인 JWT 폐기를 전제로 하지 않는다. 로그아웃은 서버의 Task·사진을 지우지 않는다. 본인 refreshToken을 지정하면 해당 세션만, 생략하면 그 계정의 활성 refresh session 전체를 폐기한다. 삭제가 완료된 계정은 새 인증 조회에서 차단한다.
- 모바일은 선택기 실행 전부터 `(계정 ID, 로그인 세대, Task ID 또는 업로드 키)`에 상태를 묶는다. 로그아웃·전환·같은 ID 승격도 먼저 세대를 바꾸고 진행 요청을 취소한다. `api-client.ts`의 `refreshPromise`를 세대 간 공유하지 않는다. 선택 반환, 선제 갱신 전후, 첫 전송·401·타임아웃 재전송 직전, `auth-token-store.ts`의 자격 정보 반영·삭제 직전과 화면·캐시 반영 때 다시 대조한다. 비동기 저장·삭제도 순서대로 처리해 A의 늦은 갱신·401이 B의 자격 정보를 바꾸거나 B로 재전송되지 않게 한다. 전환 시 뷰·메모리·조회 캐시·보류 요청·앱 임시본을 지운다. 사진은 영구 저장소·오류 보고·디스크 캐시에 넣지 않고 닫을 때 해제한다. 기기 원본은 유지한다.

## 4. 입력 및 이미지 처리

`dooit-mobile/src/services/api/api-client.ts`는 JSON으로 쓰고 `response.text()`에서 envelope를 읽는다. 이 범위에서는 JSON 전송 한 경로로 인증 갱신·오류 처리를 유지한다. 4 MiB에 약 5.33 MiB의 base64와 복사 비용이 생긴다. multipart와 바이너리 GET은 전송량이 작지만 기존 JSON 경로를 따로 확장해야 한다. 다음 제한에서 단말 메모리·시간 초과가 반복되면 먼저 바이너리 전송과 별도 작은 미리보기를 검토한다.

| 상한 | 적용 순서 |
|---|---|
| UTF-8 요청 5,600,000바이트 | 인증 후 본문을 바인딩하기 전에 Content-Type과 Content-Encoding(없음 또는 identity)을 확인한다. Content-Length 초과는 즉시 413, 없거나 작게 신고해도 실제 스트림은 상한+1까지만 읽는다. 자동 압축 해제나 무제한 `@RequestBody String`을 피한다. |
| base64 5,592,408자, 해제한 파일 1~4,194,304바이트 | 전용 파서로 얕은 객체 한 개와 두 문자열만 허용한다. 표준 base64의 패딩·문자·길이를 확인한다. 공백, data URI, URL-safe 변형, 빈 값은 400이다. 디코딩 후 실제 길이를 다시 잰다. |
| 가로·세로 각각 1~4,096, 곱 6,000,000픽셀 이하 | 파일명과 확장자에 의존하지 않는다. 시그니처와 실제 PNG/JPEG reader를 일치시키고 헤더 크기를 `long` 곱으로 검사한 뒤에만 래스터를 할당한다. 긴 캡처는 단말에서 비율을 유지해 줄이고 다시 선택할 수 있다. |
| 정제 후에도 4,194,304바이트 | 새 픽셀 버퍼에서 같은 종류의 표준 PNG 또는 JPEG를 다시 만든다. 출력도 제한된 메모리에만 쓰고 초과 시 413으로 끝낸다. 재인코딩된 JPEG는 원본 화질과 다를 수 있다. |

모바일은 선택기의 MIME·크기·quality만 믿지 않고 방향 보정·축소 후 **실제 전송할 파일**의 형식·바이트·가로·세로·픽셀 수를 확인한다. 4032×3024는 면적, 1080×5000은 한 변이 초과된다. 비율을 유지해 줄이거나 재선택을 안내한다. 재시도에는 확인한 최종 바이트를 그대로 쓰고 성공·해제·폐기 때 앱 임시본만 정리한다.

`TaskImageCodec`은 트랜잭션과 분리한다. Java 25의 메모리 기반 ImageIO 스트림과 PNG·JPEG reader/writer만 사용한다. 일반 `ImageIO.read`가 값을 반환하는지만 검사하면 손상된 입력을 놓칠 수 있다.

1. 바이트 범위 안에서 컨테이너 구조와 끝을 확인한다. PNG의 IHDR·청크 길이·CRC·IDAT·IEND, JPEG의 SOI·세그먼트 경계·SOF·스캔·EOI를 확인한다. 절단·뒤에 붙인 별도 데이터·손상·경고·실제 디코딩 실패는 400이다. APNG(acTL 등), 여러 프레임, SVG·GIF·HEIC·WebP는 415다. 허용하는 단일 정지 이미지에서만 픽셀을 끝까지 읽고 헤더와 디코딩 결과 크기도 대조한다.
2. 디코더가 압축 메타데이터를 확장하지 않게 PNG의 텍스트·iCCP·eXIf 등 불필요한 부가 정보와 JPEG EXIF·XMP·ICC·주석 등을 먼저 제거하거나 안전하게 건너뛴다. 팔레트·투명도처럼 픽셀에 필요한 정보는 유지한다. 지원할 수 없는 색 형식은 415다. 단말은 회전을 픽셀에 적용한 표준 RGB(A) 캡처를 보낸다. EXIF 회전 정보에 의존하면 방향이 보존되지 않는다.
3. 새 RGB 버퍼(투명 PNG는 ARGB)에 픽셀만 옮기고 입력 메타데이터 없이 기록한다. 원본·위치·기기명·촬영 시각·숨은 미리보기·텍스트 청크를 저장하지 않는다. 화면에 보이는 글자와 얼굴은 남으므로 단말에서 선택한 내용을 확인할 수 있어야 한다. 디스크 임시파일을 만들지 않고 스트림·코덱·작업 메모리를 성공·실패 모두 해제한다.
4. 가상 스레드가 켜진 서버에서 무제한 병렬 디코딩을 피한다. 인스턴스별 동시 이미지 본문 처리 상한은 우선 2건으로 둔다. 인증 후 큰 POST 본문 읽기 전 또는 GET 바이트 조회 전에 여유가 없으면 503으로 종료한다. 응답 직렬화·실패까지 포함해 반드시 슬롯을 반환한다. 값은 운영 실측 전 초기안이다. 단건 상한으로 누적 저장량까지 제한되지는 않는다.

## 5. 원자성, 중복 방지와 삭제

`common/idempotency/IdempotencyFilter`는 지정된 경로에서 본문을 캐시하고 JVM 잠금 안에서 체인을 실행한 뒤 2xx 응답을 별도로 저장한다. Task 커밋과 기록 사이의 실패, 두 인스턴스, 삭제 뒤 예전 응답 재생에 안전하지 않다. `GoalDirectLogService.create`의 DB 잠금·본문 비교·현재 상태 재조회 패턴을 따른다.

### 저장 순서

1. 단말은 첫 저장 직전에 `Crypto.randomUUID()`로 키를 한 번 생성하고 선택한 파일 바이트와 메모를 고정한다. `apiClient.post('/api/v1/tasks/inbox-image', {imageBase64, note}, {idempotencyKey: key, signal})`로 명시한다. 현재 자동 발급 정규식에 이 경로는 없다. `api-client.ts`의 10초 타임아웃 후 한 번의 재시도와 401 후 재호출에도 같은 옵션·동일 사용자 조건을 유지한다. 중복 탭도 같은 키다. 앱 재시작으로 키·본문을 잃었으면 새 키로 자동 전송하지 않고 새로고침 후 새 작업을 명시하게 한다.
2. 서버는 인증·입력 검증·정제를 마친다. 키 문자열(ASCII)의 SHA-256 소문자 hex를 `KEY_HASH`로 쓴다. `REQUEST_HASH`는 원본 파일과 정규화한 메모의 경계를 보존하는 SHA-256 소문자 hex다. 입력 순서는 버전 바이트 01, 4바이트 big-endian 파일 길이, 원본 파일 바이트, 4바이트 big-endian UTF-8 메모 길이(null은 -1), 메모 바이트다. JSON 필드 순서·토큰·재인코딩 결과·이후 수정된 설명은 비교에 쓰지 않는다.
3. 별도 Spring 빈 `TaskImageService.create`의 한 쓰기 트랜잭션에서 **첫 DB 읽기**로 `UserRepository.findWithLockById`의 PESSIMISTIC_WRITE를 취한다. 앞 단계의 `requireUser`와 코덱은 이 쓰기 트랜잭션 밖이다. 기존 영속성 컨텍스트에 사용자가 있으면 잠금 상태에서 refresh하고 등록·미병합·동일 주체를 재확인한다. 그 다음에만 `(OWNER_USER_ID, KEY_HASH)`로 영수증을 찾는다. 사용자당 짧은 저장 구간만 직렬화한다.
4. 기존 영수증이 있으면 `TASK_ID=null`은 삭제 상태로 404다. 살아 있는 경우 3절의 소유 조건으로 Task와 원래 요청 해시만 읽는다. 관계가 없으면 실패로 닫고 재생성하지 않는다. 해시가 다르면 `IdempotencyKeyReusedException`, 같으면 현재 `TaskResponse`를 재조회한다. 사진 자체는 다시 쓰지 않는다.
5. 없으면 `TaskCreationService`에 사진용 내부 생성 진입점을 두고 기존 생성 로직에서 저장 전에만 `HAS_IMAGE=true`를 설정한다. 일반 생성·수정 DTO는 이 값을 받지 않는다. 같은 트랜잭션으로 Task → 정제된 `TASK_IMAGE` → `TASK_IMAGE_RECEIPT`를 쓰고 flush한다. 제약·저장·커밋 실패는 전체 rollback한다. 예외를 삼키거나 중간 커밋·파일 쓰기를 두지 않는다. 커밋 뒤에만 201을 전송한다.
6. DB 유일 제약이 마지막 중복 방지선이다. 동일 소유자·키의 유일성 경합은 실패한 트랜잭션을 완전히 롤백한 뒤 새 트랜잭션에서 한 번 재조회한다. 승자 확인 시 4번, 확인 불가·잠금 시간 초과 시 503이다. 기타 무결성 오류를 재전송 성공으로 처리하지 않는다. 동일 내용이라도 **다른 키**는 새 기록이다. 다른 소유자의 같은 키는 서로 독립적이다.

### 삭제와 경합

| 발생 순서 | 남아야 할 상태 |
|---|---|
| 잘못된 파일 또는 저장 중 오류, 연결 단절 | 커밋 전 중단되어 롤백하면 세 행 모두 0개다. 연결 단절만으로 DB 결과를 판단하지 않는다. 커밋된 경우 같은 키의 재호출로 기존 1건을 찾는다. |
| 두 전송이 겹치거나 커밋 후 응답 유실 | 성공한 의도당 Task·이미지·영수증 각 1개다. 같은 키 재전송은 이동·수정·완료한 상태 그대로다. |
| 오늘로 옮기거나 완료한 뒤 일반 Task 삭제 | `TaskTxService.deleteTxForOwner`의 목표·체크리스트 등 기존 검증을 통과한 단건 물리 삭제가 기준이다. DB가 이미지·요청 해시를 함께 삭제하고 영수증의 Task 참조를 null로 바꾼다. 삭제 실패 시 세 행이 모두 유지된다. 반복 skip 경로로 보내지 않는다. |
| 삭제와 GET·재전송이 겹침 | 먼저 읽은 응답은 도착할 수 있다. 삭제 커밋 후 시작한 조회와 같은 키의 재전송은 404이며 새 행을 만들지 않는다. 단말도 삭제된 ID의 늦은 응답을 버린다. |
| 등록 계정 제거 | 현재 `AuthController`에 등록 계정 탈퇴 API가 없다. `GuestAccountCleanupService`는 만료 게스트 전용이다. 격리 DB에서 사용자 잠금 → 기존 참조와 소유 Task 정리·flush → `APP_USER` 삭제 순으로 재현한다. Task 소유자·작성자 FK가 남으면 삭제가 차단된다. 성공하면 삭제 영수증까지 사라지고 이전 JWT로 접근할 수 없다. 향후 실제 계정 제거 경로도 이 순서를 지켜야 한다. |

지운 Task에 대해서는 사용자 ID와 무작위 요청 키 해시만 계정이 사라질 때까지 보존한다. 삭제 후 같은 키로 사진을 복원할 수 없게 하는 최소 기록이다. 파일·메모·본문 해시·Task ID·응답 사본은 남기지 않는다. 백업 파기와 물리 매체 덮어쓰기는 이 트랜잭션의 보장 범위 밖이다.

## 6. 미적용 DDL과 호환성

다음은 MySQL 8.4 InnoDB용 **초안**이다. 기존 `TASK`에 목록용 표시 한 칸을 두고 사진 데이터와 재요청 식별자를 별도 수명으로 관리한다.

```sql
ALTER TABLE TASK ADD COLUMN HAS_IMAGE BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE TASK_IMAGE (
    TASK_ID BIGINT NOT NULL,
    MEDIA_TYPE VARCHAR(10) NOT NULL,
    CONTENT MEDIUMBLOB NOT NULL,
    REQUEST_HASH VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (TASK_ID),
    CONSTRAINT FK_TASK_IMAGE_TASK FOREIGN KEY (TASK_ID)
        REFERENCES TASK(ID) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE TASK_IMAGE_RECEIPT (
    ID BIGINT NOT NULL AUTO_INCREMENT,
    OWNER_USER_ID BIGINT NOT NULL,
    KEY_HASH VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    TASK_ID BIGINT NULL,
    PRIMARY KEY (ID),
    CONSTRAINT UK_TASK_IMAGE_OWNER_KEY UNIQUE (OWNER_USER_ID, KEY_HASH),
    CONSTRAINT UK_TASK_IMAGE_RECEIPT_TASK UNIQUE (TASK_ID),
    CONSTRAINT FK_TASK_IMAGE_RECEIPT_OWNER FOREIGN KEY (OWNER_USER_ID)
        REFERENCES APP_USER(ID) ON DELETE CASCADE,
    CONSTRAINT FK_TASK_IMAGE_RECEIPT_TASK FOREIGN KEY (TASK_ID)
        REFERENCES TASK(ID) ON DELETE SET NULL
) ENGINE=InnoDB;
```

- `TASK_IMAGE.TASK_ID`로 한 장만 허용한다. 영수증에서 Task 참조를 지워도 같은 소유자의 키는 하나다. 두 테이블을 합쳐 단순 CASCADE하면 삭제 후 재전송이 새 Task를 만든다. SET NULL만 쓰면 바이트가 남는다. 두 FK 동작을 분리하면 별도 삭제 작업이나 예약 청소 없이 두 경우를 함께 처리할 수 있다.
- `HAS_IMAGE`는 검색·목록·상태 응답과 공개 피드 제외를 위한 값이다. 사진 생성 트랜잭션에서만 true를 설정한다. 일반 수정이 덮어쓰지 않도록 엔티티에 `updatable=false`를 둔다. 없는 이미지를 true로 응답하거나 역으로 누락하는 상태는 FK만으로 모두 막지 못한다. 검증 시 `HAS_IMAGE=true`인 개인 Task 집합과 사진 ID 집합, 살아 있는 영수증 ID 집합의 일치와 소유자·범위를 대조한다. 불일치 시 권한 검사를 우회하지 않고 공개를 중단한다.
- JPA는 `Task → 이미지` 탐색 없이 자식에서만 Task를 참조한다. `TaskImage`는 공유 PK(`@MapsId`), `TaskImageReceipt`는 소유자와 nullable Task FK를 둔다. `TaskChecklistItem`의 `@OnDelete`처럼 생성 DDL에도 CASCADE·SET NULL과 유일성을 대응한다. `@Lob byte[]`와 크기 지정의 실제 H2·MySQL 매핑을 확인한다. H2에 MySQL 전용 collation·타입을 강제하지 않는다. 일반 목록에서 이미지 엔티티·내용 열을 조회하지 않는다.
- 구현 시 `src/main/resources/schema.sql`에 같은 정의를 반영하고 `docs/db/migrations/20261230_add_task_image.sql`, `docs/db/MIGRATION_HISTORY.md`에 기존 DB용 미적용 초안임을 기록한다. `application-test.yml`은 H2 create-drop 및 SQL 초기화 꺼짐, `application-prod.yml`은 validate다. `SchemaHealthIndicator`의 현재 목록에는 신규 열·테이블이 없다. 기존 health 응답만으로 적용을 판단하지 않는다.
- 이후 별도 승인을 받은 환경에서 백업·복구 확인 → 격리 MySQL에서 기존 및 빈 schema 양쪽 검증 → 수동 DDL과 정보 스키마의 길이·기본값·유일 키·FK 동작 검증 → 서버 validate, 응답·로깅·용량 점검 → 모바일 기능 활성화 순이다. 요청 한도, 앱 힙·동시성, 프록시·DB 패킷, 백업 크기와 보관 정책을 함께 확인한다. 이 설계로 DB 작업이나 배포를 실행하지 않는다.
- 구 앱은 새 필드를 무시하고 제목·메모를 일반 Task로 읽고 편집할 수 있다. 기존 DELETE도 사진까지 지운다. 구 서버에는 새 클라이언트의 업로드를 열지 않는다. 지원 여부가 불분명하거나 endpoint가 없으면 초안을 유지하고 일반 POST로 자동 대체하지 않는다. 롤백은 먼저 업로드 UI를 끄고 DB 데이터와 새 보호 코드를 유지한다. 사진이 생긴 뒤 공개 피드·메일·로그 차단이 없는 구 서버로 단순 복귀하면 제목 등이 노출될 수 있다. 보호 경로를 유지할 수 없으면 해당 출력을 막은 뒤 복구한다. 데이터 테이블을 내리지 않는다.

## 7. 구현과 검증 인계

독립 검토자는 JSON의 원래 AC·소스·readiness에서 시작한다. 구현자는 `task`의 이미지 전용 controller·입출력·codec·service·entity·repository와 `Task`, `TaskCreationService`, `TaskResponse`, 3절의 인증 경계·개인 Task 호출부·파생 경로, 공통 오류·로그·캐시, schema와 테스트를 중심으로 변경한다. 기존 생성자 호출과 Lombok builder, OpenAPI 예시도 맞춘다. 기존 미커밋 목표 회차·Workspace 노트 변경은 보존한다. 별도 저장소 추상 계층이나 외부 의존성은 필요 없다.

다음은 **후속 실행 계획**이다. 정적 설계 판단과 제품 시험 결과를 구분한다. 테스트는 `TaskOwnershipV1IntegrationTest`처럼 test profile, `spring.batch.job.enabled=false`, MockMvc와 MailService 대역을 쓰고 실제 사용자 자료나 네트워크 없이 생성한 입력만 사용한다.

| 기준 | 준비 입력과 동작 | 관측해야 할 결과 |
|---|---|---|
| B1 | 격리된 A 계정을 만들고 `/api/v1/auth/login`을 두 번 호출해 독립 refresh session A1·A2를 확보한다. A1에서 위 PNG 단독, 별도 키로 JPEG와 날짜가 포함된 메모, 기존 방식의 링크 Task를 만든다. A2에서 새로 조회하고 Today 이동·완료·편집·복귀를 수행한다. | 세션의 독립성은 서로 다른 refresh session으로 확인한다. JWT 문자열 차이만으로 판정하지 않는다. A1·A2의 ID, 이미지 표시, GET 결과 픽셀·형식, 이동 뒤 목록과 상태, 기존 메모·링크 본문·일반 제목 검증을 비교한다. |
| B2 | B·무인증·게스트·승격 전 토큰, A가 만든 공유 Task와 같은 공간 멤버, 숫자 추측, 사진 없는 Task, legacy·workspace·공개 피드 경로로 접근한다. A1 refreshToken을 지정한 로그아웃 후 A1 갱신 실패와 A2의 정상 조회, 삭제 계정 JWT도 대조한다. | 401·403·404와 null data, 타인 목록에 표시·바이트 없음, A 원본 불변을 확인한다. 캘린더·메일 제외, no-store와 마스킹 목록이 빈 payload 로깅 환경에서도 키·토큰·메모·이미지·검색어가 로그에 없음을 확인한다. 큰 응답과 오류, context path 포함이다. |
| B3 | 합성 PNG/JPEG, EXIF·텍스트 표식, 잘못된 JSON·base64·시그니처·CRC·잘린 JPEG·애니메이션·HTML, 메모 255/256, 한 변 4096/4097, 3000×2000/3000×2001, 파일 4 MiB와 +1, 요청 상한 및 +1, 길이 없는 스트림, 출력 초과·슬롯 포화를 시험한다. | 유효 경계 파일은 구조를 보존한 합성 픽셀·청크로 준비한다. 입력 크기·픽셀 상한에 걸리면 대형 픽셀 할당 전에 거절한다. 정제 바이트를 다시 디코딩해 크기·색(손실 허용)·메타데이터 부재, 400/413/415/503 및 쓰기 0건을 확인한다. 목록 1건과 다건의 SQL·JSON에서 이미지 SELECT·N+1·base64가 없어야 한다. |
| B4 | Task 저장 직후와 이미지 flush 후 영수증 저장 실패를 각각 주입한다. 별도 커밋을 관측하는 트랜잭션에서 응답 폐기 후 재전송, 같은 키의 동시 요청 두 건, 다른 메모·파일, 다른 키·계정, 이동 뒤 재전송, 삭제 실패·성공과 계정 제거를 시험한다. | 다른 트랜잭션에서 세 테이블 행 수 0/1, 201과 replay 헤더·현재 상태, 409와 원본 보존, 삭제 후 404·null 참조·재생성 없음, 사용자 삭제 후 영수증 0개를 확인한다. 같은 계정에서 여러 건 삭제도 포함한다. 테스트 자체의 rollback으로 실패를 가리지 않는다. |
| B5 | `TaskV1Controller`·`TaskResponse`·모바일 `task-api.ts`와 JSON 예시, OpenAPI·오류 숫자, 미적용 migration과 baseline을 비교한다. 기존 `TaskOwnershipV1IntegrationTest`, `TaskV1ControllerTest`, OpenAPI·로깅·캘린더·메일·일반 idempotency 회귀와 신규 단위·통합 테스트를 실행한다. | 바뀐 로그 정책에 맞게 기존 `ApiRequestLoggingFilterTest`의 Task 본문 노출 기대를 보호 검증으로 바꾸고, 일반 마스킹·UTF-8 검사는 민감하지 않은 테스트 경로에서 보존한다. Java 25에서 집중 검사 후 전체 결과와 미실행 범위를 기록한다. |

### B2 승격 순서를 고정하는 통합 시험

1. `TaskImageGuestPromotionIntegrationTest`에서 격리 H2·실제 JWT·MockMvc를 쓴다. 테스트 전체를 트랜잭션으로 감싸지 않는다. `/api/v1/auth/guest`로 발급한 G가 일반 Task를 생성·조회·수정할 수 있고 사진 POST·GET은 403인지 확인한다.
2. 두 스레드와 시간 제한 있는 `CountDownLatch` 두 개를 쓴다. 첫 스레드의 G 기록함 GET만 실제 `requireUser` 프록시가 반환된 직후, 사용자 잠금 전에 테스트용 호출 래퍼로 멈춘다. 두 번째 스레드는 확인 완료 신호를 받고 G로 `/api/v1/auth/register`를 호출한다. 같은 ID의 새 등록 토큰 R로 고유 메모와 합성 PNG를 POST한다. 각각 201이고 별도 트랜잭션에서 새 사진 행의 커밋을 확인한 뒤에만 G를 재개한다. sleep이나 사용자·저장소 모의 반환으로 순서를 대신하지 않는다.
3. G는 401/11002·`data=null`이며 사진 ID·제목·메모·강조문·표시·바이트가 없고 변경도 0건이어야 한다. 독립 fixture로 검색과 단건 조회·수정·삭제에도 반복한다. 단건은 다른 쓰기를 막은 H2의 다음 ID를 미리 지정하고 실제 생성 ID 일치를 검증한다. R은 일반 Task와 사진을 모두 조회하고 검색·상세·이미지 GET에 성공한다. G로 새로 보낸 요청 및 유형 없는 토큰도 401이다.
4. 반대 순서에서는 G가 행을 잠근 뒤 승격을 시작시켜 일반 Task DTO 확정·커밋이 승격보다 앞서는지 확인한다. 대기는 실패 시에도 해제한다. D-Day·체크리스트 재생·일괄 정렬은 이전 G의 조회·변경을 거절하고 R의 원본을 보존한다. 이동·알림 설정·목표 연결·완료 각 시점에 ICS·메일·푸시·요약 제공자 대역으로 사진 행이 나가지 않는지 일반 Task와 대조한다.

백엔드 루트에서 구현 후 사용할 예시 명령이다.

```sh
./gradlew test --tests '*TaskImage*' --tests '*TaskOwnershipV1IntegrationTest' --tests '*TaskV1ControllerTest' --tests '*ApiRequestLoggingFilterTest' --tests '*OpenApiDocumentationIntegrationTest'
./gradlew test
```

H2 create-drop에서는 실제 생성된 FK 삭제 동작과 별도 트랜잭션 경쟁을 확인한다. 수동 MySQL DDL·실제 잠금 대기·배포 환경의 최대 전송량을 증명하지 못한다.

서버 독립 검증 뒤 모바일에서 A2가 빈 목록을 열고 닫은 뒤 A1이 사진 두 장을 따로 저장한다. 첫 조회 후 30초 안에 A2가 다시 열 때 새 GET과 두 기록 구별·열기를 확인한다. 255/256단위 원문, 선택 취소·권한 거절·회전·긴 캡처·미지원 파일, 전송 실패와 재시도 바이트, 미리보기 정리도 대조한다. 계정 전환과 같은 ID 승격을 선택·갱신·401·시간 초과 사이에 넣어 이전 요청의 전송·화면 반영과 새 자격 정보 덮어쓰기·삭제가 없는지 확인한다. 실제 기기 간 결과와 API 세션 시험은 구분한다. 이번 설계를 막는 미결 제품 결정은 없다.

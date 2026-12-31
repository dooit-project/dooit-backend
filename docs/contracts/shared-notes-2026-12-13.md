# 공유 노트 기술 계약 v1 — 2026-12-13

상태: 설계 작성·자체 점검. 독립 설계 검토 통과 뒤에만 제품 구현을 시작한다. 아래 API·DDL·테스트는 구현할 계약이며 현재 제공되거나 실행된 기능이 아니다. 원래 B1~B6와 readiness는 동반 JSON에 그대로 고정한다. 작성 시 source snapshot은 `10051ebf7b40c77740942273481280f581a1e56c8676c71d4c2c6a4d5ef0b7d5`다.

## 1. 제품 범위와 현재 근거

Workspace에 날짜 없는 노트를 둔다. 제목만으로 만들 수 있고, 선택 본문과 한 단계 체크 항목을 같은 노트에 저장한다. 날짜·담당자·유형·분류 입력은 없다. Task/TaskChecklistItem을 재사용하지 않으며 Today·달력·반복 회차를 생성하지 않는다. 실시간 공동 편집, presence, 댓글, 첨부, 노트별 초대·권한, 알림, 검색·페이지네이션·변경 이력은 이번 범위가 아니다.

화면 기준은 `dooit-mobile/docs/design/shared-notes-2026-12-13/README.md`, 정확한 선택 원본 `selected-inline.png`, 보정 `refined-inline.png`다. 두 파일을 직접 열어 확인했다. 기존 Workspace header와 일정/노트/D-Day/멤버 맥락을 유지하고 체크리스트 노트 하나만 펼친다. 순수 메모는 펼침 화살표 없이 제목에서 상세를 연다. 펼침 상태는 클라이언트 상태이며 저장하지 않는다. 이미지 확인은 실제 UI 구현·시각 검증이 아니다.

현재 코드의 중요한 경계는 다음과 같다. 모든 경로는 backend 루트 기준이다.

| 근거 | 확인 사실과 설계에 미치는 영향 |
| --- | --- |
| `workspace/service/WorkspaceService.java`의 `requireReadableWorkspace`, `requireEditableWorkspace`, `requireActiveMember` (`src/main/java/pj/dooit/` 아래) | 등록 사용자와 ACTIVE membership 확인, VIEWER 쓰기 거절. 일반 조회이며 잠금·version 검사는 없다. 기존 헬퍼만 호출해서 회수/삭제 경쟁까지 안전하다고 주장하지 않는다. |
| `workspace/repository/WorkspaceMemberRepository.java`, `SharedWorkspaceRepository.java` | workspace/user unique membership과 범위 조회는 있으나 잠금 메서드는 없다. 노트 쓰기에 필요한 두 잠금 조회만 추가한다. |
| `WorkspaceService.deleteForOwner` | 현재 Task → D-Day → recurrence → calendar feed → member → workspace 삭제. 노트와 항목은 아직 없으며 서비스 트랜잭션 안의 정리 순서에 추가해야 한다. |
| `WorkspaceService.updateMember`, `removeMember`, `inviteMember` | 실제 member 행의 role/status를 갱신한다. 별도 권한 체계나 제출 role 신뢰를 만들지 않고, 노트 쓰기가 현재 actor member 행을 잠가 이 SQL 갱신과 순서를 정한다. |
| `task/service/TaskChecklistItemService.java` | 한 단계 항목·100개·안정 ID/순서의 참고 패턴. Task 소유자 우회 경로와 complete/reopen 방식, 무버전 쓰기는 노트에 복사하지 않는다. 기존 항목 제목 제한은 30자다. |
| `common/api/ApiResponse.java`, `ApiExceptionHandler.java`, `ErrorCode.java` | status/data/error/timestamp envelope, 400=10001, 401=11002, 403=11003, Workspace 404=50001. 노트 오류만 additive로 추가한다. |
| `personalsystem/repository/PersonalSystemRepository.java`, `PersonalSystemService.materialize` | 기존 `PESSIMISTIC_WRITE`와 `entityManager.refresh(..., PESSIMISTIC_WRITE)` 패턴을 필요한 잠금 재확인에 참고한다. 개인 시스템 materialize 동작은 사용하지 않는다. |
| `src/test/java/pj/dooit/workspace/controller/WorkspaceV1IntegrationTest.java`, `WorkspaceScopeIsolationIntegrationTest.java`, `task/controller/TaskChecklistItemV1IntegrationTest.java` | JwtTokenService 실제 test token, MockMvc, test profile, MockitoBean MailService, 범위별 DB 사후 assertion 패턴을 재사용한다. 기존 테스트 결과를 이번 결과로 재사용하지 않는다. |

## 2. 데이터와 입력 경계

새 `WorkspaceNote`와 `WorkspaceNoteItem` JPA entity, `WorkspaceNoteRepository`, `WorkspaceNoteService`, `WorkspaceNoteV1Controller`를 기존 workspace 패키지의 domain/repository/service/controller에 추가한다. 노트를 aggregate root로 하고 items는 `cascade=ALL, orphanRemoval=true`인 한 collection으로 관리한다. 별도 item repository, ports/adapters, 범용 협업 엔진은 필요 없다.

| 값 | 계약 |
| --- | --- |
| note.title | 필수 문자열. 원문 UTF-16 code unit 1..100, `trim()` 후 `isBlank()`면 400. trim한 값을 저장한다. 제목만 있어도 유효하다. |
| note.body | plain text, 원문 최대 4000 UTF-16 code unit. 생성 시 생략/null/빈 문자열/공백만이면 null. 그 밖에는 본문 줄바꿈·앞뒤 공백을 보존한다. HTML/Markdown을 렌더링할 데이터가 아니다. |
| item.title | 필수 문자열. 원문 최대 120 UTF-16 code unit, trim 후 blank는 400. 기존 Task 항목 제한은 바꾸지 않는다. |
| items | 노트당 0..100개, null 원소 금지. 배열 순서가 저장 순서다. 생성에서 생략/null은 `[]`; 전체 수정에서는 반드시 배열을 보낸다(null/생략은 400). |
| item.id | 서버 생성 양의 Long. 생성 요청 항목에는 없다. 전체 수정에서는 기존 ID를 유지하고 id 생략/null이면 새 항목이다. 기존 ID 중복은 400, 다른 노트/공간/없는 ID는 404. |
| item.checked | 응답과 전체 수정에서 true/false 필수. 생성 항목은 항상 false. 체크 요청은 Boolean 필수, null/누락은 400. completedAt/담당자는 없다. |
| sortOrder | 서버가 배열에 따라 0..n-1 부여. 클라이언트 입력 필드가 아니다. 응답은 sortOrder ASC, id ASC. 항목 추가·삭제·이동에도 기존 항목 ID는 유지한다. |
| version / expectedVersion | 노트 전체에 하나의 양의 Long, 처음 1. 수정·체크·삭제에 expectedVersion 필수. 0/음수/null/누락/정수 범위 초과는 400. item별 version은 없다. |
| createdAt / updatedAt | 서버가 `Constant.ZONE`의 LocalDateTime으로 부여. offset 없는 기존 Workspace JSON 형식을 따른다. 생성 시 둘 다 같은 값, 실제 변경 시 updatedAt만 갱신. 항목에도 두 시각을 둔다. version만 동시성 판단에 사용한다. |

DTO의 `@Valid`, `@NotBlank`, `@NotNull`, `@Size`와 서비스의 전체 ID·개수 검사를 사용한다. 길이 제한은 trim 전 원문 기준이므로 초과 공백을 trim으로 우회할 수 없다. body의 blank 판정은 `String.isBlank()`다. 타입 오류는 기존 JSON/validation 400에 매핑한다. 문자열은 Java/JavaScript length 기준이라 보조 평면 문자는 두 단위로 계산한다.

명시된 필드만 소비한다. 기존 mapper의 알 수 없는 필드 처리 방침을 전역 변경하지 않는다. 제출 role, workspaceId, date, assignee, parentId, children 같은 미정의 필드는 권한·관계·중첩을 만들지 않으며 저장·반환하지 않는다. 중첩 체크리스트 DTO/컬럼/route는 없다. 제목과 본문의 내용 자체는 plain text로 저장하되 응답/로그에 SQL·예외 원문을 노출하지 않는다.

## 3. HTTP·JSON 계약

기준 경로는 `/api/v1/workspaces/{workspaceId}/notes`다. 모든 요청은 기존 Bearer 인증과 `CurrentUserService.requireUser(jwt)`를 먼저 거친다. Controller는 request를 DTO로 받고 service 결과를 기존 `ApiResponse.success`로 감싼다.

| Method / suffix | 요청 | 성공 data / HTTP |
| --- | --- | --- |
| POST (collection) | `WorkspaceNoteCreateRequest {title,body?,items?:[{title}]}` | 전체 Note / 201 |
| GET (collection) | 추가 query 없음 | Note[] / 200, createdAt ASC 후 id ASC의 고정 순서 |
| GET `/{noteId}` | 없음 | 전체 Note / 200 |
| PUT `/{noteId}` | `WorkspaceNoteReplaceRequest {expectedVersion,title,body?,items:[{id?,title,checked}]}` | 전체 Note / 200 |
| PATCH `/{noteId}/items/{itemId}/checked` | `WorkspaceNoteCheckedRequest {expectedVersion,checked}` | 전체 Note / 200 |
| DELETE `/{noteId}?expectedVersion=V` | 필수 query. DELETE body는 없음 | null / 200 |

PUT는 완전한 문서 저장이다. title/items는 필수이고 body 생략/null/빈 값은 본문을 지운다. 편집 클라이언트는 보존하려는 현재 본문을 항상 포함한다. items에서 빠진 기존 항목은 삭제, id 없는 항목은 생성, 배열 위치 변경은 순서 변경이다. 이 한 요청으로 항목 추가/이름 수정/checked/삭제/순서를 원자적으로 처리한다. 별도 reorder·항목 CRUD route를 추가하지 않는다. 편집 화면에서 마지막 항목을 지우려면 `items:[]`를 보낸다. PATCH checked는 해당 bool만 바꾸며 제목·본문·순서·다른 항목을 변경하지 않는다.

최소 생성 입력:

```json
{"title":"함께 정한 약속"}
```

체크리스트 생성 입력:

```json
{"title":"이번 주 장보기","body":"장을 볼 때 같이 확인해요.","items":[{"title":"우유"},{"title":"계란"},{"title":"두부"}]}
```

Note 응답 형식(아래 ID/시각은 설명용, 생성된 항목은 처음 모두 false):

```json
{
  "status":"success",
  "data":{
    "id":101,"workspaceId":10,"title":"이번 주 장보기",
    "body":"장을 볼 때 같이 확인해요.","version":2,
    "createdAt":"2026-12-13T21:00:00","updatedAt":"2026-12-13T21:01:00",
    "items":[
      {"id":1001,"title":"우유","checked":true,"sortOrder":0,"createdAt":"2026-12-13T21:00:00","updatedAt":"2026-12-13T21:01:00"},
      {"id":1002,"title":"계란","checked":false,"sortOrder":1,"createdAt":"2026-12-13T21:00:00","updatedAt":"2026-12-13T21:00:00"},
      {"id":1003,"title":"두부","checked":false,"sortOrder":2,"createdAt":"2026-12-13T21:00:00","updatedAt":"2026-12-13T21:00:00"}
    ]
  },
  "timestamp":"2026-12-13T21:01:00"
}
```

`WorkspaceNoteResponse`에는 위 note 필드만 있고 중첩 `ItemResponse`는 위 item 필드만 있다. 목록도 동일 DTO를 사용한다. 작은 초기 기능에 summary/count DTO를 추가하지 않고 클라이언트가 items에서 `1/3`을 계산한다. GET 단건과 목록은 note+items를 한 `left join fetch` SELECT로 가져와 같은 읽기 snapshot의 version과 항목을 반환한다. list는 distinct root를 중복 제거하고 item 순서를 정렬한다. N+1과 서로 다른 시점의 두 SELECT로 조합된 aggregate를 피한다. 조회는 readOnly이며 row 생성/정규화/touch/version 변경이 없다. 페이지네이션·검색은 실제 규모 요구가 생길 때 별도 계약으로 검토한다.

## 4. 권한·오류와 삭제 의미

현재 서버 membership만 사용한다. note.createdBy나 요청 role로 우회하지 않는다. 읽기는 기존 `requireReadableWorkspace`; 쓰기는 아래 잠금 helper의 동일 ACTIVE/role 규칙을 적용한다. guest는 기존 Workspace와 같이 403이다.

| 상황 | HTTP / error.code |
| --- | --- |
| 미인증/유효하지 않은 일반 인증 | 401 / 기존 11002 (기존 guest 만료 등 고유 인증 오류 유지) |
| ACTIVE OWNER, EDITOR | 읽기·쓰기 허용 |
| ACTIVE VIEWER | 읽기 허용, 쓰기 403 / 11003 |
| PENDING, REMOVED, 비멤버, 없거나 삭제된 workspace | 읽기·쓰기 404 / 50001; 빈 목록으로 위장하지 않음 |
| 읽을 수 있는 workspace의 노트가 없음 | 목록만 200 / `data:[]` |
| noteId가 다른 공간에 있거나 없거나 삭제됨 | 404 / 새 `WORKSPACE_NOTE_NOT_FOUND` 50003 |
| 유효한 note의 itemId가 다른 note/공간/없는 항목 | 404 / 새 `WORKSPACE_NOTE_ITEM_NOT_FOUND` 50004 |
| 기존 note의 version 불일치, 노트 쓰기의 잠금 경쟁 실패 | 409 / 새 `WORKSPACE_NOTE_CONFLICT` 50005 |
| 길이·개수·중복 ID·null·JSON/타입/필수값 오류 | 400 / 기존 10001 |
| 예기치 못한 장애 | 500 / 기존 99999, 내부 데이터 노출 없음 |

새 공개 메시지는 각각 `공유 노트를 찾을 수 없습니다.`, `공유 노트 항목을 찾을 수 없습니다.`, `공유 노트가 변경되었습니다. 새로고침 후 다시 시도해주세요.`로 고정한다. 실패 envelope는 `{"status":"fail","data":null,"error":{"code":50005,"message":"공유 노트가 변경되었습니다. 새로고침 후 다시 시도해주세요."},"timestamp":"..."}`다. currentVersion/다른 사용자의 본문은 error에 넣지 않고 권한 있는 GET으로 다시 읽는다.

서비스 조회 순서는 인증 → workspace/membership → note의 workspace 범위 → expectedVersion → item의 note 범위다. 따라서 권한 회수 뒤 stale 요청은 먼저 404/403이고, 유효한 노트의 stale checked 요청은 item 존재 검사 전에 409다. 현재 version의 외부 item은 404다. 복합 malformed 요청은 MVC validation이 먼저 400을 줄 수 있지만 노트 데이터를 조회하지 않는다. note를 전역 ID로 읽고 나중에 workspace를 비교하거나 item ID만으로 변경하지 않는다.

DELETE note는 현재 version에서만 성공한다. 이미 삭제된 노트의 재삭제는 404이며 같은 삭제의 성공 replay를 보장하지 않는다. PUT에서 항목 제거는 현재 version 아래 원자적으로 반영하고 남은 sortOrder를 0부터 재부여한다. note 삭제는 항목을 정리한다. Workspace 삭제는 기존 하위 정리에 note+items 정리를 추가하며 member와 Workspace를 지우기 전에 flush한다. 별도 soft delete·휴지통·이력은 없다.

## 5. 동시성·트랜잭션·복구

단순한 선택은 **Workspace 행을 노트 쓰기의 mutex로 사용하고 actor member 행을 잠근 뒤 노트 version을 검사**하는 것이다. 노트별 CAS/낙관 잠금만으로 권한 회수·공간 삭제까지 처리하려면 추가 경계가 필요하다. 초기 규모에는 공간 내 노트 쓰기 직렬화의 비용을 수용한다. 읽기는 잠그지 않는다.

새 잠금 조회는 각각 단일 entity 테이블 대상으로 `@Lock(PESSIMISTIC_WRITE)`를 사용한다. workspace는 ID, member는 기존 unique `(workspaceId,userId)` 조건이다. member 잠금 조회에 기존 workspace/user EntityGraph를 붙여 불필요한 join 잠금을 넓히지 않는다.

쓰기 서비스의 공개 메서드 하나가 `@Transactional` 경계다. 내부 순서:

1. 영속 등록 사용자임을 확인한다. `WorkspaceService.requireEditableWorkspaceForUpdate`는 `SHARED_WORKSPACE` 행 → actor `WORKSPACE_MEMBER` 행 순으로 잠근다. 없거나 ACTIVE가 아니면 50001, VIEWER면 11003. `EntityManager.refresh(..., PESSIMISTIC_WRITE)`로 이미 관리되는 entity의 오래된 상태가 남지 않게 한다. 기존 비잠금 헬퍼를 먼저 호출해 membership을 캐시하지 않는다.
2. note를 `id AND workspace.id`와 items fetch로 로드한다. 쓰기 전 note를 미리 읽는 경로는 두지 않는다. 생성 외에는 expectedVersion과 저장 version의 일치를 확인한다.
3. 전체 요청의 제목·ID 중복·모든 기존 ID의 해당 note 소속·100개 제한을 먼저 검증한다. 한 항목이라도 실패하면 아무 변경도 적용하지 않는다.
4. 실제 변경이 있으면 aggregate를 한 번 수정하고 `version = version + 1`, root updatedAt을 갱신한다. item만 바뀌어도 반드시 root version을 올린다. version은 잠금 아래 명시적으로 관리하는 필드이며 JPA `@Version`과 이중 관리하지 않는다. Long 증가 overflow는 충돌로 거절한다. 동일 PUT/현재 version의 동일 checked 값은 200 no-op이며 version·시각을 유지한다.
5. save/flush 후 ID와 저장 version이 반영된 전체 DTO를 만든다. commit 실패가 나면 성공 응답을 전달하지 않는다. 모든 예외는 전체 transaction rollback을 유발한다.

공간 삭제도 `deleteForOwner` 첫 데이터 동작을 같은 workspace→actor member 잠금으로 바꾼 뒤 기존 OWNER 검사를 유지한다. 이후 기존 자식 삭제 순서를 보존하면서 notes/items를 member 삭제 전에 지운다. note service를 WorkspaceService에 역주입하지 않고 WorkspaceService가 NoteRepository를 직접 사용해 순환 의존을 피한다. 각 note 삭제와 전체 저장·checked가 같은 workspace 잠금을 사용하므로 공간 삭제가 끝난 뒤 새 노트/item이 생기지 않는다. 삭제 전에 쓰기가 잠금을 먼저 잡으면 그 쓰기가 끝난 다음 공간 삭제가 정리한다.

현재 `updateMember/removeMember/inviteMember`의 UPDATE는 actor member 행 잠금과 DB에서 충돌한다. 회수 UPDATE가 먼저 commit되면 노트 쓰기의 잠금 읽기는 REMOVED/VIEWER를 보고 거절한다. 노트 쓰기가 먼저 행을 잠그면 회수 UPDATE commit은 노트 쓰기가 끝날 때까지 기다린다. 즉 노트가 쓰기 권한을 확인한 상태를 commit까지 유지한다. 권한 회수 API 요청의 도착 즉시 모든 진행 중인 요청을 취소한다는 뜻은 아니다. 기존 membership 변경끼리의 충돌 정책은 재설계하지 않는다.

읽기는 요청별 membership 확인 시점의 권한을 사용한다. 회수 전에 허용된 진행 중 GET이 회수 응답 뒤 도착하거나 이미 받은 내용이 화면에 남을 수 있다. 실시간 무효화·이미 배달된 데이터 회수는 보장하지 않는다. 다음 요청은 현재 membership을 다시 확인하고 403/404면 로컬 노트를 숨긴다. 모든 새 노트 응답은 `Cache-Control: no-store`로 공유 캐시 보관을 피한다.

MySQL InnoDB의 잠금 읽기는 최신 행을 읽고 commit/rollback까지 UPDATE/DELETE와 충돌한다. 일반 읽기와 차이를 구별한다. [MySQL 8.4 Locking Reads](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)를 2026-12-13 조회했다. JPA에서 실제 생성된 SQL·잠금 범위와 commit 경쟁은 별도 scratch MySQL 확인 전까지 실행 미검증이다. H2 create-drop은 SQL/FK/cascade·순차 stale 계약의 근거이며 MySQL MVCC/lock wait/DDL 동일성의 증명이 아니다.

기존 membership 경로의 잠금 순서와 FK 때문에 deadlock/timeout이 완전히 없어지지는 않는다. 새 노트 서비스의 Spring pessimistic/lock-acquisition 예외는 rollback되는 `WorkspaceNoteConflictException`으로 국소 변환해 409를 반환한다. 새 노트 전용 handler를 추가하고 기존 endpoint의 오류 매핑을 전역 변경하지 않는다. commit 단계에만 발생하는 미분류 DB 실패는 기존 500이며 성공으로 처리하지 않는다. [MySQL deadlock 지침](https://dev.mysql.com/doc/refman/8.4/en/innodb-deadlocks-handling.html)에 따라 짧은 트랜잭션·일관된 잠금 순서를 사용하되 자동 transaction 재실행은 하지 않는다.

여러 HTTP 요청을 묶는 원자성은 없다. 한 PUT의 모든 필드·items만 한 transaction이고, 여러 번의 checked 요청은 각각 독립이다. 클라이언트는 노트당 요청을 하나씩 보내고 응답의 version을 다음 명시 작업에 사용한다. 이것은 서버 잠금/version 검사를 대체하지 않는다.

체크는 toggle 명령이 아니라 checked 값을 지정한다. 같은 version에서 이미 같은 값이면 no-op, **오래된 version이면 값이 우연히 같아도 409**다. 409에서 자동으로 version을 새로 끼우거나 rebase/재전송하지 않는다. 로컬 초안/체크 의도를 보존하고 새 GET을 보여 준 뒤 사용자 명시 작업으로 다시 저장한다. 네트워크 오류에서 표시를 이전 확인값으로 복구하되 서버 commit 여부는 알 수 없다고 처리하고 GET으로 상태를 확인한다. 서버는 요청의 자동 재시도·exactly once·POST 멱등 키를 제공하지 않는다. 특히 응답 유실 POST를 자동 재전송하면 중복 노트가 생길 수 있으므로 재조회 후 명시 재시도만 허용한다.

## 6. 스키마·이행 초안 (실행 금지)

현재 `build.gradle`에는 Flyway/Liquibase가 없다. `src/main/resources/schema.sql`은 새 volume baseline, `docs/db/migrations/*.sql`은 기존 DB 수동 additive migration이다. prod는 `ddl-auto:validate`, test는 H2 `create-drop`/SQL init never다. `docs/ops/LOCAL_PRODUCTION_RUNBOOK.md`의 수동 migration 절차와 `docs/db/MIGRATION_HISTORY.md`를 따른다. 이번에는 SQL 파일을 만들거나 DB를 실행하지 않고 아래 초안만 둔다.

```sql
CREATE TABLE WORKSPACE_NOTE (
    ID BIGINT NOT NULL AUTO_INCREMENT,
    WORKSPACE_ID BIGINT NOT NULL,
    TITLE VARCHAR(100) NOT NULL,
    BODY TEXT NULL,
    VERSION BIGINT NOT NULL DEFAULT 1,
    CREATED_AT DATETIME(6) NOT NULL,
    UPDATED_AT DATETIME(6) NOT NULL,
    PRIMARY KEY (ID),
    CONSTRAINT FK_WORKSPACE_NOTE_WORKSPACE FOREIGN KEY (WORKSPACE_ID)
        REFERENCES SHARED_WORKSPACE(ID) ON DELETE CASCADE,
    INDEX IDX_WORKSPACE_NOTE_WORKSPACE_CREATED (WORKSPACE_ID, CREATED_AT, ID)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE WORKSPACE_NOTE_ITEM (
    ID BIGINT NOT NULL AUTO_INCREMENT,
    NOTE_ID BIGINT NOT NULL,
    TITLE VARCHAR(120) NOT NULL,
    CHECKED BOOLEAN NOT NULL DEFAULT FALSE,
    SORT_ORDER INT NOT NULL,
    CREATED_AT DATETIME(6) NOT NULL,
    UPDATED_AT DATETIME(6) NOT NULL,
    PRIMARY KEY (ID),
    CONSTRAINT FK_WORKSPACE_NOTE_ITEM_NOTE FOREIGN KEY (NOTE_ID)
        REFERENCES WORKSPACE_NOTE(ID) ON DELETE CASCADE,
    INDEX IDX_WORKSPACE_NOTE_ITEM_ORDER (NOTE_ID, SORT_ORDER, ID)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

새 테이블 두 개만 추가하며 기존 데이터 backfill/Task 변환은 없다. note/item JPA FK에는 기존 TaskChecklistItem과 같은 `@OnDelete(CASCADE)`를 대응시키고 collection의 JPA cascade/orphanRemoval과 함께 H2 생성 DDL에서도 정리를 검사한다. sortOrder unique 제약은 순서를 바꾸는 중간 상태에서 충돌하므로 두지 않고 service transaction에서 0..n-1을 보장한다. 길이·개수·version 양수 검사를 서비스에서도 유지하며 MySQL CHECK에만 의존하지 않는다.

구현 단계에서는 `docs/db/migrations/20261213_add_workspace_note.sql`과 schema.sql baseline에 같은 DDL을 추가하고 migration history에는 실제 적용 전임을 명시한다. 이후 별도 운영 승인 아래 백업·빈/기존 schema 확인 → scratch MySQL에서 additive DDL/FK 검증 → 기존 DB 수동 migration → schema validate 가능한 backend 배포 → mobile 노트 기능 공개 순서다. 기존 앱은 새 route/테이블을 사용하지 않아 호환된다. 롤백은 앱을 이전 버전으로 되돌리고 새 테이블을 보존한다. 앱 rollback과 함께 노트 데이터를 DROP하지 않는다. 이번 설계 작성은 migration/배포 승인이 아니다.

## 7. 구현 파일과 단계

이번 작성의 프로젝트 변경은 이 Markdown과 `shared-notes-design-2026-12-13.json` 두 파일뿐이다. 아래는 독립 설계 검토 뒤 구현자가 수정할 예정 범위다.

| 파일 범위 (backend 루트) | 작업 |
| --- | --- |
| `src/main/java/pj/dooit/workspace/domain/WorkspaceNote.java`, `WorkspaceNoteItem.java` (신규) | 위 aggregate, 정규화, 순서/시각/version 변경 불변식 |
| `workspace/repository/WorkspaceNoteRepository.java` (동일 main java prefix, 신규) | workspace 범위 단건/전체 join fetch 조회, 삭제 정리 |
| `workspace/service/WorkspaceNoteService.java` (신규) | CRUD/전체 저장/checked·권한/트랜잭션/충돌 계약 |
| `workspace/controller/WorkspaceNoteV1Controller.java` (신규) | 인증, 위 6 route, ApiResponse, no-store |
| `workspace/dto/WorkspaceNoteCreateRequest.java`, `WorkspaceNoteReplaceRequest.java`, `WorkspaceNoteCheckedRequest.java`, `WorkspaceNoteResponse.java` (신규) | 하위 item은 중첩 record. 별도 범용 patch DTO는 없음 |
| `workspace/exception/WorkspaceNoteNotFoundException.java`, `WorkspaceNoteItemNotFoundException.java`, `WorkspaceNoteConflictException.java` (신규) | 오류 경계. validation에는 기존 WorkspaceValidationException 재사용 |
| `workspace/repository/SharedWorkspaceRepository.java`, `WorkspaceMemberRepository.java`; `workspace/service/WorkspaceService.java` | 잠금 조회/쓰기 helper, deleteForOwner 동일 잠금·note 정리만 추가. 기존 공개 권한 규칙과 자식 삭제 동작 보존 |
| `common/api/ErrorCode.java`, `ApiExceptionHandler.java` | 50003/50004/50005와 노트 예외 handler만 additive |
| `src/main/resources/schema.sql`, `docs/db/migrations/20261213_add_workspace_note.sql`, `docs/db/MIGRATION_HISTORY.md` | 동일 additive DDL, 실행 이력과 미실행 구분 |
| `src/test/java/pj/dooit/workspace/controller/WorkspaceNoteV1IntegrationTest.java`, `workspace/service/WorkspaceNoteServiceTest.java` (신규) | 아래 fixture/경계/회귀. 실제 동시성용 `WorkspaceNoteConcurrencyIntegrationTest.java`는 허용된 격리 DB가 있을 때 별도 Tx로 준비 |
| 기존 `WorkspaceV1IntegrationTest.java` | 자식 포함 삭제 test에 노트/items 사후 0개 assertion, note를 포함한 fixture 청소 순서 추가 |

진행 순서는 ① 검토된 계약/version/hash 고정 ② DDL 초안·entity/repository·잠금 helper ③ service/DTO/controller/오류 ④ 집중 integration/service 검사와 전체 Gradle ⑤ 독립 backend 기능 검토 ⑥ 후속 mobile 구현·시각·기능 검증이다. 현재 미커밋 goal/occurrence/Task controller 변경, build 설정·TaskChecklistItem 동작·기존 감사 자료를 수정 대상으로 편입하지 않는다. 새 의존성은 필요 없다.

모바일 인계는 기존 `src/types/workspace.ts`에 새 타입, `src/features/workspaces/workspace-feature-policy.ts`에 notes 탭, 기존 Workspace API 모듈에 위 route를 연결하는 후속 작업이다. 지금 모바일 파일은 바꾸지 않는다. 한 노트만 펼침, 순수 메모 상세, VIEWER 읽기, 요청 실패 복구/초안 보존을 계약에 맞춰 구현하고 실제 320/390/430·짧은 화면·native 제약을 별도로 검증한다.

## 8. 구현 전 고정 fixture와 검증 계약

readiness 원문은 JSON에 보존하며 다음 표는 그 실행 입력을 구체화한다. 모두 **예정 검사**다. 이번 단계에는 Gradle/DB/서버/실계정/API 검사를 실행하지 않았다. test profile+JwtTokenService+MockMvc+MailService mock을 사용하고 ID는 생성 응답에서 읽어 기록한다. 정적 10/101/1001 같은 전역 DB ID를 가정하지 않는다.

기준 fixture: `shared-note-owner@example.com`, `shared-note-editor@example.com`, `shared-note-viewer@example.com`, `shared-note-pending@example.com`, `shared-note-removed@example.com`, `shared-note-outsider@example.com`의 등록 사용자. W1=`우리 집`에 OWNER/EDITOR/VIEWER ACTIVE 및 PENDING/REMOVED를 직접 고정하고, W2=`다른 공간`의 OWNER는 outsider로 둔다. owner는 W2에도 ACTIVE로 넣어 권한 부족과 ID 경계 검사를 분리한다. W1 장보기 노트는 위 생성 요청 후 우유 checked=true expectedVersion=1로 만들어 **version=2**, 계란/두부=false로 고정한다. 순수 메모는 제목 `함께 정한 약속`, body `택배 상자는 모아서 정리하기`, items=[], version=1이다. W1의 두 번째 체크리스트와 W2 노트/item을 별도로 만들어 cross-note/cross-space ID를 확보한다. 테스트마다 격리/청소하고 실제 권한 변경은 API 또는 별도 commit된 fixture transaction으로 수행한다.

| AC / 담당 | 입력·검사와 기대 |
| --- | --- |
| B1 / backend | 제목만 POST201/body=null/items=[]/version1; checklist POST의 stable ID/0..n-1/false; GET·목록 반복 후 row·version·updatedAt 불변. PUT로 본문 수정, 기존 우유 ID 유지, 두부 제거, 새 `사과` 추가, 배열 재배치 후 항목 ID/제목/checked/순서 검증. 마지막 항목 제거로 pure memo. note 삭제 후 items 0개. Task/Today/달력·회차 row 수 전후 동일. |
| B1,B5 / backend | title `가`.repeat(100) 성공/101 실패, body 4000/4001, item title120/121, items100/101. 제목 null/누락/빈/공백 실패, body blank→null, PUT body 생략/null은 지움, PUT items 누락/null 실패/[] 허용, null item·중복 기존 ID400, new id null은 생성. checked null/누락/객체와 expectedVersion0/음수/누락/범위 초과400. surrogate 문자 길이·본문 줄바꿈 보존 검사. 미정의 date/role/children이 권한·관계·Task·중첩 row를 만들지 않음. |
| B2 / backend | 모든 route × OWNER/EDITOR/VIEWER/PENDING/REMOVED/outsider/미인증/guest. VIEWER 쓰기403·GET200, inactive/nonmember50001, 미인증401에서 note repository 무호출. W1 경로에 W2 noteId→50003, 유효 W1 note의 PATCH/PUT에 다른 노트/W2 itemId→50004, DB 전후 동일. ACTIVE 빈 W3 목록[]200와 inactive404를 구분. JWT role claim을 바꿔도 현재 server membership 적용. |
| B3 / backend | 두 사용자가 장보기 v2 GET. A가 body=`장보기 전에 확인`을 전체 PUT(expectedVersion2)→v3. B의 계란 checked=true/expectedVersion2→40950005; 저장된 body와 모든 items가 A 결과와 동일. 순서를 뒤집어 A의 체크 v3 후 B의 옛 전체 PUT2→409, 체크값 유지. 서로 다른 필드여도 둘째는 병합하지 않음. |
| B3 / backend | v2로 항목삭제/순서변경/노트수정 중 하나 성공→v3, 다른 PUT2/PATCH2/DELETE?expectedVersion=2는409. 현재 v3에서 이미 같은 checked 값은200/v3/no timestamp change, stale v2의 같은 값은409. 노트 삭제 뒤 요청은50003, 공간 삭제 뒤에는50001. 회수 commit 뒤 stale 요청은50001 또는 VIEWER11003 우선. |
| B3,B4 / backend | 별도 transaction/thread+latch로 A가 workspace/member lock을 잡고 변경 전 대기, B 쓰기/삭제 대기, A commit 후 B409 또는 최신 version 작업 성공을 검사. 제거/강등 UPDATE 먼저 commit→노트 거절, 노트가 member 먼저 lock→회수 commit은 A 뒤. deleteForOwner 먼저 lock→노트는 삭제 후404; 노트 먼저 lock→삭제 후 note/items0개. sleep만으로 순서를 추정하지 않고 commit barrier·timeout을 사용. |
| B3,B5 / backend | full PUT에 유효 기존 ID와 foreign ID 혼합→404 후 제목/body/version/items 모두 전과 동일. 실제 service 경로의 flush 후 예외를 test-only spy/failure injection으로 유발하고 독립 새 transaction에서 변경 rollback을 검사. 제품 failure hook을 추가하지 않음. create items 일부 저장 실패, root/item 삭제 실패, workspace cleanup 실패도 원자적으로 되돌아옴. |
| B4 / backend | 기존 deleteWorkspace_success_withChildren fixture에 note2개/items3개와 Task checklist를 추가. DELETE 후 workspace/member/note/item/기존 자식0개, 별도 W2/개인 데이터 그대로. 기존 TaskChecklistItemV1IntegrationTest, WorkspaceScopeIsolationIntegrationTest와 미커밋 goal/occurrence 회귀 보존. FK 기반 직접 note 삭제와 JPA orphanRemoval 정리도 검사. |
| B5 / backend/verifier | Java25에서 `./gradlew test --tests 'pj.dooit.workspace.*' --tests 'pj.dooit.task.controller.TaskChecklistItemV1IntegrationTest'` 후 `./gradlew test`. 실행 불가/실패는 실제 원인과 새 XML 결과를 기록하며 과거 테스트 수/이미지로 대체하지 않음. 독립 verifier는 원래 AC와 실제 변경을 먼저 읽음. |
| B6 / architect/verifier | JSON exact keys/64KiB/requirements·readiness 원문 equality/source snapshot/version·artifact hash를 검사. design_reviewer가 별도 세션에서 설계상 coverage 판단 후 구현 예약. UI 이미지 재사용은 명시하며 생성 시안을 실제 구현 증거로 쓰지 않음. |

MySQL 실행 검사는 운영 DB가 아니라 명시 허용된 disposable schema/engine에서만 후속 수행한다. 실제 prod와 같은 InnoDB MySQL 8.4 계열/격리 수준을 기록하고 두 독립 connection으로 위 lock/commit 순서를 검증한다. 동일 fetched version의 동시 두 요청 중 하나 성공·하나409, FK cascade, 최대 길이/utf8mb4, version 증가와 rollback, 회수/삭제 순서를 관측한다. H2 성공과 MySQL 실행 미검증은 별도로 보고한다. 격리 DB 실행 권한/환경이 없으면 기능 보고에서 해당 항목을 unverified로 남기고 실제 MySQL 동시성 통과를 주장하지 않는다. 이 설계 pass는 설계상 coverage이며 실행 gate의 통과를 미리 보증하지 않는다.

## 9. 대안과 재검토 조건

- Task checklist 재사용은 날짜 없는 노트의 요구와 owner 우회/일정 부작용 경계가 달라 제외했다. UI의 체크 표현만 닮게 한다.
- 본문/항목별 patch 엔진과 항목별 version은 초기 단일 편집/직접 체크에 과하다. full PUT+root version+checked PATCH가 더 작은 계약이다. 충돌이 잦아지는 실제 관측이 있으면 별도 요청으로 재검토한다.
- 기존 비잠금 권한 헬퍼+`@Version`만으로는 membership 회수와 공간 삭제 사이의 경계를 설명할 수 없다. Workspace mutex+actor row lock은 변경 범위를 제한하면서 commit 순서를 명시한다. 이 비용이 실제로 문제가 되면 note별 CAS와 membership/삭제 gate를 다시 설계한다.
- server 자동 병합·rebase·retry는 다른 멤버의 글/checked를 덮을 수 있어 제외한다. conflict 후 초안 보존+명시 재시도로 복구한다. POST 멱등 ledger와 노트별 공유/권한·이력도 이번 요구에 없다.
- 새 migration framework나 전역 에러/mapper 변경 대신 기존 수동 additive SQL과 국소 DTO/handler를 쓴다. 입력량·목록 전송량이 실제 문제로 드러나면 제한/페이지네이션은 새 호환 계약으로 검토한다.

남은 필수 제품 질문은 없다. 구현자가 지켜야 할 알려진 제한은 공간 내 쓰기 직렬화, 진행 중 읽기의 회수 지연, POST 응답 유실의 중복 가능성, 실제 MySQL/native/live 미검증이다. 자체 설계 점검은 독립 검토를 대체하지 않는다.

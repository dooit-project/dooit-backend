# 공유 노트 서버 구현 — 2026-12-13

승인된 `shared-notes-2026-12-13.md`와 동반 설계 JSON v1을 구현했다. 두 원문은 수정하지 않았다. 날짜 없는 WorkspaceNote/WorkspaceNoteItem, 여섯 route, 기존 인증·ApiResponse·권한 규칙, 전체 노트 version과 checked 전용 변경을 추가했다. 모바일 구현과 독립 기능 검토는 후속 단계다.

제목만 생성할 수 있고 본문·한 단계 항목은 선택이다. raw UTF-16 길이와 항목 개수를 검증한다. PUT은 기존 ID·배열 순서·추가·제거를 한 transaction에서 처리한다. 현재 version의 동일 PUT/checked는 시각·version을 유지하며 stale 값은 같아도 409다. GET 목록·단건은 items를 한 fetch SELECT로 읽으며 no-store를 적용한다.

쓰기와 Workspace 삭제는 workspace→actor member 순서로 ID를 PESSIMISTIC_WRITE 조회하고 getReference/refresh(PESSIMISTIC_WRITE)한 뒤 현재 권한을 검사한다. Hibernate가 이미 잠금 상태인 entity의 refresh SQL에서 FOR UPDATE를 생략하는 실제 관측 때문에 ID 잠금 조회를 사용했다. 첫 노트 일반 SELECT 전에 두 잠금과 refresh를 완료한다. refresh가 MySQL RR의 기존 read view를 초기화한다고 가정하지 않는다. 같은 쓰기 transaction에 선행 일반 조회를 추가하지 않아야 한다.

`WorkspaceNoteJsonInput.java`는 새 DTO의 String/Long/Boolean 필드에만 원래 JSON token을 검사한다. 실제 Spring MockMvc에서 소수 version, 숫자 checked/title, 숫자·Boolean 문자열, null·객체·배열·Long 초과값을 400/10001로 검사했다. 기존 endpoint나 전역 mapper는 변경하지 않았다. DELETE expectedVersion query는 JSON이 아닌 Long 십진 문자열이다. 소수·지수·공백·범위 초과·0/음수는 거절하며 Java Long 파서의 선행 +/0은 허용한다. DELETE body는 version 입력으로 사용하지 않는다.

새 integration/service/concurrency 테스트는 실제 production service/transaction과 H2 create-drop을 사용한다. 6 route×8 actor 상태, 교차 공간·노트 ID, v2/v3 양방향 stale·동일값, stable ID/순서/시각, 마지막 항목 제거, flush 후 rollback, FK/orphan 정리, 권한 회수 및 공간 삭제 경쟁, 개인 Task checklist·다른 공간 보존을 검사한다. SQL inspector는 CurrentUserService의 별도 읽기 transaction과 노트 쓰기 transaction을 구분하고 잠금 뒤 첫 노트 SELECT를 단언한다. latch/commit barrier로 H2 경쟁 순서를 확인한다. 오래된 managed membership refresh fixture는 별도 commit된 변경과 H2 READ_COMMITTED를 사용한다. H2 REPEATABLE_READ에서는 오래된 read view 뒤 잠금 읽기가 40001로 중단된 관측이 있어 MySQL 동등성 근거로 쓰지 않는다.

Java25 집중 검사는 8 suites/63 tests, 최종 전체 Gradle 검사는 93 suites/739 tests이며 실패·오류·skip은 모두0이다. 새 노트 테스트는24개다. 기본 컨텍스트 캐시의 전체 실행은 JVM 메모리 부족으로 중단됐고, 같은 소스에 이번 실행만 `JAVA_TOOL_OPTIONS=-Dspring.test.context.cache.maxSize=4`를 적용해 전체 검사를 통과했다. 제품·빌드·전역 설정은 바꾸지 않았다. 실제 결과와 초기 실패 원문은 backend-report.md/backend-tests.log 및 XML 집계에 기록한다. 과거 테스트 수나 독립 설계 pass를 이번 기능 검증 결과로 재사용하지 않는다. 실제 MySQL DDL·RR/잠금·network/native/live는 미검증이다.

schema.sql과 `docs/db/migrations/20261213_add_workspace_note.sql`의 additive DDL은 초안이며 미실행이다. rollout은 별도 승인 아래 scratch MySQL 검증→기존 DB 수동 migration→backend schema validate/배포→mobile 공개 순서다. 앱 rollback 시 노트 테이블은 보존한다. 이번 작업에서는 기존 DB·migration·앱 서버·Docker/MySQL 서비스·실계정/API·배포·커밋/푸시를 실행하지 않았다.

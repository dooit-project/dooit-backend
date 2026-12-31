# Task 연결 회차 조회 (2026-12-01)

`GET /api/v1/tasks/{taskId}/goal-plan-occurrence`는 인증 사용자의 개인 Task에 연결된 저장 회차를 `ApiResponse<GoalPlanOccurrenceResponse|null>`로 반환한다. 날짜 인자는 없다.

- 인증 실패: 기존 401 오류 응답. CurrentUserService 인증 이후 Task 소유권을 먼저 확인한다.
- 없는 Task 또는 타인의 Task: 기존 Task 404 오류 응답.
- 소유한 일반 Task: 200, `data:null` (연결 없음).
- 연결된 occurrence 또는 plan의 소유자가 다르거나 중복 연결이면 보수적으로 Task 404. 잘못된 연결을 일반 Task null로 해석하지 않는다.
- 네트워크/서버/인증 오류는 조회 실패이며 일반 Task를 의미하지 않는다.

현재 날짜, 활성 상태 필터, 목록 materialization 없이 과거/PENDING/PRACTICED/RESTED 및 ACTIVE/PAUSED/ARCHIVED 계획의 저장값을 반환한다. 기존 DTO factory를 사용하여 snapshotStandardActionText(S), nullable snapshotMinimumActionText(M), nullable snapshotNextAction(N), occurrenceVersion, result와 그 시간/버전을 보존한다. scheduledNotificationAt은 기존 DTO 의미대로 ACTIVE 계획의 PENDING이며 snapshot 알림 시간이 있는 경우만 표시한다. 예약 생성/수정은 하지 않는다.

Task title은 예정 행동 N ?? S의 최대 255자 표현이다. 실제 수행 내용은 회차 snapshot과 result로 읽으며, 제목으로 STANDARD/MINIMUM을 추론하지 않는다. UNKNOWN은 그대로 UNKNOWN이다.

전용 readOnly 트랜잭션에서 Task exists 조회 → 별도 no-lock occurrence query(plan EntityGraph) → 기존 no-lock result query만 호출한다. 기존 write-lock lookup과 syncPendingTask 및 회차 목록을 호출하지 않는다. 쓰기/flush/회차 생성/제목 복구를 수행하지 않는다.

추가 endpoint이므로 기존 URL, TaskResponse, DTO 및 DB schema 계약 변경과 migration은 없다. 이번에는 모바일/UI 변경이 없다. 후속 모바일 구현은 Task ID로 lookup하고 회차/결과 캐시를 관리한다. 수행/취소 후 캐시 무효화 및 재조회가 필요하다. 200 null과 실패를 분리하고 실패 시 재시도를 제공한다. 과거 및 날짜 없는 deep link도 동일 경로를 사용한다.

검증: MockMvc + H2에서 권한/null/오염 연결, 15개 상태×계획 조합의 전문/nullable 값 및 전체 DTO, GET 전후 Task/occurrence/result 전체 행 비교를 수행한다. annotation/query 및 서비스 호출 경로 검토는 MySQL 실제 동시성 검증이 아니다.

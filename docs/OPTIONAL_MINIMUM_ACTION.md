# GoalPlan 선택적 최소 실천 계약

반복할 행동은 `standardAction.text`에 저장한다. 새 GoalPlan의 최소 실천은 선택 사항이다. 생성·수정에서 `minimumAction`을 생략하거나 `null`로 보내면 미설정이다. 기본 행동 복사, 분량 계산, AI 호출로 미설정을 채우지 않는다. 기존 AI 초안 API의 명시적 제안 기능과 구 PersonalSystem 계약은 이번 변경 대상이 아니다.

```json
{"name":"읽기","schedule":{"startDate":"2026-11-22","days":["SU"]},"standardAction":{"text":"책 읽기"}}
```

`POST /api/v1/goal-plans` 및 `POST /api/v1/goals/{goalId}/plans`에 적용한다. `PATCH /api/v1/goal-plans/{id}`는 기존과 같이 전체 내용 교체이며 부분 필드 병합이 아니다. 필수 name/schedule/standardAction을 함께 보내야 하고, minimumAction 누락과 명시적 null 모두 새 버전의 최소 실천을 제거한다. 기존 최소 실천을 유지하려면 그 객체를 다시 보내야 한다. goalId/triggerText/nextAction 등의 기존 전체 교체 의미도 유지한다. effectiveFromDate 기본값과 기존 버전 적용 규칙은 동일하다.

객체를 제공하면 기존 검증이 적용된다. text는 공백 불가·최대 500자, targetAmount는 선택·최대 100자, estimatedMinutes는 선택·1~1440이다. `{}`, 빈 text, text 없는 분량/시간 객체는 400 오류다. 미설정은 빈 객체나 빈 문자열이 아니다.

계획 응답은 `minimumAction: null`을 반환한다. 설정한 경우 기존 `{text,targetAmount,estimatedMinutes}` 형태를 유지한다. 회차 응답의 `snapshotMinimumActionText`도 null일 수 있다. 응답을 null 검사한 뒤 표시하고 선택할 실천 종류를 구성해야 한다. 결과 저장은 현재 계획이 아닌 해당 회차의 스냅샷을 기준으로 한다. 최소 실천이 없는 회차에 MINIMUM을 보내면 400 / 기존 INVALID_INPUT 오류 코드 10001을 반환한다. 소유권·version 검사는 기존 순서로 먼저 처리하며, 휴식 상태는 기존 409 충돌을 유지한다. STANDARD, UNKNOWN(Task 완료), 결과 취소·휴식·휴식 취소는 기존대로 작동한다.

계획 변경은 새 버전을 추가한다. 과거 회차와 결과가 있는 회차는 기존 스냅샷을 보존한다. 오늘 이후 PENDING 회차는 기존 조회/구체화 규칙에 따라 적용 버전의 스냅샷으로 갱신된다. 따라서 현재 계획에서 최소 실천을 제거해도 과거 최소 실천 회차의 MINIMUM은 유효하다.

## DB 및 배포 조건

`docs/db/migrations/20261122_optional_goal_plan_minimum_action.sql`은 수동 검토용 초안이다. GOAL_PLAN_VERSION.MINIMUM_ACTION_TEXT 및 GOAL_PLAN_OCCURRENCE.SNAPSHOT_MINIMUM_ACTION_TEXT의 NOT NULL만 완화한다. 기존 저장 데이터의 일괄 null 변경·개인 데이터 이관은 하지 않는다. PersonalSystem 테이블은 변경하지 않는다. MySQL DDL 자동 커밋에 유의하고 백업·실제 DB 버전·스키마를 확인해야 한다. NULL이 저장된 뒤 NOT NULL로 되돌리려면 별도 데이터 정책이 필요하며 임의 최소 문구를 만들어서는 안 된다.

기존 `minimumAction.text` 직접 접근 클라이언트는 nullable 응답과 호환되지 않을 수 있다. 서버/클라이언트의 동시 호환 배포 또는 버전 협의가 필요하다. 배포 전 nullable 읽기와 전체 교체 payload 동작을 클라이언트에서 검증하고 DB 제약 완화를 준비해야 한다. 서버만 배포해도 모든 구앱과 호환된다고 주장하지 않는다. 이번 작업은 운영/로컬 영구 DB migration 적용이나 서버 배포를 수행하지 않았다. H2 인메모리 통합 테스트 및 DDL 초안 실행 검증은 실제 MySQL 운영 migration 검증을 대신하지 않는다.

## 검증

`GoalOptionalMinimumV1IntegrationTest`는 누락/null 생성 및 저장 후 조회, 전체 교체 누락/null 제거, 제공 객체 검증, 과거 스냅샷, MINIMUM 거부와 기존 결과 보존, 소유권/version/휴식/취소/Task UNKNOWN, DDL 초안의 인메모리 실행과 기존 값 보존을 확인한다. 기존 GoalPlan/GoalPracticeResult/PersonalSystem 테스트도 전체 회귀 대상이다. 실제 실행 결과와 제한 사항은 작업 보고에 기록한다.

# Goal 회차 연결 Task의 평소 행동 기본값

현재·미래의 예정된 PENDING 회차는 다음 행동 스냅샷이 있으면 이를,
없으면 평소 행동 스냅샷을 연결 Task 제목으로 사용한다. 제목은 기존처럼
255자로 제한한다. 회차 GET materialization은 신규 생성과 기존 pending
Task의 재동기화 모두에 적용되므로 이전 최소 행동 제목도 같은 경로로 보정된다.

최소 행동은 선택사항이다. 계획·회차 스냅샷·Task 설명·명시적 MINIMUM 결과
검증에는 그대로 보존하며 평소 행동을 최소 행동에 복제하지 않는다.
과거 회차와 PRACTICED/RESTED의 제목·결과·시각 보존, 비활성·요일 제외
처리, 소유권, 취소·재개 동작은 기존 계약을 유지한다.

일반 Task 완료는 UNKNOWN을 기록한다. 기존 명시적 STANDARD/MINIMUM과
practicedAt을 유지하며 제목을 근거로 결과를 STANDARD로 승격하지 않는다.
DTO·URL·API 버전·DB 스키마 변경은 없다. 별도 PersonalSystem legacy 경로는
이번 범위에 포함하지 않는다.

검증은 로컬 MockMvc 및 H2 통합테스트다. 운영 DB·마이그레이션 실행·배포·실제
API 및 모바일 서버 접속은 하지 않는다. 서버 수정만으로 오늘 화면 전체의 표시·완료·기록
기능이나 새로운 UI 선택이 완료됐다는 뜻은 아니다.

모바일 후속: mock-api-client.ts의 nextAction ?? minimum ?? standard 제목
선택을 서버와 맞춰야 한다. today-overview 체크는 일반 Task 완료 UNKNOWN
경로이며 명시 결과 helper는 아직 연결되지 않았다. 다음 행동이 있는 경우와 명시적
MINIMUM 후 Task 상세·기록의 일치 여부는 후속 계약 점검 대상이다.

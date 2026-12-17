# AI 활용 기록

주 1회, 3줄로 남긴다.

## 2026-W48
- 맡긴 일:
- 틀린 답:
- 어떻게 알아챘는지:

## 2026-W51 (12/14~12/20)
- 맡긴 일: FR-05 데이터셋 상태 전이의 계획 초안, 구현(도메인 메서드·API), 테스트, PR, handoff 갱신. 전이 규칙·예외 코드·업로드 허용 범위는 내가 정함
- 틀린 답: 세션 시작 때 읽은 `docs/handoff/dataset.md`(이전 세션에서 AI가 작성)에 "FR-04 PR 미제출, 이슈 #4 열림"으로 적혀 있었다. 실제로는 #19가 머지되고 #4도 닫힌 상태였다
- 어떻게 알아챘는지: 작업 전에 `git log`와 `gh issue view 4`로 실제 상태를 대조해서 발견. 이후 PR이 머지되면 handoff를 따로 갱신하는 단계를 둠 (#21)

## 2026-W51 추가 (FR-03 테넌트 데이터 격리)
- 맡긴 일: FR-03 계획(선택지·추천), TenantContext·Hibernate Filter 구현, 격리 통합 테스트, PR #22, handoff·CLAUDE.md 갱신. 필터 활성화 위치·대상 엔티티·`findById` 정책(`applyToLoadByKey` 미적용)은 내가 정함
- 틀린 답: AI 계획은 "트랜잭션 시작(`doBegin`) 때 필터를 켜면 모든 조회에 걸린다"는 전제였다. 실제로는 ① 이미 시작된 트랜잭션에 참여하는 경우(@Transactional 테스트)와 ② 트랜잭션 없이 실행되는 리포지토리 쿼리 메서드(`findVisibleById`)에서 필터가 꺼져 다른 테넌트 데이터가 보였다. 또 "`findById`에는 필터를 걸 수 없다"고 했는데, Hibernate 7.4에는 `applyToLoadByKey` 옵션이 있었다
- 어떻게 알아챘는지: ①은 기존 테스트 구조를 읽다가, ②는 새 `TenantFilterTest`가 실패해서 발견. `applyToLoadByKey`는 추측하지 않고 jar의 `@FilterDef`를 `javap`로 열어 보다가 발견. 마지막에 필터 활성화 코드를 지워 테스트 10개가 실패하는 것으로 테스트가 실제로 필터를 검증하는지 확인

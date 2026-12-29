# Project checklist

| Phase | State | Evidence |
|---|---|---|
| 1 Architecture and foundation | done | [architecture](architecture/overview.md), [decisions](adr) |
| 2 Authentication and core backend | done | `AuthIT`, `TenancyIT` |
| 3 Workflow definition engine | done | `GraphValidatorTest`, `ExecutionPlannerTest`, `RunEngineIT`, `WorkflowApiIT` |
| 4 Kafka queue system | done | `ExecutionIT` (sharing, duplicates, malformed messages) |
| 5 Worker execution engine | done | `JobRunnerTest`, `JobLifecycleIT`, `ExecutionIT` |
| 6 Fault tolerance | done | `FailureIT`, [crash benchmark](benchmarks/README.md#worker-crash) |
| 7 Scheduling and performance | done | `SchedulingIT`, `FleetTest`, `TokenBucketTest` |
| 8 Dashboard | done | [browser test](../testing/e2e/dashboard.cjs), [screenshots](screenshots) |
| 9 DevOps | done, except a rollout on a real cluster and a CI run on GitHub | [test report](test-report.md) |
| 10 Quality and release | done | [benchmarks](benchmarks/README.md), [test report](test-report.md), [limitations](limitations.md) |

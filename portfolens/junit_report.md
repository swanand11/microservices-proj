# PortfoLens JUnit Test Report

**Run date:** 2026-12-04  
**Java:** OpenJDK 21.0.5  
**Maven:** 3.10.1  
**Scope:** JUnit tests in the Backend, Analytics, and Workflow Coordinator Java services. Kubernetes, Python pytest, and frontend checks are outside this report.

## Summary

| Service | Tests discovered | Passed | Failed | Errors | Skipped | Result |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Backend | 5 | 5 | 0 | 0 | 0 | Passed |
| Analytics | 5 | 5 | 0 | 0 | 0 | Passed |
| Workflow Coordinator | 9 | 9 | 0 | 0 | 0 | Passed |
| **Total** | **19** | **19** | **0** | **0** | **0** | **Passed** |

## Test Coverage

### Backend

- `GatewayAuthenticationTest`: public login and rejection of unauthenticated portfolio and transaction requests.
- `PortfolioTransactionOutboxTest`: trade outbox creation and idempotent retry; also verifies that an oversell is rejected without saving a transaction or outbox event.
- `OutboxPublisherTest`: a RabbitMQ send failure leaves the event unpublished and records a retry attempt and error.

### Analytics

- `TransactionEventConsumerTest`: duplicate transaction events are not stored again.
- `PortfolioAnalysisTest`: analysis returns a risk series and long-only allocations.
- `PortfolioMetricsCalculatorTest`: metric calculation with aligned returns, insufficient history, and undefined beta when benchmark returns have no variance.

### Workflow Coordinator

- `OperationJournalServiceTest`: idempotent workflow creation and conflicting key reuse.
- `RetryPolicyTest`: exponential delay and maximum delay.
- `SagaOrchestratorServiceTest`: successful transaction workflow and stable downstream idempotency key.
- `WorkflowRecoverySafetyTest`: stale workflow is flagged for controlled recovery without an unsafe downstream call.
- `WorkflowTransitionRulesTest`: valid and invalid state transitions.
- `WorkflowJournalPostgresIntegrationTest`: concurrent duplicate requests against an ephemeral PostgreSQL 16.14 database started with Testcontainers; passed.

## How to Reproduce

Run each Java service independently from the `portfolens/` directory:

```sh
cd backend && mvn clean test
cd ../analytics-service && mvn clean test
cd ../workflow-coordinator-service && mvn clean test
```

No Kubernetes cluster, RabbitMQ broker, or Supabase credentials are required. Docker must be available for the workflow PostgreSQL integration test; it ran successfully in this environment.

Surefire XML and text results are written to each service's `target/surefire-reports/` directory. These generated files are build artifacts; this Markdown file summarizes the run for the project report.

## Limitations

- These tests validate selected service behavior; they are not a full end-to-end test of running services or the Kubernetes failure demonstration.
- The Python Market Data pytest suite and frontend checks are intentionally excluded from this JUnit-only report.

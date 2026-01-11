# ResilientQueue | 2026-12-29
Lite runs Spring Boot 4 on Java 21 with private embedded PostgreSQL and ElasticMQ. Full targets Docker Compose. Bind locally and accept synthetic work only. Admin can submit, inspect, pause processing and redrive quarantined work. SQS ingress must tolerate duplicate messages and acknowledge only after commit.

## Acceptance
1. Persist UUID, tenant, priority, payload and due time. Reject malformed submissions. Duplicate UUID with changed content must conflict.
2. Within one tenant order ready jobs by descending priority then age. Rotate eligible tenants by least recent grant. Demonstrate bounded service under contention.
3. Every grant increments a persistent fence. Expiry, retry and redrive invalidate stale writers. Bounded exponential jitter and an attempt limit isolate poison jobs.
4. Delivery is at least once. Only a local PostgreSQL effect keyed by job ID and committed with completion is exactly once. Race consumers, interrupt transactions and restart storage. No promise for external side effects.
5. Inspect both themes and keyboard workflow. Measure populated grant latency and record raw percentiles. Test offline launch, corruption, failure recovery and deterministic source packaging from a Unicode path.
## Self-review
Serialize grants with a transaction advisory lock to keep fairness auditable. This limits throughput. Use database time for lease validity and row locks for completion. Fail closed on storage errors. Never reset a broken cluster automatically. Limit local API access and avoid payload logging.

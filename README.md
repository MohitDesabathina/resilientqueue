# ResilientQueue

A Java worker queue gives tenants turns, leases jobs and rejects late completions from expired workers. Inspect a failed job through retry, quarantine and redelivery to see how the database protects the final word count.

[Implementation](src/main/java/local/queue/QueueStore.java) · [Tests](src/test/java/local/queue/DiagnosticsTest.java) · [Architecture](ARCHITECTURE.md) · [Benchmark](BENCHMARK.md) · [CI runs](https://github.com/MohitDesabathina/resilientqueue/actions/workflows/ci.yml)

[Regression test](https://github.com/MohitDesabathina/resilientqueue/blob/18577b6daeb722e54351c313dd15694f042748ca/src/test/java/local/queue/DiagnosticsTest.java#L67) · Follow how a waiting job gains priority while the scheduler preserves turns across tenants.

> **Project history.** Published on GitHub in December 2026. The commit history includes reconstructed milestones. [Development notes](STATUS.md) explain the dates and the scope of the tests.

Local synthetic word-count queue. After durable ingestion, a worker can receive the same job more than once. Only the PostgreSQL word count effect is exactly once per successful job ID. Use an isolated single-user workstation. Loopback services are unauthenticated and PostgreSQL trusts local clients.

## Windows x64
Set JAVA_HOME to Temurin 21.0.13.1+2 or place that JDK under .runtime/jdk. In a command prompt run setup.bat, then run.bat. Open http://127.0.0.1 using the port printed by Tomcat. Stop with Ctrl+C. For offline setup copy .runtime/m.zip and the locked files in .runtime/repo to the same relative paths, then use setup.bat offline. Cache integrity failures require a fresh verified copy. Never discard .runtime/data to fix a cache issue.

Use verify.bat fast for functional tests and verify.bat full for the populated benchmark too. Run pwsh -File release.ps1 with PowerShell 7 and Edge for an isolated offline build, launcher restart and source packaging. Add -Online to test cache acquisition. Private outputs stay under .release. Test clusters consume disk and are retained for inspection.

## macOS
Intel counterpart scripts are sh setup.sh, sh run.sh, sh verify.sh fast and sh verify.sh full. Offline option as above. Mac is not runtime-verified. Native Apple silicon binaries are not included. Windows launcher probe requires Edge. Docker mode is pending.

## Workflow
Submit a short sentence. Effective priority tops out at 9 within a tenant. Earlier due times break ties. Delay is in seconds. Pause blocks new leases. A payload starting with !fail injects a deterministic worker fault, so redriving it will fail again. Redrive resets attempts and preserves fence history. The table shows the newest 100 jobs.
External local clients can POST /api/jobs with Content-Type application/json and X-Queue set to local, or send the same JSON to the displayed ElasticMQ URL.

    {"id":"24e78715-e1bb-47ef-a424-b470b8be7e5f","tenant":"lab","body":"count these words","priority":4,"delaySeconds":0}

GET /api returns status. POST /api/pause/true, /api/pause/false and /api/redrive/{id} require the same custom header. A repeated identical request reports created=false. Conflicting reuse returns 409. ElasticMQ is volatile until ingestion. Do not submit confidential text.

## Dispatch controls and tenant queues
Open Queue overview to pause dispatch, inspect tenant pressure, filter by state and export the visible page without job bodies. Search applies to the current page. Priority increases by one per 30 eligible seconds up to 9. Jobs beginning with !fail exercise retry and quarantine. The confirmation dialog sends expectedFence to POST /api/redrive/{id}. A 409 means refresh and inspect again. GET /api supports tenant, state, offset and limit (1–100). Pressure covers the entire queue. Counters reset at restart. Send all five job fields with integer priority and delaySeconds. Retry an uncertain submission with the same UUID and content. Run verify.bat full and powershell -NoProfile -ExecutionPolicy Bypass -File probe.ps1 -Capture target for isolated Windows checks.

# Claim latency

The [CI workflow](.github/workflows/ci.yml) measures the following operation on a shared GitHub runner.

**Claim a queued job including connection and commit** · 200 samples from `target/grant.csv`.

Open a successful [workflow run](https://github.com/MohitDesabathina/resilientqueue/actions/workflows/ci.yml) to see p50, p95 and p99 in milliseconds. The summary sorts nanoseconds and takes one-based rank `ceil(n × p / 100)`. The measurement step also prints the numeric samples in its log. Timing varies with runner load. The check validates the sample count and format, without a latency threshold.

## Historical workstation results

The original raw files are unavailable in this checkout. The figures below describe a separate run and cannot be verified from the new CI timings.

Windows x64, Intel Core i5-12500T, Temurin 21.0.13.1+2, embedded PostgreSQL 14.25 with fsync enabled. StoreTest.benchmark seeds 10,000 ready 40-word jobs over 50 tenants and 10 priorities. One client, no pool, 20 warmups then 200 claims, separate successful resolution between samples. Wall time includes JDBC connection and commit. Nearest rank p50 59.7231 ms, p95 88.5746 ms, p99 167.2052 ms. New runs write `target/grant.csv` in ns. This is not the HTTP or pooled worker latency. The worker sleeps 500 ms between jobs. No throughput SLA.

## Reproduce locally

After setup, run `verify.bat full` in the project root on Windows. The CSV is generated locally. The original run’s `evidence/grant.csv` is absent from this checkout, so the reported figures are historical and cannot be recomputed from the repository alone. To check a new run, sort the nanoseconds, select one-based ranks `ceil(n × p / 100)` for p = 50, 95 and 99, and divide by 1,000,000 for milliseconds.

# Development notes

GitHub records December 30, 2026 (UTC) as the creation date of this repository. Earlier commit dates include reconstructed milestones and cannot establish the original development timeline. For example, the [version of SPEC.md recorded on 2026-01-11](https://github.com/MohitDesabathina/resilientqueue/blob/1233f7013265d1bb5d3e6eee58585eeb86c517d3/SPEC.md) contains a reference to 2026-12-29.

Earlier work logs refer to “Agent 2.” The [documentation change](https://github.com/MohitDesabathina/resilientqueue/commit/1ccbd5d1bf2e1a24a1ec33b972114ba0012b2f3d) preserves the original wording in its diff. That label does not identify the author of individual code changes.

OpenAI Codex assisted with documentation and CI configuration. See the [workflow](.github/workflows/ci.yml) for the checks it runs and [GitHub Actions](https://github.com/MohitDesabathina/resilientqueue/actions/workflows/ci.yml) for results by commit. The [benchmark notes](BENCHMARK.md) describe the available measurements.

## Historical log

The entries below retain the original build notes. Pending tasks, local paths and packaging results reflect those runs. Some referenced files are outside this repository. Follow the [README](README.md) for current instructions.

# Implementing | 39. Requirements inspected. New application. Tests NOT RUN. Next build queue transactions.
Maven 3.9.11 -B -ntp test with app-local repo, exit 0 in 27.831 s. StoreTest 7/7 incl restart, fencing, contention and rollback. Private evidence/store.log. Next verify HTTP and SQS.
Offline Maven -o test -Dtest=StoreTest#sqs exit 0, 1/1 in 16.526 s. evidence/sqs.log. UI and launcher added. Next probe packaged server.
probe.ps1 initial exit 1 from blank process exit code. Fixed via ProcessStartInfo and isolated DB. Rerun exit 0, run.bat twice exits 0 in 16.159 and 9.902 s. HTTP verified 3 words after restart. Inspected evidence/light.png and dark.png. Increased placeholder contrast afterwards. Next benchmark and lock setup.
Maven -Dfull=true verify exit 0, 11/11 in 48.344 s including locks and benchmark, evidence/full.log and grant.csv. Next exercise setup and verify wrappers.
Offline setup.bat exit 0 verified 892 entries. Clean export fe22c46 failed Windows PowerShell 5 path length copying PostgreSQL jar. Correction 1 use pwsh 7.
7b33b61 setup offline exit 0 15.170s, fast exit 1 14.609s initdb invalid UTF8 byte 0xe9. Correction 2 use verified same-directory NTFS short path for native PostgreSQL only. See .release/7b33b61/fast.log.
Clean online setup exit 0 in 36.073s .release/onlineA. Missing and modified javax.inject fixtures both rejected exit 1 in .release/badCache. OSV batch evidence/osv.csv 289 rows, four flagged. 983b986 setup 14.630s fast 30.741s 10 passed 1 benchmark skipped full 66.381s 11 passed launcher 31.258s all exit 0. Source stable. ZIP failed setting timestamp after opening. Correction 3 set before writing.
Windows Lite release pwsh -File release.ps1 exit 0 .release/55d799c. Offline setup 16.901s fast 29.483s 10 passed 1 skipped full 92.307s 11 passed launcher 36.972s two exits 0. Manifest SHA256 511D65D02B9D9FEBC99B5E04317439CB032855D18ED3BB6788FD50EC194663AA. Both ZIPs SHA256 059CACD7433F92E15C4F844B10451C53A8EA063F63FFA7F6C7D272435D644177. node ../../.tools-reverse/keyboard.cjs exit 0 Tab and Space 7 focus checks and 2-word submission, .release/keyboard2.log. Raw Enter probe failed to toggle. Next transactional crash check.

## VERIFYING | Windows Lite self-review only
java @.release/recovery.args exit 0 on copied release classes. First invocation failed on Unicode in Java argfile. Retest with byte-identical classes in target/recovery-app passed. See .release/recovery.log and ../../.tools-reverse/Recovery39.java. Child JDBC writer halted itself with exit 77 before commit, transaction rolled back and retry succeeded. Bogus PG_VERSION refused without replacing it. Neither power loss nor live page corruption tested.
Independent review should extract .release/55d799c/source-1.zip, verify hash above and compare each file against before.sha256. Run clean setup, verify fast/full and restart probe. Score against definition of done, record every finding and verify the OSV cache findings. No audit yet. Only this status log changed after packaging. Docker absent and full Docker profile outstanding. Mac not runtime-verified. Short filename support required on Windows for Unicode.
Release driver passed offline as individual letters. 55d799c cached artifacts verified but offline flag unproven for that run. Supersede package after explicit array fix and argument validation.

## VERIFYING | superseding audit handoff
pwsh -File release.ps1 exit 0 .release/9cfaece. Explicit offline setup 54.682s, fast 88.103s under concurrent load 10 passed and benchmark skipped. Isolated verify.bat fast 44.594s exit 0 same coverage. Full 106.828s 11 passed. Launcher 47.455s two exits 0. All stages exit 0. Before/after manifest SHA256 73B99BC5EB3E6355C77FFB20F013259D0F34D5BC1BC8C9541D36C762C2D9E06E. Both ZIPs SHA256 58F1D03F21ABCDF8EC0E739DCD920EDB70C1083DBF8972E84783E6B5CFC82EE2. Use this archive instead of 55d799c. All other limitations stand.
The original ZIPs and TRANSFER.sha256 predate these changes.

# Exact candidate four-hour acceptance

2026-12-20, [job 156086531641](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50585104219/job/156086531641). Candidate `7eb26fa4e75af67978d02162103b288efffe5853`, exact ZIP 22,043,158 bytes, SHA-256 `a37a889eb94e56087dbbe589da5819c2e93438fecfb842a0f1bde49d173945c6`. Ant and Java 27 build, compressed CRC verified.

Measured workload 14,410 seconds; 1,440 successful repeated login sessions, zero failed. Before shutdown GameServer/LoginServer clean gate: WARNING=0, SEVERE=0, workload exit 0. Festival runner observed before stop. Shutdown persistence reported no error; MariaDB restore exactly matched the isolated initial dump. Final workflow `EXACT_CANDIDATE_14400S_SOAK_STOP_AND_DB_RESTORE_PASS`, exit 0. Metrics artifact 17358177441. GitHub Actions emitted an unrelated deprecated Node runtime notice while uploading metrics; it is not a server warning.

This records the soak/shutdown gate only. It is not proof of high concurrency, Windows graphical gameplay acceptance, all no-Haste professions, or other remaining release gates. No final release published from this result alone.

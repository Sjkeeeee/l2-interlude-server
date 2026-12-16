# Native Windows evidence (separate artifacts)

- [Clean installation run 49557464476](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/49557464476):
  PR №61, Windows Server 2022, native setup, 101 tables after MariaDB restart.
- [Windows backup smoke run 49563675114](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/49563675114):
  dedicated test branch №59+61, native CMD/PowerShell, nonempty dump, 102
  tables including a disposable fixture, previous dump unchanged on outage.
- Neither run installs or plays the exact ZIP whose SHA-256 starts with
  `a5e50eac`. Neither supplies the missing real-player walkthrough.

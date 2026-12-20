# Stage 12.1 regression fixtures

Build with Java 27 and Ant from the repository root:

```bash
ant -f L2J_Mobius_CT_0_Interlude/build.xml jar
classes="$(mktemp -d)"
javac --release 27 -cp 'build/dist/libs/*' -d "$classes" tools/qa/stage12/RetailBoatDockProbe121.java
java -cp "$classes:build/dist/libs/*" RetailBoatDockProbe121 candidate
rm -r "$classes"
```

The dock probe requires no database, starts no game server, and touches only an
ephemeral manager instance. It checks all three declared ports, independent
release of Rune, and that no dock stays busy afterwards. On the released r2
base, use mode `baseline` to reproduce the known absent Rune lock; the regression
must pass in mode `candidate`. This is not a timed voyage or a client simulation.

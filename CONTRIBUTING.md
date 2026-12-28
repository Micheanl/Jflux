# Contributing

Use a JDK 25 installation and the checked-in Gradle wrapper.
Run the tests and both example paths before submitting changes.

```bash
./gradlew clean build
bash scripts/compatibility.sh 25
```

For the full offline compatibility matrix, also set `JAVA_HOME_8_X64`,
`JAVA_HOME_17_X64` and `JAVA_HOME_21_X64` to matching runtime directories.
Then run `bash scripts/compatibility.sh 8 17 21 25`. Each target runs with
debug information enabled and disabled. The script compares the original
and patched behavior with an independent model.

For a new marker, include a successful transformation and a rejection test.
Check overload selection, evaluation count and ambiguous matches. Keep
optional dependencies in [benchmarks](benchmarks/README.md). For performance
changes, include the JVM version, workload and variation between forks.

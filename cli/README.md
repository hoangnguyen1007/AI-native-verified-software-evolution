# evo CLI

Terminal command palette and scriptable CLI for Evo.

## Build & Launch

From the repository root (JDK 21 required):

```powershell
.\mvnw.cmd -B -ntp -pl .,cli -am package -DskipTests
.\evo.cmd --lang vi
```

On POSIX shells:

```sh
./mvnw -B -ntp -pl .,cli -am package -DskipTests
./evo --lang en
```

## Common Commands

```powershell
.\evo.cmd scan . --repo https://example.org/team/application.git
.\evo.cmd show
.\evo.cmd find Controller
.\evo.cmd deps 1
.\evo.cmd impact 1 --depth 3
.\evo.cmd check architecture.yaml
.\evo.cmd findings
.\evo.cmd score
.\evo.cmd export sarif -o findings.sarif
```

Use `.\evo.cmd help` or `.\evo.cmd <command> --help` for full options.

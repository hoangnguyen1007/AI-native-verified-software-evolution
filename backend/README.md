# Backend Workbench API & Web Server

Spring-free HTTP workbench server, asynchronous analysis job orchestration, Graph-RAG/MCP (`POST /mcp`), and isolated multi-JDK repair verification.

## Build & Run

From the repository root (JDK 21 required):

```powershell
.\mvnw.cmd -B -ntp -pl .,backend -am package -DskipTests
java -Xms512m -Xmx4g -jar backend/target/evo-workbench.jar --online
```

Open `http://127.0.0.1:8080`.

### Common Options

- `--online` — enables Online Web App mode (disables local filesystem checkouts, reads public/authenticated Git repositories passively with `--build=off`).
- `--host <addr>` / `--port <port>` — bind address and port (default `0.0.0.0:8080` in `--online` mode, or `127.0.0.1:8080` for local launches).
- `--state-dir <dir>` — persistent SQLite/CAS storage directory (default `.evo-online`).
- `-Devo.workbench.buildMode=off` — enforces passive analysis without executing target repository builds.
- `EVO_PROJECTION_PROFILE=strict|dfd-export` — switches between direct source-evidenced edges (`strict`) and derived DFD projection edges (`dfd-export`).

The packaged OpenAPI specification is located at [src/main/resources/api/openapi.yaml](src/main/resources/api/openapi.yaml).

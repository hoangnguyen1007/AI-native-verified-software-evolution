# Evo — Deterministic Software Architecture Intelligence & Verified Evolution

**Evo** analyzes Java/Spring and polyglot repositories passively (`--build=off`) into deterministic, SHA-256 content-addressed Software Knowledge Graphs (SKGs), verifies conditional Spring Boot configurations via SAT/Projected `#SAT`, and validates automated refactorings inside isolated multi-JDK containers.

## Core Capabilities

- **Passive Multi-Language Analysis:** `SYNTAX_FAST`, `TOPOLOGY_FAST`, and `FULL` modes combining JavaParser 3.28.2, ASM bytecode inspection, and Tree-sitter (16 languages) without running untrusted target builds on the host.
- **Conditional Spring Reasoning:** Models `MUST`/`MAY`/`NEVER`/`UNKNOWN` bean truth using Cone-of-Influence (COI) slicing, Pseudo-Boolean CDCL, and Projected `#SAT` (`d-DNNF`), plus Spring Data REST / MVC route recovery.
- **Epistemic Separation & Replay:** Keeps `strict` source-evidenced graphs separate from `dfd-export` projections, preserves typed capability gaps (`PARTIAL`/`UNKNOWN`), and guarantees bit-identical SHA-256 replay.
- **Web Workbench & MCP (`2025-11-25`):** Browser workbench (`backend/src/main/resources/web/`), Architecture Chat / Graph-RAG (`ADVISORY_UNVERIFIED` quarantine), OASIS SARIF 2.1.0 export, and Streamable HTTP MCP (`/mcp`, 28 tools, 8 resources, 3 prompts).
- **Isolated Multi-JDK Repair Verification:** 30 deterministic OpenRewrite/AST recipes and 4-gate verification (`Compile & Test (+ JaCoCo coverage)`, `Spring Preservation`, `AST Purity`, `QMOOD/SCC + Behavioral Diff`, with optional `Negative Control`) in networkless containers (JDK 8/11/17/21).

## Project Structure

| Module | Role |
|---|---|
| `analyzer` | Core contracts, canonical identities, Spring condition/route/SAT engines, SKG queries & assessment v2 |
| `analyzer-maven` | Passive Maven model & classpath resolution |
| `analyzer-filesystem` | Content-addressed snapshot acquisition & `EVOGBIN2` storage |
| `analyzer-execution` | Isolated Docker/sandbox execution adapters & multi-JDK runners |
| `analyzer-javaparser` | Java 21 semantic frontend & incremental cache |
| `analyzer-treesitter` | Polyglot syntax indexing across 16 languages |
| `backend` | Online Web Workbench server, job orchestration, Graph-RAG, MCP & repair pipeline |
| `cli` | Terminal command palette (`evo`) |
| `benchmarks` | Reproducible accuracy, runtime, 3-way timing & anti-overfitting evaluation suites |

## Quick Start

### Prerequisites

- **JDK 21** (`JAVA_HOME` pointing to JDK 21)
- **Docker** (optional, for containerized deployment and isolated multi-JDK repair sandboxes)

### Option 1: Docker Compose (Passive Online Web Workbench)

```bash
docker compose up -d --build
```

Open `http://127.0.0.1:8080`. (Runs the passive web workbench in an isolated container; use Option 2 on a host with Docker if you need isolated multi-JDK container repair verification.)

### Option 2: Standalone Workbench JAR

```powershell
.\mvnw.cmd -B -ntp -pl .,backend -am package -DskipTests
java -Xms512m -Xmx4g -jar backend/target/evo-workbench.jar --online
```

On Linux/macOS, replace `.\mvnw.cmd` with `./mvnw`.

### Option 3: CLI

```powershell
.\mvnw.cmd -B -ntp -pl .,cli -am package -DskipTests
.\evo.cmd --lang vi
```

## Verification

Run Java module tests:

```powershell
.\mvnw.cmd -B -ntp -Pfast-tests test
```

Run Web UI checks (Node.js):

```powershell
node --test backend/src/test/js/*.test.cjs
```

Run benchmark integrity & anti-overfitting checks:

```powershell
python benchmarks/e0-publication-suite/anti_overfitting_audit.py
python -m unittest discover -s benchmarks/e0-publication-suite -p "test_*.py"
```

## License

See [LICENSE](LICENSE).

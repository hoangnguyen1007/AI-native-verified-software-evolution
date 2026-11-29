# Evo Workbench — FSE 2027 Tool Demonstrations Artifact

**Target Venue:** FSE 2027 Tool Demonstrations (`26/01/2027`, Zero-Overlap Boundary)  
**Primary Product Surface:** Online Web App Workbench (`evo-workbench-online:latest`, `backend/target/evo-workbench.jar`, Vanilla HTML/CSS/JS + Cytoscape + Lucian UI, Streamable HTTP MCP `2025-11-25`).

> **Zero-Overlap Boundary:** This artifact demonstrates the turnkey Online Workbench UX, epistemic profile switching, Streamable HTTP MCP `2025-11-25` onboarding, SARIF 2.1.0 CI integration, and host-safe isolated multi-JDK repair verification (`I1–I6`). Core formal proofs and multi-benchmark statistical evaluations remain in Research Papers #1–#3.

---

## 1. Turnkey Launch (1 Command)

### Option A — Docker Compose (Recommended)

```bash
docker compose up -d
```

Open **`http://127.0.0.1:8080`** in any modern browser.

### Option B — Standalone Docker Run

```bash
docker run -d --name evo-workbench-online -p 127.0.0.1:8080:8080 -e EVO_ONLINE_MODE=true evo-workbench-online:latest
```

### Option C — Standalone Shaded JAR

```bash
java -Xms512m -Xmx4g -jar backend/target/evo-workbench.jar --online
```

---

## 2. Live 4-Minute Walkthrough (`fixture-spring-demo/`)

A self-contained passive Spring Boot + Spring 7 `BeanRegistrar` + JSpecify 1.0 fixture is bundled in [fixture-spring-demo](fixture-spring-demo/pom.xml):

1. **Host-Safe Passive Acquisition (`--build=off` / `EVO_ONLINE_MODE=true`):** Target builds never execute on the host; `--online` rejects local filesystem checkouts with `403 LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE`.
2. **Epistemic Profile Switcher (`strict` vs `dfd-export`) & SARIF 2.1.0:** Submit paired passive jobs preserving SHA-256 snapshot identity and export OASIS SARIF `2.1.0` via `/api/v1/analysis/jobs/{id}/sarif`.
3. **Architecture Health v2 & Conditional Spring Reasoning:** Inspect 7-dimension Health Score v2, Leiden/Tarjan communities, **7** built-in metadata consistency rules (including Spring 7 `BeanRegistrar` and JSpecify `@NullMarked` / `@Nullable` DI checks), and exact `$E$-before-$Y$` Projected `#SAT` witnesses (`MUST`/`MAY`/`NEVER`/`UNKNOWN`).
4. **Streamable HTTP MCP (`POST /mcp`, `2025-11-25`) & Pre-Edit Config Gate:** Connect IDE agents to **`28` read-only tools**, **`8` `evo://` resources**, and **`3` workflow prompts** with live `GET /mcp` SSE notifications, `403 FORBIDDEN_ORIGIN`, secret redaction, `spring_truth_regions`, and `pre_edit_config_gate`.
5. **SKG-RTS Repair Studio (`22` Built-In Recipes + Isolated Multi-JDK Sandbox):** Inspect deterministic AST/OpenRewrite `8.87.7` recipes (`16` DI + `6` compound OO refactorings) and 4-Gate verification (`Compile&Test`, `JaCoCo`, `AST Purity`, `Negative Control`) inside `--network=none --read-only --cap-drop=ALL` multi-JDK (`8/11/17/21`) containers.

---

## 3. One-Command Automated Verification

Verify all 5 live walkthrough steps end-to-end against `backend/target/evo-workbench.jar` + the bundled fixture:

```bash
python docs/fse-2027-tool-demo/verify-demo.py --mode jar --jar backend/target/evo-workbench.jar
```

Verify `--online` security enforcement + MCP `28/8/3` parity against the JAR or Docker container:

```bash
python docs/fse-2027-tool-demo/verify-demo.py --mode jar-online --jar backend/target/evo-workbench.jar
python docs/fse-2027-tool-demo/verify-demo.py --mode docker
```

Assemble the reproducible Zenodo artifact `.zip` and `SHA256SUMS.txt` into `backend/target/fse-2027-artifact/`:

```bash
python docs/fse-2027-tool-demo/package-artifact.py
```

---

## 4. Paper Draft (`M1` — FSE 2027 Tool Demo) & Supporting Artifact Files

- ACM `sigconf` `4+1`-page draft + Appendix: [main.tex](paper/main.tex) + [references.bib](paper/references.bib) (`24` verified references)
- Detailed Walkthrough & Storyboard: [WALKTHROUGH_APPENDIX.md](WALKTHROUGH_APPENDIX.md), [SCREENCAST_SCRIPT.md](SCREENCAST_SCRIPT.md)
- Artifact Evaluation Guide & Unit Tests: [ARTIFACT_EVALUATION.md](ARTIFACT_EVALUATION.md), [test_verify_demo.py](test_verify_demo.py)

## 5. Related Documentation

- [MCP Ecosystem Quickstart](../mcp-quickstart.md)
- [CI/CD Integration Guide](../ci-integration.md)
- [Captured-Repository Repair Contract](../architecture/captured-repository-repair.md)
- [Current State](../current-state.md)

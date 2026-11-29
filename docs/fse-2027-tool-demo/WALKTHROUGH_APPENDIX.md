# Mandatory Walkthrough Appendix — FSE 2027 Evo Workbench Demo

This appendix provides the step-by-step commands, expected outputs, and verification checks corresponding to Table II / Appendix A of the FSE 2027 Tool Demonstrations submission ([paper/main.tex](paper/main.tex)). Every step can be replayed interactively or executed automatically via `python docs/fse-2027-tool-demo/verify-demo.py --mode jar --jar backend/target/evo-workbench.jar`.

---

## Step 1 — Turnkey Launch & Origin Security Guard (`0:00–0:45`)

- **Interactive Command (`jar` on bundled fixture):**
  ```powershell
  java -Xmx1g -jar backend/target/evo-workbench.jar docs/fse-2027-tool-demo/fixture-spring-demo https://example.test/fse2027-demo.git "$env:JAVA_HOME" 21 "$env:TEMP\evo-m2" "$env:TEMP\evo-state" --host 127.0.0.1 --port 8080
  ```
- **Online Host-Safe Mode (`--online`):**
  ```bash
  docker compose up -d
  ```
- **Checks:**
  - `GET http://127.0.0.1:8080/api/v1/health` returns `200 OK` with `"status": "ok"` and `"mcpProtocolVersion": "2025-11-25"`.
  - `GET http://127.0.0.1:8080/api/v1` confirms `"repairRecipeCount": 22`.
  - In online mode (`--online`), `POST /api/v1/analysis/connections` with a local host path fails closed with HTTP `403` and `"code": "LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE"`.

## Step 2 — Passive Epistemic Profile Switching & SARIF 2.1.0 Export (`0:45–1:40`)

1. Retrieve configured setup ID via `GET /api/v1/analysis/setups`.
2. Launch two passive (`--build=off`) `POST /api/v1/analysis/jobs` runs over `fixture-spring-demo`:
   - `projectionProfile: "strict"` (canonical compiler/syntax/Spring facts only)
   - `projectionProfile: "dfd-export"` (adds derived DFD edges under `DERIVED_DFD_POLICY`)
3. Verify identical deterministic `result.snapshot` SHA-256 identity across both profiles (`I2`).
4. Fetch `GET /api/v1/analysis/jobs/{jobId}/sarif` and verify OASIS SARIF `2.1.0` JSON (`runs[0]`).

## Step 3 — Conditional Spring SAT, Spring 7 `BeanRegistrar`, JSpecify 1.0 & MCP `2025-11-25` (`1:40–2:35`)

1. Initialize an MCP `2025-11-25` session at `POST /mcp` with trusted loopback `Origin`:
   - Verify **untrusted** `Origin: https://evil.example` is rejected with `403 FORBIDDEN_ORIGIN`.
   - Verify `tools/list` returns **28** read-only tools, `resources/list` returns **8** `evo://` resources, and `prompts/list` returns **3** workflow prompts.
2. Invoke `resources/read` (`evo://schema`) and `tools/call` (`spring_truth_regions` with the `strict` graph digest) to inspect conditional `@Bean` truth (`MAY` with minimal witness `routing.fallback.enabled=true`) and JSpecify `@NullMarked` / `@Nullable` diagnostics alongside `DemoBeanRegistrar`.

## Step 4 — Pre-Edit Config Triage Gate (`2:35–3:20`)

1. Invoke `tools/call` `pre_edit_config_gate` with `taskPrompt: "Disable nullable fallback gateway via routing.fallback.enabled property"`.
2. Observe structured classification flagging config-level resolution (`routing.fallback.enabled`) prior to editing Java source code.

## Step 5 — SKG-RTS Multi-JDK Repair Studio & Closed Gap Reporting (`3:20–4:00`)

1. Inspect `GET /api/v1/analysis/jobs/{jobId}/coverage` verifying closed-denominator gap accounting (`I3`, missing offline JARs never hidden or rewarded in Health Score v2).
2. Inspect the `SKG-RTS Repair Studio` recipe inventory (**22** built-in deterministic OpenRewrite/AST recipes) and `repair_options` MCP tool schema ready for Tier-1/Tier-2 isolated multi-JDK (`8/11/17/21`) certification.

# 4-Minute Video Screencast Script & Storyboard (`U6.1`)

- **Target Duration:** `4:00` (`1080p60`, clean audio narration + live Web Workbench & terminal capture)
- **Public Archival Target:** Zenodo / companion release alongside artifact bundle (`backend/target/fse-2027-artifact/`)

| Segment | Narration Focus | On-Screen Visuals |
|---|---|---|
| **0:00–0:45** | Problem statement: host RCE from untrusted Maven/Gradle builds, flattened Spring profiles, and hollow AI patches; introduce **Evo Workbench** (`--build=off`, `I1–I6`). | Terminal: `docker compose up -d` -> Browser `http://127.0.0.1:8080` showing online security banner + attempt to submit local path rejected with `403 LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE`. |
| **0:45–1:40** | Live analysis of `fixture-spring-demo` under `strict` vs `dfd-export`; highlight SHA-256 snapshot parity and independent Confidence vs Coverage. | Web UI Jobs panel + Epistemic Profile toggle + `/sarif` SARIF 2.1.0 JSON drawer. |
| **1:40–2:35** | Deep dive into Spring conditional truth (`MUST/MAY/NEVER/UNKNOWN`), JSpecify Rule 7 (`@Nullable @Bean` -> `@NullMarked`), Spring 7 `BeanRegistrar`, and Proxy Trap inspector. | Web UI Spring Inspector highlighting `routing.fallback.enabled=true` witness + Cytoscape call/DI graph + `DemoBeanRegistrar` `@Profile("audit")`. |
| **2:35–3:20** | IDE AI Agent integration over Streamable HTTP MCP (`2025-11-25`, **28** tools / **8** resources / **3** prompts) and `pre_edit_config_gate`. | IDE / terminal calling `POST /mcp` (`spring_truth_regions`, `pre_edit_config_gate`) + live `403 FORBIDDEN_ORIGIN` check + OAuth `.well-known` metadata. |
| **3:20–4:00** | SKG-RTS Repair Studio: **22** deterministic OpenRewrite recipes vs quarantined LLM patches rejected by AST Purity / QMOOD before 4-Gate Multi-JDK (`8/11/17/21`) certification. | Web UI SKG-RTS Repair Studio unified diff preview + 4-Gate Certification status badges (`Compile&Test + JaCoCo`, `AST Purity`, `Negative Control`). |

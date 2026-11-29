# Artifact Evaluation Guide — FSE 2027 Tool Demonstrations

Target badges under ACM SIGSOFT Empirical Standards: **Artifacts Evaluated — Functional**, **Artifacts Evaluated — Reusable**, and **Artifacts Available** (archived on Zenodo via `package-artifact.py`).

## 1. Self-Contained Packaging (`package-artifact.py`)

Run from repository root to assemble a clean, self-contained bundle with SHA-256 manifest in `backend/target/fse-2027-artifact/` (outside Git per `I6`):

```bash
python docs/fse-2027-tool-demo/package-artifact.py
```

Included contents:
- `fixture-spring-demo/` (passive Spring Boot + Spring 7 `BeanRegistrar` + JSpecify 1.0 showcase repo)
- `verify-demo.py` + `test_verify_demo.py` (5-step automated end-to-end verification + unit tests)
- `README.md`, `WALKTHROUGH_APPENDIX.md`, `SCREENCAST_SCRIPT.md`, `ARTIFACT_EVALUATION.md`
- `paper/main.tex` & `paper/references.bib` (4+1 page ACM `sigconf` source)
- `CITATION.txt` (Zenodo release metadata template) & `SHA256SUMS.txt`

## 2. Functional & Reusable Verification Checklist

1. **Zero Host Side Effects (`I1`):** `verify-demo.py --mode jar` writes only to an ephemeral `tempfile.TemporaryDirectory`, removes it on exit, and never executes target project Maven/Gradle builds on the host (`--build=off`).
2. **One-Command Verification:**
   ```bash
   python docs/fse-2027-tool-demo/verify-demo.py --mode jar --jar backend/target/evo-workbench.jar
   python docs/fse-2027-tool-demo/verify-demo.py --mode jar-online --jar backend/target/evo-workbench.jar
   ```
3. **BibTeX / LaTeX Integrity Check:**
   ```bash
   python -m unittest discover -s docs/fse-2027-tool-demo -p "test_*.py" -v
   ```
4. **Online Container Smoke (`--mode docker`):** Requires Docker with `evo-workbench-online:latest` built locally (`docker compose up -d` or `verify-demo.py --mode docker`).

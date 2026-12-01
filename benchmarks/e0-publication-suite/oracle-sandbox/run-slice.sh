#!/usr/bin/env bash
set -euo pipefail

INPUT_DIR="${1:-/input}"
OUTPUT_DIR="${2:-/output}"

mkdir -p /work/home /work/slice "${OUTPUT_DIR}"
cp -R "${INPUT_DIR}/." /work/slice/

if [[ -d "/m2-cache" ]]; then
  M2_REPO="/m2-cache"
else
  M2_REPO="/work/.m2"
  mkdir -p "${M2_REPO}"
fi

cd /work/slice
set +e
mvn -o -B -ntp \
  -Duser.home=/work/home \
  -Djava.io.tmpdir=/tmp \
  -Dmaven.repo.local="${M2_REPO}" \
  test > /work/mvn.log 2>&1
MVN_EXIT=$?
set -e

python3 -c '
import pathlib, sys
log = pathlib.Path("/work/mvn.log").read_text(encoding="utf-8", errors="replace")
out = []
prefix = "EVO_ORACLE_WORLD_RESULT="
for line in log.splitlines():
    idx = line.find(prefix)
    if idx != -1:
        out.append(line[idx + len(prefix):].strip())
pathlib.Path(sys.argv[1]).write_text("\n".join(out) + ("\n" if out else ""), encoding="utf-8")
' "${OUTPUT_DIR}/results.jsonl" 2>/dev/null || \
  sed -n 's/^.*EVO_ORACLE_WORLD_RESULT=//p' /work/mvn.log > "${OUTPUT_DIR}/results.jsonl"

if [[ ${MVN_EXIT} -ne 0 && ! -s "${OUTPUT_DIR}/results.jsonl" ]]; then
  {
    echo "mvn_exit=${MVN_EXIT}"
    tail -n 40 /work/mvn.log || true
  } > "${OUTPUT_DIR}/sandbox_error.txt"
  exit "${MVN_EXIT}"
fi

exit 0

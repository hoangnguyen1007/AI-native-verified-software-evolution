#!/bin/sh
set -eu
export PATH=/opt/maven/bin:/opt/gradle/bin:"$JAVA_HOME/bin":$PATH LC_ALL=C HOME=/work MAVEN_OPTS="-Xmx768m -XX:+TieredCompilation -XX:TieredStopAtLevel=1" GRADLE_OPTS="-Dorg.gradle.daemon=false -Xmx768m"
if [ ! -f /inputs/.evo-ctrl-nonce ]; then
  echo "MISSING_CTRL_NONCE" >&2
  exit 2
fi
_NONCE=$(tr -d ' \t\r\n' < /inputs/.evo-ctrl-nonce)
case "${_NONCE}" in
  ''|*[!a-f0-9]*)
    echo "INVALID_CTRL_NONCE" >&2
    exit 2
    ;;
esac
if [ "${#_NONCE}" -ne 32 ]; then
  echo "INVALID_CTRL_NONCE_LEN" >&2
  exit 2
fi
# Non-exported per-run control marker prefix (never exposed to target build/test env).
_EVO_P="EVO_CTRL_${_NONCE}:"
emit() {
  printf '%s%s\n' "${_EVO_P}" "$1"
}
emit_b64() {
  TAG="$1"
  FILE="$2"
  emit "${TAG}_BEGIN"
  base64 "${FILE}" | sed "s/^/${_EVO_P}${TAG}:/"
  emit "${TAG}_END"
}
cd /inputs
sha256sum -c manifest.sha256 >/dev/null
. /inputs/build-spec.env
emit "EVO_VM_INPUTS $(sha256sum /inputs/manifest.sha256 | cut -d ' ' -f 1)"
emit "EVO_VM_ISOLATION network=loopback-only disks=none"
emit "EVO_BUILD_TOOL ${EVO_BUILD_TOOL}"
mkdir -p /work/repo
cp -R /inputs/candidate/. /work/repo/
chmod -R u+rwX /work/repo 2>/dev/null || true
if [ -d /inputs/probes ]; then cp -R /inputs/probes/. /work/repo/; chmod -R u+rwX /work/repo 2>/dev/null || true; fi
BASE_BG_PID=""
: > /tmp/base-test.log
: > /tmp/base-test.exit
if [ "${EVO_BUILD_TOOL}" = "maven" ] && [ "${EVO_SKIP_TESTS:-false}" != "true" ] && [ "${EVO_BEHAVIORAL_DIFF:-false}" = "true" ] && [ -d /inputs/baseline ]; then
  mkdir -p /work/base-repo
  cp -R /inputs/baseline/. /work/base-repo/
  chmod -R u+rwX /work/base-repo 2>/dev/null || true
  if [ -d /inputs/probes ]; then cp -R /inputs/probes/. /work/base-repo/; chmod -R u+rwX /work/base-repo 2>/dev/null || true; fi
  BASE_M2_LOCAL="${EVO_M2_REPO_LOCAL:-/inputs/m2}"
  if [ "${BASE_M2_LOCAL}" = "/inputs/m2-ro" ] && [ ! -d /inputs/m2-ro ]; then BASE_M2_LOCAL="/inputs/m2"; fi
  BASE_MVN_ARGS="-o -B -ntp -T 1C -Dmaven.repo.local=${BASE_M2_LOCAL} -Duser.home=/work"
  if [ -n "${EVO_MVN_PL:-}" ]; then BASE_MVN_ARGS="${BASE_MVN_ARGS} -pl ${EVO_MVN_PL} -am"; fi
  BASE_MVN_TEST_ARGS="${BASE_MVN_ARGS} -DfailIfNoTests=false"
  if [ -n "${EVO_SELECTED_TESTS:-}" ]; then BASE_MVN_TEST_ARGS="${BASE_MVN_TEST_ARGS} -Dtest=${EVO_SELECTED_TESTS}"; fi
  (cd /work/base-repo && set +e && mvn ${BASE_MVN_TEST_ARGS} test > /tmp/base-test.log 2>&1; echo "$?" > /tmp/base-test.exit) &
  BASE_BG_PID=$!
fi
if [ "${EVO_BUILD_TOOL}" = "gradle" ] && [ -d /inputs/gradle-home ]; then
  mkdir -p /work/gradle-home
  cp -R /inputs/gradle-home/. /work/gradle-home/
  chmod -R u+rwX /work/gradle-home 2>/dev/null || true
fi
cd /work/repo
COMPILE_EXIT=1
TEST_EXIT=1
: > /tmp/compile.log
: > /tmp/test.log
if [ "${EVO_BUILD_TOOL}" = "gradle" ]; then
  GRADLE_ARGS="--offline --no-daemon -Dgradle.user.home=/work/gradle-home -Duser.home=/work"
  set +e; gradle ${GRADLE_ARGS} testClasses > /tmp/compile.log 2>&1; COMPILE_EXIT=$?; set -e
  emit "EVO_COMPILE_EXIT ${COMPILE_EXIT}"
  if [ "${COMPILE_EXIT}" -eq 0 ]; then
    emit "EVO_CHECK candidate.compile"
    if [ "${EVO_SKIP_TESTS:-false}" = "true" ]; then TEST_EXIT=0; emit "EVO_TESTS_SKIPPED true"
    else
      GRADLE_TEST_ARGS="${GRADLE_ARGS} test"
      if [ -n "${EVO_SELECTED_TESTS:-}" ]; then
        OLD_IFS="${IFS}"
        IFS=','
        set -f
        for pat in ${EVO_SELECTED_TESTS}; do
          if [ -n "${pat}" ]; then GRADLE_TEST_ARGS="${GRADLE_TEST_ARGS} --tests ${pat}"; fi
        done
        set +f
        IFS="${OLD_IFS}"
      fi
      set +e; gradle ${GRADLE_TEST_ARGS} > /tmp/test.log 2>&1; TEST_EXIT=$?; set -e
    fi
  fi
else
  M2_LOCAL="${EVO_M2_REPO_LOCAL:-/inputs/m2}"
  if [ "${M2_LOCAL}" = "/inputs/m2-ro" ] && [ ! -d /inputs/m2-ro ]; then M2_LOCAL="/inputs/m2"; fi
  MVN_ARGS="-o -B -ntp -T 1C -Dmaven.repo.local=${M2_LOCAL} -Duser.home=/work"
  if [ -n "${EVO_MVN_PL:-}" ]; then MVN_ARGS="${MVN_ARGS} -pl ${EVO_MVN_PL} -am"; fi
  if [ "${EVO_SKIP_TESTS:-false}" = "true" ]; then
    set +e; mvn ${MVN_ARGS} test-compile > /tmp/compile.log 2>&1; COMPILE_EXIT=$?; set -e
    emit "EVO_COMPILE_EXIT ${COMPILE_EXIT}"
    if [ "${COMPILE_EXIT}" -eq 0 ]; then
      emit "EVO_CHECK candidate.compile"
      TEST_EXIT=0
      emit "EVO_TESTS_SKIPPED true"
    fi
  else
    MVN_TEST_ARGS="${MVN_ARGS} -DfailIfNoTests=false"
    if [ -n "${EVO_SELECTED_TESTS:-}" ]; then MVN_TEST_ARGS="${MVN_TEST_ARGS} -Dtest=${EVO_SELECTED_TESTS}"; fi
    if [ "${EVO_COLLECT_JACOCO:-false}" = "true" ] && [ -f /opt/jacoco/jacocoagent.jar ]; then
      MVN_TEST_ARGS="${MVN_TEST_ARGS} -DargLine=-javaagent:/opt/jacoco/jacocoagent.jar=destfile=/work/jacoco.exec,append=true"
    fi
    set +e; mvn ${MVN_TEST_ARGS} test > /tmp/test.log 2>&1; MVN_EXIT=$?; set -e
    if [ "${MVN_EXIT}" -eq 0 ]; then
      COMPILE_EXIT=0
      TEST_EXIT=0
      emit "EVO_COMPILE_EXIT 0"
      emit "EVO_CHECK candidate.compile"
    elif grep -Eq 'COMPILATION ERROR|Failed to execute goal [^ ]*maven-compiler-plugin|Non-resolvable parent POM|Could not resolve dependencies|offline mode and the artifact' /tmp/test.log; then
      cp /tmp/test.log /tmp/compile.log
      COMPILE_EXIT="${MVN_EXIT}"
      TEST_EXIT=1
      emit "EVO_COMPILE_EXIT ${COMPILE_EXIT}"
    else
      COMPILE_EXIT=0
      TEST_EXIT="${MVN_EXIT}"
      emit "EVO_COMPILE_EXIT 0"
      emit "EVO_CHECK candidate.compile"
    fi
  fi
fi
emit "EVO_TEST_EXIT ${TEST_EXIT}"
if [ "${EVO_COLLECT_JACOCO:-false}" = "true" ] && [ "${EVO_SKIP_TESTS:-false}" != "true" ] && [ "${COMPILE_EXIT}" -eq 0 ]; then
  JACOCO_XML=""
  if [ "${EVO_BUILD_TOOL}" = "gradle" ]; then
    set +e; gradle --offline --no-daemon -Dgradle.user.home=/work/gradle-home -Duser.home=/work jacocoTestReport >/dev/null 2>&1; set -e
  else
    M2_LOCAL="${EVO_M2_REPO_LOCAL:-/inputs/m2}"
    if [ "${M2_LOCAL}" = "/inputs/m2-ro" ] && [ ! -d /inputs/m2-ro ]; then M2_LOCAL="/inputs/m2"; fi
    if [ -f /opt/jacoco/jacococli.jar ] && [ -s /work/jacoco.exec ]; then
      JACOCO_REPORT_ARGS=""
      for d in $(find /work/repo -type d -path '*/target/classes' 2>/dev/null | sort); do
        JACOCO_REPORT_ARGS="${JACOCO_REPORT_ARGS} --classfiles ${d}"
      done
      for s in $(find /work/repo -type d -path '*/src/main/java' 2>/dev/null | sort); do
        JACOCO_REPORT_ARGS="${JACOCO_REPORT_ARGS} --sourcefiles ${s}"
      done
      if [ -n "${JACOCO_REPORT_ARGS}" ]; then
        set +e; java -jar /opt/jacoco/jacococli.jar report /work/jacoco.exec ${JACOCO_REPORT_ARGS} --xml /work/jacoco.xml >/dev/null 2>&1; set -e
      fi
      if [ -s /work/jacoco.xml ]; then JACOCO_XML="/work/jacoco.xml"; fi
    fi
    if [ -z "${JACOCO_XML}" ] && find /work -name 'jacoco.exec' -print -quit 2>/dev/null | grep -q .; then
      set +e; mvn -o -B -ntp -Dmaven.repo.local="${M2_LOCAL}" -Duser.home=/work jacoco:report >/dev/null 2>&1; set -e
    fi
  fi
  if [ -z "${JACOCO_XML}" ]; then
    JACOCO_XML=$(find /work/repo -path '*/jacoco*/*.xml' -type f 2>/dev/null | sort | head -n 1 || true)
  fi
  if [ -n "${JACOCO_XML}" ] && [ -s "${JACOCO_XML}" ]; then
    emit_b64 "JACOCO_B64" "${JACOCO_XML}"
  fi
fi
java -cp /opt/census ClassDependencyCensus /work/repo /tmp/census.json /tmp/census.env /tmp/failures.json /tmp/fail-ids.txt
. /tmp/census.env
emit "EVO_TESTS run=${TESTS_RUN} failed=${TESTS_FAILED} errors=${TESTS_ERRORS}"
emit "EVO_CLASS_COUNT ${CLASS_COUNT}"
emit "EVO_CLASS_CENSUS ${CLASS_CENSUS_SHA256}"
if [ "${EVO_SKIP_TESTS:-false}" != "true" ] && [ "${COMPILE_EXIT}" -eq 0 ] && [ "${TEST_EXIT}" -eq 0 ] && [ "${TESTS_FAILED}" -eq 0 ] && [ "${TESTS_ERRORS}" -eq 0 ]; then
  emit "EVO_CHECK candidate.test"
fi
if [ "${EVO_SKIP_TESTS:-false}" != "true" ] && [ "${EVO_BEHAVIORAL_DIFF:-false}" = "true" ] && [ -d /inputs/baseline ]; then
  BASE_TEST_EXIT=1
  if [ -n "${BASE_BG_PID}" ]; then
    wait "${BASE_BG_PID}" 2>/dev/null || true
    BASE_TEST_EXIT=$(tr -d ' \t\r\n' < /tmp/base-test.exit 2>/dev/null || echo 1)
    case "${BASE_TEST_EXIT}" in ''|*[!0-9]*) BASE_TEST_EXIT=1 ;; esac
  else
    mkdir -p /work/base-repo
    cp -R /inputs/baseline/. /work/base-repo/
    chmod -R u+rwX /work/base-repo 2>/dev/null || true
    if [ -d /inputs/probes ]; then cp -R /inputs/probes/. /work/base-repo/; chmod -R u+rwX /work/base-repo 2>/dev/null || true; fi
    cd /work/base-repo
    : > /tmp/base-test.log
    if [ "${EVO_BUILD_TOOL}" = "gradle" ]; then
      BASE_GRADLE_ARGS="--offline --no-daemon -Dgradle.user.home=/work/gradle-home -Duser.home=/work test"
      if [ -n "${EVO_SELECTED_TESTS:-}" ]; then
        OLD_IFS="${IFS}"
        IFS=','
        set -f
        for pat in ${EVO_SELECTED_TESTS}; do
          if [ -n "${pat}" ]; then BASE_GRADLE_ARGS="${BASE_GRADLE_ARGS} --tests ${pat}"; fi
        done
        set +f
        IFS="${OLD_IFS}"
      fi
      set +e; gradle ${BASE_GRADLE_ARGS} > /tmp/base-test.log 2>&1; BASE_TEST_EXIT=$?; set -e
    else
      BASE_M2_LOCAL="${EVO_M2_REPO_LOCAL:-/inputs/m2}"
      if [ "${BASE_M2_LOCAL}" = "/inputs/m2-ro" ] && [ ! -d /inputs/m2-ro ]; then BASE_M2_LOCAL="/inputs/m2"; fi
      BASE_MVN_ARGS="-o -B -ntp -T 1C -Dmaven.repo.local=${BASE_M2_LOCAL} -Duser.home=/work"
      if [ -n "${EVO_MVN_PL:-}" ]; then BASE_MVN_ARGS="${BASE_MVN_ARGS} -pl ${EVO_MVN_PL} -am"; fi
      BASE_MVN_TEST_ARGS="${BASE_MVN_ARGS} -DfailIfNoTests=false"
      if [ -n "${EVO_SELECTED_TESTS:-}" ]; then BASE_MVN_TEST_ARGS="${BASE_MVN_TEST_ARGS} -Dtest=${EVO_SELECTED_TESTS}"; fi
      set +e; mvn ${BASE_MVN_TEST_ARGS} test > /tmp/base-test.log 2>&1; BASE_TEST_EXIT=$?; set -e
    fi
  fi
  java -cp /opt/census ClassDependencyCensus /work/base-repo /tmp/base-census.json /tmp/base-census.env /tmp/base-failures.json /tmp/base-fail-ids.txt || true
  BASE_RUN=0; BASE_FAILED=0; BASE_ERRORS=0
  if [ -f /tmp/base-census.env ]; then
    BASE_RUN=$(grep '^TESTS_RUN=' /tmp/base-census.env | cut -d= -f2 || echo 0)
    BASE_FAILED=$(grep '^TESTS_FAILED=' /tmp/base-census.env | cut -d= -f2 || echo 0)
    BASE_ERRORS=$(grep '^TESTS_ERRORS=' /tmp/base-census.env | cut -d= -f2 || echo 0)
  fi
  BASE_TOTAL_FAIL=$((BASE_FAILED + BASE_ERRORS))
  CAND_TOTAL_FAIL=$((TESTS_FAILED + TESTS_ERRORS))
  CAND_LOG_SRC="/tmp/test.log"
  if [ ! -s /tmp/test.log ] && [ -s /tmp/compile.log ]; then CAND_LOG_SRC="/tmp/compile.log"; fi
  OUT_SHA=$( { tail -c 2048 /tmp/base-test.log; echo "---"; tail -c 2048 "${CAND_LOG_SRC}"; } | sha256sum | cut -d' ' -f1 )
  emit "EVO_BEHAVIORAL_DIFF baseExit=${BASE_TEST_EXIT} candExit=${TEST_EXIT} baseRun=${BASE_RUN} candRun=${TESTS_RUN} baseFail=${BASE_TOTAL_FAIL} candFail=${CAND_TOTAL_FAIL} outSha=${OUT_SHA}"
  java -cp /opt/census ClassDependencyCensus --behavioral \
    "${BASE_TEST_EXIT}" "${TEST_EXIT}" "${BASE_RUN}" "${BASE_TOTAL_FAIL}" "${TESTS_RUN}" "${CAND_TOTAL_FAIL}" \
    "${OUT_SHA}" /tmp/base-fail-ids.txt /tmp/fail-ids.txt /tmp/behavioral.json
  emit_b64 "BEHAVIORAL_B64" /tmp/behavioral.json
  IDS_DIFFER=0
  if [ -f /tmp/base-fail-ids.txt ] || [ -f /tmp/fail-ids.txt ]; then
    if ! cmp -s /tmp/base-fail-ids.txt /tmp/fail-ids.txt 2>/dev/null; then IDS_DIFFER=1; fi
  fi
  if [ "${BASE_TEST_EXIT}" -ne "${TEST_EXIT}" ] || [ "${BASE_TOTAL_FAIL}" -ne "${CAND_TOTAL_FAIL}" ] || [ "${TESTS_RUN}" -lt "${BASE_RUN}" ] || [ "${IDS_DIFFER}" -ne 0 ]; then
    { echo "=== BASELINE ==="; tail -c 2048 /tmp/base-test.log; echo ""; echo "=== CANDIDATE ==="; tail -c 2048 "${CAND_LOG_SRC}"; } | head -c 4096 > /tmp/behavioral-excerpt.txt 2>/dev/null || true
    if [ -s /tmp/behavioral-excerpt.txt ]; then
      emit_b64 "BEHAVIORAL_EXCERPT_B64" /tmp/behavioral-excerpt.txt
    fi
  fi
fi
if [ -s /tmp/failures.json ] && [ "$(cat /tmp/failures.json)" != "[]" ]; then
  emit_b64 "FAILURES_B64" /tmp/failures.json
fi
if [ "${COMPILE_EXIT}" -ne 0 ] || [ "${TEST_EXIT}" -ne 0 ] || [ "${TESTS_FAILED}" -ne 0 ] || [ "${TESTS_ERRORS}" -ne 0 ]; then
  { tail -c 4096 /tmp/compile.log; echo ""; tail -c 4096 /tmp/test.log; } > /tmp/logtail.txt 2>/dev/null || true
  if [ -s /tmp/logtail.txt ]; then
    emit_b64 "LOG_TAIL_B64" /tmp/logtail.txt
  fi
fi
emit_b64 "CENSUS_B64" /tmp/census.json
emit "EVO_VM_COMPLETE"

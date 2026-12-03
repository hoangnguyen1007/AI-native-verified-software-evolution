# Benchmark inputs and telemetry

The E6 runner reads cursor pages to completion and reports incomplete graph retrieval by query and context. Affected metric families keep the full labelled denominator and observed false positives, with zero credit for true positives. The JSON retains the observed metrics, page and item counts, and typed errors. An analysis job's `PARTIAL` state describes the graph and is independent of collection completeness.

## E6 online

[`e6_source_lock.json`](e6_source_lock.json) pins the 17 public author forks by Git commit and tree, and pins the labelled data to the EMSE replication checkout. Git trees of 11 forks match the trees vendored in that checkout. Six differ. Use the per-app `tree_matches_replication` field when interpreting comparisons with the published tools.

Run the strict and DFD containers with an immutable image ID and separate container-local storage. The example assumes the pinned replication checkout is available at `$rep` and uses a new `$out` directory.

```powershell
$image = 'sha256:08f940f87f6212790023da582accdbb627534b1dc26eb1c1564642419773daa1'
$javaOpts = 'JAVA_OPTS=-Xms512m -Xmx4g -XX:+UseG1GC -XX:SoftRefLRUPolicyMSPerMB=1 -Devo.workbench.buildMode=off'
try {
    docker run -d --name evo-e6-strict -p 127.0.0.1:18081:8080 -e EVO_PROJECTION_PROFILE=strict -e $javaOpts $image
    docker run -d --name evo-e6-dfd -p 127.0.0.1:18082:8080 -e EVO_PROJECTION_PROFILE=dfd-export -e $javaOpts $image
    python benchmarks/e0-publication-suite/run_online_microsecend_benchmark.py `
        --docker-image $image --ground-truth-dir "$rep/tool_comparison/groundtruth_textual" `
        --replication-dir $rep --out-dir $out --mode FULL
} finally {
    docker rm -fv evo-e6-strict evo-e6-dfd
}
```

Use `--resume` only with the same manifest. The runner validates checkpoint inputs before reusing rows. Each job submits the full Git commit as `ref`. A parity check requires both the repository snapshot and the graph digest to match.

## Local JAR

```powershell
python benchmarks/e0-publication-suite/run_wavef_local_benchmarks.py --only thingsboard `
    --repeats 1 --out-json "$out/thingsboard.json"
```

The local runner copies the selected JAR and archives each selected Git revision once before analysis. The archive digest records the staged input. Gitlinks are recorded with their required submodule commits because `git archive` exports only the enclosing repository. Use `--source-lock` with a previous result file to reuse its pinned commits on a fresh output path. Versioned labels for local benchmarks are part of the hashed harness or split file.

Each job records client wall time, Workbench elapsed time, stage timings and cache metrics. Worker time excludes the Workbench's reported `QUEUED` time. Missing timing has a diagnostic code. A reused job with no analysis stages is marked `JOB_REUSED`. E6 warm measurements force recompute. Local three-way runs record warm reuse, forced recompute, warm edit and cold on the edited source separately.

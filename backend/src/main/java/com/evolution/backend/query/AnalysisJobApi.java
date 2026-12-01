package com.evolution.backend.query;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.query.ArchitectureQuery;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.backend.analysis.AnalysisJobEventBroker;
import com.evolution.backend.analysis.AnalysisJobs;
import com.evolution.backend.analysis.AnalysisMode;
import com.evolution.backend.analysis.RepositoryConnections;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Strict additive job routes; submissions select only operator-registered setups. */
final class AnalysisJobApi {
    static final class SseHandshake {
        final long lastEventId;
        AnalysisJobEventBroker.Subscription subscription;

        SseHandshake(long lastEventId) {
            this.lastEventId = lastEventId;
        }
    }

    static final ThreadLocal<SseHandshake> SSE_HANDSHAKE = new ThreadLocal<>();

    private final AnalysisJobs jobs; private final ApiLimits limits;
    private final RepositoryConnections connections;
    AnalysisJobApi(AnalysisJobs jobs, ApiLimits limits) { this(jobs,limits,null); }
    AnalysisJobApi(AnalysisJobs jobs, ApiLimits limits, RepositoryConnections connections) { this.jobs = jobs; this.limits = limits; this.connections=connections; }
    AnalysisJobs.Limits limits() { return jobs.limits(); }
    boolean resultReuseEnabled() { return jobs.resultReuseEnabled(); }
    AnalysisJobs.View view(String id) { return jobs.get(uuid(id)); }
    AnalysisJobs.Page<com.evolution.analysis.evidence.CapabilityGapRecord> gaps(String id) {
        return jobs.chatGaps(uuid(id));
    }
    private static final class Failure extends RuntimeException {
        final int status; final String code;
        Failure(int status, String code) { this.status = status; this.code = code; }
    }
    ArchitectureQueryApi.Response handle(String method, String path, String contentType, byte[] body, BooleanSupplier cancelled) {
        try {
            if (cancelled.getAsBoolean()) throw new Failure(409,"REQUEST_CANCELLED");
            Object data; int status = 200;
            if (path.equals("/api/v1/analysis/connections")) {
                if (connections==null) throw new Failure(503,"CONNECTIONS_UNAVAILABLE");
                if (method.equals("GET")) { empty(body); data=Map.of("items",connections.list(),"remoteHosts",List.of("PUBLIC_HTTPS_BY_ENDPOINT_POLICY")); }
                else {
                    method(method,"POST"); var input=decode(body,contentType,"source","policy");
                    data=connections.connect(QueryJson.text(input,"source"),QueryJson.optionalText(input,"policy")); status=201;
                }
            } else if (path.startsWith("/api/v1/analysis/connections/")) {
                if (connections==null) throw new Failure(503,"CONNECTIONS_UNAVAILABLE");
                var parts = path.split("/",-1);
                if (parts.length != 6 && !(parts.length == 7 && parts[6].equals("disconnect"))) throw new Failure(404,"NOT_FOUND");
                var setup = parts[5];
                if (connections.existsOwnedByOther(setup)) throw new Failure(403,"ACCESS_DENIED");
                if (!connections.has(setup)) throw new Failure(404,"CONNECTION_NOT_FOUND");
                if (method.equals("DELETE") || method.equals("POST")) {
                    connections.disconnect(setup);
                    data = Map.of("disconnected", setup);
                } else throw new Failure(405,"METHOD_NOT_ALLOWED");
            } else if (path.equals("/api/v1/analysis/setups")) {
                method(method,"GET"); empty(body);
                var setupsList = connections == null
                        ? jobs.setups()
                        : jobs.setups().stream().filter(s -> !connections.existsOwnedByOther(s.id())).toList();
                data = Map.of("items",setupsList,"versionControl","NOT_INSPECTED");
            } else if (path.equals("/api/v1/analysis/jobs")) {
                if (method.equals("GET")) { empty(body); data = jobs.history(20,Optional.empty()); }
                else {
                    method(method,"POST"); var input = decode(body,contentType,"setup","idempotencyKey","force","mode","analysisProfile","ref","projectionProfile","progressivePreviews");
                    if (input.containsKey("force") && !(input.get("force") instanceof Boolean))
                        throw new IllegalArgumentException("Expected boolean force");
                    if (input.containsKey("progressivePreviews") && input.get("progressivePreviews") != null
                            && !(input.get("progressivePreviews") instanceof Boolean))
                        throw new IllegalArgumentException("Expected boolean progressivePreviews");
                    Optional<Boolean> progressivePreviews = input.get("progressivePreviews") instanceof Boolean b
                            ? Optional.of(b) : Optional.empty();
                    var setup = QueryJson.text(input,"setup");
                    if (connections != null && connections.existsOwnedByOther(setup))
                        throw new Failure(403,"ACCESS_DENIED");
                    AnalysisMode mode = AnalysisMode.FULL;
                    boolean hasMode = input.containsKey("mode") && input.get("mode") != null && !QueryJson.text(input,"mode").isBlank();
                    boolean hasProfile = input.containsKey("analysisProfile") && input.get("analysisProfile") != null && !QueryJson.text(input,"analysisProfile").isBlank();
                    if (hasMode && hasProfile) {
                        var parsedMode = AnalysisMode.parse(QueryJson.text(input,"mode"));
                        var parsedProfile = AnalysisMode.parse(QueryJson.text(input,"analysisProfile"));
                        if (parsedMode != parsedProfile) {
                            throw new IllegalArgumentException("Conflicting mode and analysisProfile");
                        }
                        mode = parsedMode;
                    } else if (hasProfile) {
                        mode = AnalysisMode.parse(QueryJson.text(input,"analysisProfile"));
                    } else if (hasMode) {
                        mode = AnalysisMode.parse(QueryJson.text(input,"mode"));
                    }
                    var ref = QueryJson.optionalText(input,"ref");
                    var projectionProfile = parseProjectionProfile(input);
                    var submission = jobs.submit(setup,QueryJson.text(input,"idempotencyKey"),
                            Boolean.TRUE.equals(input.get("force")),mode,ref,projectionProfile,progressivePreviews);
                    data = submission.job(); status = submission.created() ? 202 : 200;
                }
            } else if (path.equals("/api/v1/analysis/jobs/history")) {
                method(method,"POST"); var page = QueryJson.page(decode(body,contentType,"size","cursor"));
                data = jobs.history(page.size(),page.cursor());
            } else {
                var parts = path.split("/",-1);
                if (parts.length < 6 || parts.length > 7 || !parts[4].equals("jobs")) throw new Failure(404,"NOT_FOUND");
                var id = uuid(parts[5]);
                if (parts.length == 6) { method(method,"GET"); empty(body); data = enrichedView(id); }
                else if (parts[6].equals("progress")) { method(method,"GET"); empty(body); data = jobs.progress(id); }
                else if (parts[6].equals("events")) {
                    method(method,"GET"); empty(body);
                    var handshake = SSE_HANDSHAKE.get();
                    if (handshake != null) {
                        handshake.subscription = jobs.subscribe(id, handshake.lastEventId);
                        return new ArchitectureQueryApi.Response(200, new byte[0]);
                    }
                    data = jobs.progress(id);
                }
                else if (parts[6].equals("telemetry")) { method(method,"GET"); empty(body); data = jobs.telemetry(id); }
                else if (parts[6].equals("coverage")) { method(method,"GET"); empty(body); data = coverage(id); }
                else if (parts[6].equals("repository-score")) {
                    Map<String, String> paths;
                    if (method.equals("GET")) { empty(body); paths = Map.of(); }
                    else {
                        method(method,"POST");
                        paths = RepositoryScore.customPaths(decode(body,contentType,"paths").get("paths"));
                    }
                    data = score(id,paths,cancelled);
                }
                else if (parts[6].equals("cancel")) { method(method,"POST"); decode(body,contentType); var view = jobs.cancel(id); data = view; status = AnalysisJobs.terminal(view.state()) ? 200 : 202; }
                else if (parts[6].equals("gaps")) { method(method,"POST"); var page = QueryJson.page(decode(body,contentType,"size","cursor")); data = jobs.gaps(id,page.size(),page.cursor()); }
                else if (parts[6].equals("input-diagnostics")) { method(method,"POST"); var page = QueryJson.page(decode(body,contentType,"size","cursor")); data = jobs.inputProblems(id,page.size(),page.cursor()); }
                else if (parts[6].equals("resume") && (path.startsWith("/api/v2/") || path.startsWith("/api/v1/"))) {
                    method(method, "POST");
                    decode(body, contentType);
                    data = jobs.resume(id);
                    status = 202;
                }
                else throw new Failure(404,"NOT_FOUND");
            }
            return response(status,data);
        } catch (Failure failure) { return error(failure.status,failure.code); }
        catch (SecurityException denied) {
            String code = "LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE".equals(denied.getMessage())
                    ? "LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE"
                    : "LOCAL_CHECKOUT_DISABLED_IN_MULTI_USER".equals(denied.getMessage())
                            ? "LOCAL_CHECKOUT_DISABLED_IN_MULTI_USER"
                            : "ACCESS_DENIED";
            return error(403, code);
        }
        catch (AnalysisJobs.Rejected rejected) {
            int status = switch (rejected.code()) { case "ACCESS_DENIED" -> 403; case "SETUP_NOT_FOUND","JOB_NOT_FOUND" -> 404; case "IDEMPOTENCY_CONFLICT","JOB_NOT_FINISHED","JOB_ALREADY_PUBLISHED","SETUP_CONFIGURATION_CHANGED" -> 409; default -> 503; };
            return error(status,rejected.code());
        } catch (BoundedJson.TooLarge large) { return error(422,"RESPONSE_TOO_LARGE"); }
        catch (GraphJson.LimitExceededException large) { return error(413,"JSON_LIMIT_EXCEEDED"); }
        catch (IllegalArgumentException invalid) { return error(400,"INVALID_REQUEST"); }
        catch (RuntimeException failure) { return error(500,"INTERNAL_ERROR"); }
    }
    static Optional<String> parseProjectionProfile(Map<String, Object> input) {
        if (!input.containsKey("projectionProfile") || input.get("projectionProfile") == null) {
            return Optional.empty();
        }
        Object raw = input.get("projectionProfile");
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException("Expected string projectionProfile");
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(AnalysisJobs.normalizeProjectionProfile(Optional.of(trimmed)));
    }

    private Map<String, Object> enrichedView(UUID id) {
        var view = jobs.get(id);
        var progress = jobs.progress(id);
        var map = new TreeMap<String, Object>();
        map.put("id", view.id());
        map.put("setup", view.setup());
        map.put("state", view.state());
        map.put("stage", view.stage());
        map.put("revision", view.revision());
        map.put("submittedAt", view.submittedAt());
        map.put("startedAt", view.startedAt().orElse(null));
        map.put("finishedAt", view.finishedAt().orElse(null));
        map.put("elapsedMillis", view.elapsedMillis());
        map.put("stop", view.stop().orElse(null));
        map.put("error", view.error().orElse(null));
        map.put("events", view.events());
        map.put("result", view.result().orElse(null));
        map.put("force", view.force());
        map.put("reuse", view.reuse().orElse(null));
        map.put("reuseDecision", view.reuseDecision().orElse(null));
        map.put("mode", view.mode().orElse(null));
        map.put("projectionProfile", view.projectionProfile().orElse(null));
        map.put("publicationStage", progress.truthTier());
        map.put("previewGraphId", progress.previewGraphId().orElse(null));
        map.put("preview", progress.preview().orElse(null));
        map.put("incremental", progress.incremental().orElse(null));
        jobs.acquisitionSummary(id).ifPresent(summary -> map.put("acquisitionSummary", summary));
        return map;
    }

    private Map<String,Object> coverage(UUID id) {
        var result = jobs.get(id).result().orElseThrow(() -> new Failure(409,"JOB_NOT_FINISHED"));
        var page = jobs.chatGaps(id);
        var counts = new HashMap<String,Long>();
        page.items().forEach(gap -> counts.merge(gap.reasonCode(),1L,Long::sum));
        var top = counts.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(8)
                .map(row -> Map.of("reason",row.getKey(),"count",row.getValue())).toList();
        var obligations = com.evolution.backend.analysis.GapObligations.classify(counts);
        return Map.of("completion",result.completion(),"totalGaps",result.gapCount(),"ledgerTotal",page.total(),
                "counted",page.items().size(),"topReasons",top,"obligations",obligations);
    }
    private RepositoryScore.Result score(UUID id, Map<String, String> paths, BooleanSupplier cancelled) {
        if (connections == null) throw new Failure(404,"SCORE_INVENTORY_UNAVAILABLE");
        var result = jobs.get(id).result();
        var guard = ArchitectureQueryService.operationalGuard(cancelled,
                System.nanoTime() + limits.queryTimeoutMillis() * 1_000_000, 8_000_000);
        try {
            return connections.readPublishedInventory(reader -> RepositoryScore.assessInventory(reader, id.toString(),
                    result.flatMap(AnalysisJobs.Result::graph), result.flatMap(AnalysisJobs.Result::snapshot), paths, () -> {
                        var stop = guard.get();
                        if (stop == ArchitectureQuery.StopReason.CANCELLED) throw new Failure(409,"REQUEST_CANCELLED");
                        if (stop != ArchitectureQuery.StopReason.NONE) throw new Failure(503,"SCORING_RESOURCE_LIMIT");
                    })).orElseThrow(() -> new Failure(404,"SCORE_INVENTORY_UNAVAILABLE"));
        } catch (java.io.IOException unavailable) {
            throw new Failure(503,"SCORE_INVENTORY_UNAVAILABLE");
        }
    }
    private Map<String,Object> decode(byte[] body, String media, String... allowed) {
        if (!ArchitectureQueryApi.jsonMediaType(media)) throw new Failure(415,"UNSUPPORTED_MEDIA_TYPE");
        try {
            var text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
            return QueryJson.object(GraphJson.read(text,new GraphJson.Limits(limits.requestBytes(),limits.jsonDepth(),limits.jsonValues())),allowed);
        } catch (CharacterCodingException invalid) { throw new IllegalArgumentException("Invalid UTF-8"); }
    }
    private ArchitectureQueryApi.Response response(int status,Object data) {
        var bytes = BoundedJson.encode(data,limits.responseBytes());
        return new ArchitectureQueryApi.Response(status,BoundedJson.encode(Map.of("apiVersion",ArchitectureQueryApi.VERSION,"queryVersion",ArchitectureQuery.VERSION,
                "jobVersion",AnalysisJobs.VERSION,"resultIdentity",ContentDigest.sha256(bytes),"data",data),limits.responseBytes()));
    }
    private ArchitectureQueryApi.Response error(int status,String code) {
        return new ArchitectureQueryApi.Response(status,BoundedJson.encode(Map.of("apiVersion",ArchitectureQueryApi.VERSION,"queryVersion",ArchitectureQuery.VERSION,
                "jobVersion",AnalysisJobs.VERSION,"error",Map.of("code",code,"message","The local analysis job request could not be completed.")),limits.responseBytes()));
    }
    private static void method(String actual,String expected) { if (!actual.equals(expected)) throw new Failure(405,"METHOD_NOT_ALLOWED"); }
    private static void empty(byte[] body) { if (body.length != 0) throw new IllegalArgumentException("Body not applicable"); }
    private static UUID uuid(String value) { var id = UUID.fromString(value); if (!id.toString().equals(value)) throw new IllegalArgumentException("Invalid job identity"); return id; }
}

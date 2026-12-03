package com.evolution.analysis.query;

import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.contract.source.*;
import com.evolution.analysis.graph.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.evolution.analysis.query.ArchitectureQuery.*;
import static com.evolution.analysis.query.ConditionalPathCycleTest.*;

class ArchitectureQueryContractTest {
    @Test void provenanceDoesNotRequireEnumeratingAnUnrelatedLargeEntityPopulation(){
        var f=new Fixture();for(int i=0;i<12;i++)f.node("n"+i);String module=id("module");
        var evidence=GraphEvidence.capture("analysis.manifest",Map.of("modules",List.of(Map.of("identity",module,"path","analyzer")),"configuration",Map.of("values",Map.of("java.module",module,"java.source-set","MAIN"))));
        var graph=new KnowledgeGraph(f.snapshot,List.of(new KnowledgeGraph.Context(f.context,f.snapshot,Optional.empty(),evidence.identity())),f.nodes,f.edges,List.of(f.base,evidence));var d=f.request();
        var limits=new Limits(5,100,20,1,10,100,100,200_000);var request=new Request(graph.identity(),f.context,d.scope(),d.projection(),d.direction(),d.relationshipKinds(),d.population(),false,Optional.empty(),limits);
        var metadata=new ArchitectureQueryService(graph).provenance(request).items().getFirst().metadata();assertEquals("analyzer",metadata.get("modulePath"));assertEquals("MAIN",metadata.get("sourceSet"));
    }
    @Test void sourceDocumentLabelsExposeValidatedRelativePathsWithoutHostPaths(){
        var f=new Fixture();var module=ModuleDescriptor.create(RepositoryIdentity.fromCanonicalCoordinate("https://example.test/source"),"app","app");
        var doc=SourceDocument.create(module.repository(),module,"app/src/main/java/p/C.java",ContentDigest.sha256Utf8("source"),SourceClassification.MAIN);
        var evidence=GraphEvidence.capture("source.document",doc);f.evidence.add(evidence);f.nodes.add(new KnowledgeGraph.Node(doc.identity().value(),f.context,"SOURCE_DOCUMENT",List.of(evidence.identity())));
        var q=new ArchitectureQueryService(f.graph());assertEquals(doc.path(),q.entity(f.request(),doc.identity().value()).items().getFirst().qualifiedName().orElse(""));
        assertEquals(doc.path(),q.evidence(f.request(),evidence.identity()).items().getFirst().metadata().get("path"));
        var bad=GraphEvidence.capture("source.document",Map.of("identity",id("bad-document"),"path","C:/PRIVATE_HOST_PATH"));f.evidence.add(bad);f.nodes.add(new KnowledgeGraph.Node(id("bad-document"),f.context,"SOURCE_DOCUMENT",List.of(bad.identity())));
        var rejected=new ArchitectureQueryService(f.graph()).evidence(f.request(),bad.identity());
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(rejected).contains("PRIVATE_HOST_PATH"));assertTrue(rejected.gaps().stream().anyMatch(g->g.reasonCode().equals("INVALID_SOURCE_PATH")));
    }
    @Test void provenanceExposesOnlyValidatedFrontendPartitionWithoutConfigurationSecrets(){
        var f=new Fixture();var module=id("module");var evidence=GraphEvidence.capture("analysis.manifest",Map.of("modules",List.of(Map.of("identity",module)),"configuration",Map.of("values",Map.of("java.module",module,"java.source-set","MAIN","secret","PRIVATE_SENTINEL"))));
        var graph=new KnowledgeGraph(f.snapshot,List.of(new KnowledgeGraph.Context(f.context,f.snapshot,Optional.empty(),evidence.identity())),List.of(),List.of(),List.of(evidence));
        var request=Request.dependencies(graph.identity(),f.context);var metadata=new ArchitectureQueryService(graph).provenance(request).items().getFirst().metadata();
        assertEquals(module,metadata.get("module"));assertEquals("MAIN",metadata.get("sourceSet"));assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(metadata).contains("PRIVATE_SENTINEL"));
    }
    @Test void moduleLabelsComeFromCapturedDescriptorsAndRetainExactIdentity(){
        var f=new Fixture();var descriptor=ModuleDescriptor.create(RepositoryIdentity.fromCanonicalCoordinate("https://example.test/modules"),"analyzer","analyzer");
        var e=GraphEvidence.capture("module.descriptor",descriptor);f.evidence.add(e);f.nodes.add(new KnowledgeGraph.Node(descriptor.identity().value(),f.context,"MODULE",List.of(e.identity())));
        var result=new ArchitectureQueryService(f.graph()).entity(f.request(),descriptor.identity().value()).items().getFirst();
        assertEquals("analyzer",result.qualifiedName().orElse(""));assertEquals(descriptor.identity().value(),result.identity());assertEquals(List.of(e.identity()),result.evidence());
        var unsafe=GraphEvidence.capture("module.descriptor",Map.of("path","C:/PRIVATE_HOST_PATH","displayName","PRIVATE_DISPLAY_TEXT"));f.evidence.add(unsafe);f.nodes.add(new KnowledgeGraph.Node(id("unsafe-module"),f.context,"MODULE",List.of(unsafe.identity())));
        var rejected=new ArchitectureQueryService(f.graph()).entity(f.request(),id("unsafe-module"));
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(rejected).contains("PRIVATE_"));assertTrue(rejected.gaps().stream().anyMatch(g->g.reasonCode().equals("INVALID_MODULE_PATH")));
    }
    @Test void declarationBodiesCannotLeakThroughEntityOrEvidenceSpelling(){
        var f=new Fixture();var entity=Map.of("canonicalName","p.A","origin","PROJECT","stableScope",id("module"));
        var declaration=GraphEvidence.capture("java.declaration",Map.of("entity",entity,"spelling","class A { String password = \"PRIVATE_SENTINEL\"; }"));
        f.evidence.add(declaration);f.nodes.add(new KnowledgeGraph.Node(id("a"),f.context,"TYPE",List.of(declaration.identity())));
        var service=new ArchitectureQueryService(f.graph());
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(service.entities(f.request(),"",Page.first())).contains("PRIVATE_SENTINEL"));
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(service.explain(f.request(),id("a"),Page.first())).contains("PRIVATE_SENTINEL"));
        var evidence=service.evidence(f.request(),declaration.identity()).items().getFirst();assertTrue(evidence.redacted());assertFalse(evidence.metadata().containsKey("spelling"));
        assertEquals(declaration,service.graph().evidence(declaration.identity()).orElseThrow());
    }
    @Test void pagesAreStableAcrossReloadAndBindFiltersAndProjection(){
        var f=new Fixture();for(int i=0;i<7;i++)f.node("n"+i);
        var graph=f.graph();var service=new ArchitectureQueryService(graph);var request=f.request();var seen=new ArrayList<String>();Optional<String> cursor=Optional.empty();
        do {
            var result=service.entities(request,"",new Page(2,cursor));assertEquals(7,result.exactTotal().orElseThrow());seen.addAll(result.items().stream().map(EntityView::identity).toList());
            var copy=new GraphSnapshotCodec().decode(new GraphSnapshotCodec().encode(graph),GraphJson.Limits.defaults());
            assertEquals(result,new ArchitectureQueryService(copy).entities(request,"",new Page(2,cursor)));cursor=result.continuation();
        }while(cursor.isPresent());
        assertEquals(7,seen.size());assertEquals(7,new HashSet<>(seen).size());assertEquals(seen.stream().sorted().toList(),seen);
        var first=service.entities(request,"",new Page(2,Optional.empty()));
        assertThrows(IllegalArgumentException.class,()->service.entities(request,"n",new Page(2,first.continuation())));
        var must=ArchitectureProjectionTest.project(request,Projection.MUST,false,Optional.empty());
        assertThrows(IllegalArgumentException.class,()->service.entities(must,"",new Page(2,first.continuation())));
        assertThrows(IllegalArgumentException.class,()->service.entities(request,"",new Page(2,Optional.of("garbage"))));
    }
    @Test void moduleOriginAndSourcePopulationAreEvidenceBacked(){
        var f=new Fixture();var repo=RepositoryIdentity.fromCanonicalCoordinate("https://example.test/query.git");var module=ModuleDescriptor.create(repo,"module-a","a");
        var document=SourceDocument.create(repo,module,"src/main/java/p/A.java",ContentDigest.sha256Utf8("source"),SourceClassification.MAIN);
        var entity=Entity.create(EntityOrigin.PROJECT,EntityScope.project(module.identity()),EntityKind.TYPE,"p.A",Optional.of(new SourceSpan(document.identity(),1,1,1,10)));
        var decl=GraphEvidence.capture("java.declaration",Map.of("entity",entity,"spelling","A"));var source=GraphEvidence.capture("source.document",document);
        f.evidence.add(decl);f.evidence.add(source);f.nodes.add(new KnowledgeGraph.Node(entity.identity().value(),f.context,"TYPE",List.of(decl.identity())));
        f.nodes.add(new KnowledgeGraph.Node(document.identity().value(),f.context,"SOURCE_DOCUMENT",List.of(source.identity())));
        var graph=f.graph();var r=new Request(graph.identity(),f.context,Scope.TYPE,Projection.BOUNDED_UNION,Direction.OUTGOING,Set.of("fixture.depends"),
                new Population(Set.of("TYPE"),Set.of(module.identity().value()),Set.of("PROJECT"),Set.of("MAIN")),false,Optional.empty(),Limits.defaults());
        var result=new ArchitectureQueryService(graph).entities(r,"A",Page.first());assertEquals(1,result.items().size());assertEquals("MAIN",result.items().getFirst().sourceSet().orElseThrow());
    }
    @Test void malformedLimitsForeignContextAndMetricsAbsenceStayExplicit(){
        assertThrows(IllegalArgumentException.class,()->limits(21,100,50));assertThrows(IllegalArgumentException.class,()->limits(20,100_001,50));assertThrows(IllegalArgumentException.class,()->limits(20,100,51));
        var f=new Fixture().node("a");var service=new ArchitectureQueryService(f.graph());var r=f.request();
        var other=new Request(ContentDigest.sha256Utf8("foreign"),r.context(),r.scope(),r.projection(),r.direction(),r.relationshipKinds(),r.population(),false,Optional.empty(),r.limits());
        assertThrows(IllegalArgumentException.class,()->service.summary(other));
        var catalog=service.metricCatalog(r,Page.first());assertTrue(catalog.items().isEmpty());assertEquals(com.evolution.analysis.contract.assessment.AssessmentStatus.PARTIAL,catalog.status());
        assertEquals("METRICS_PROVIDER_UNAVAILABLE",catalog.gaps().getFirst().reasonCode());assertTrue(catalog.exactTotal().isEmpty());
    }
    @Test void boundedEvidenceDescriptorsPreserveSpansAndHideSecretPayloads(){
        var f=new Fixture().node("a");var secret=GraphEvidence.capture("source.configuration",Map.of("password","secret-value","path","C:/private/host","bytesBase64","private"));
        var occurrence=GraphEvidence.capture("java.occurrence",Map.of("status","PARTIAL","span",Map.of("document",id("document"),"startLine",3,"startColumn",4,"endLine",3,"endColumn",9),
                "derivation",Map.of("kind","DERIVED","provider",Map.of("id","test.provider","version","1"))));
        f.evidence.add(secret);f.evidence.add(occurrence);f.nodes.add(new KnowledgeGraph.Node(id("evidence-node"),f.context,"OCCURRENCE",List.of(secret.identity(),occurrence.identity())));
        var service=new ArchitectureQueryService(f.graph());var span=service.evidence(f.request(),occurrence.identity()).items().getFirst();
        assertEquals(new java.math.BigDecimal(9),GraphJson.object(span.metadata().get("span")).get("endColumn"));
        assertEquals("PARTIAL",span.metadata().get("status"));
        var safe=service.evidence(f.request(),secret.identity()).items().getFirst();assertTrue(safe.redacted());assertTrue(safe.metadata().isEmpty());
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(safe).contains("secret-value"));assertEquals(secret,service.graph().evidence(secret.identity()).orElseThrow());
        assertFalse(service.evidence(f.request(),ContentDigest.sha256Utf8("absent")).gaps().isEmpty());
    }
    @Test void shortestReachabilityAndIncomingImpactUseDirectedStructuralPaths(){
        var f=new Fixture().node("a").node("b").node("c").node("d").edge("a","b").edge("b","c").edge("a","c").edge("c","d");var service=new ArchitectureQueryService(f.graph());
        assertEquals(List.of(id("a"),id("c"),id("d")),service.shortestPath(f.request(),id("a"),id("d")).items().getFirst().vertices());
        assertEquals(3,service.reachability(f.request(),id("a")).items().size());
        var r=f.request();var incoming=new Request(r.graph(),r.context(),r.scope(),r.projection(),Direction.INCOMING,r.relationshipKinds(),r.population(),false,Optional.empty(),r.limits());
        assertEquals(3,service.impact(incoming,id("d")).items().size());assertThrows(IllegalArgumentException.class,()->service.impact(r,id("d")));
        assertEquals(2,service.expand(r,id("a")).items().getFirst().edges().size());
    }
    @Test void rawDenominatorKeepsCandidatesUnresolvedAndSafeAnnotationEvidence(){
        var f=new Fixture().node("a").node("b").node("c");
        f.edges.add(new KnowledgeGraph.Edge(id("candidate"),f.context,"fixture.depends",id("a"),new KnowledgeGraph.Target(KnowledgeGraph.TargetState.CANDIDATES,List.of(id("b"),id("c")),Optional.empty()),List.of(f.base.identity()),Optional.empty()));
        f.edges.add(new KnowledgeGraph.Edge(id("unresolved"),f.context,"fixture.depends",id("a"),new KnowledgeGraph.Target(KnowledgeGraph.TargetState.UNRESOLVED,List.of(),Optional.of("secret literal in missing expression")),List.of(f.base.identity()),Optional.empty()));
        var annotation=GraphEvidence.capture("java.annotation-use",Map.of("canonicalName","java:v1:[\"annotation-use\"]","spelling","@Value(\"secret-value\")","owner",id("a")));
        f.evidence.add(annotation);f.nodes.add(new KnowledgeGraph.Node(id("annotation"),f.context,"ANNOTATION_USE",List.of(annotation.identity())));
        var service=new ArchitectureQueryService(f.graph());var raw=service.relationships(f.request(),Page.first());assertEquals(2,raw.items().size());
        assertTrue(raw.items().stream().anyMatch(r->r.targetState().equals("UNRESOLVED")&&r.targets().isEmpty()&&r.unresolvedReference().isPresent()));
        var overlay=service.edges(ArchitectureProjectionTest.project(f.request(),Projection.UNKNOWN_OVERLAY,false,Optional.empty()),Page.first());
        assertEquals(2,overlay.items().size());assertTrue(overlay.items().stream().noneMatch(EdgeView::definite));assertFalse(overlay.gaps().isEmpty());
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(raw).contains("secret literal"));
        assertFalse(com.evolution.analysis.contract.serialization.CanonicalJson.write(service.evidence(f.request(),annotation.identity())).contains("secret-value"));
        assertEquals("m8.3-v1",VERSION.version());assertNotEquals(f.request().identity(),ArchitectureProjectionTest.project(f.request(),Projection.MUST,false,Optional.empty()).identity());
    }
    @Test void documentPopulationMetadataConsumesBudgetBeforeItIsRetained(){
        var f=new Fixture().node("type");var repo=RepositoryIdentity.fromCanonicalCoordinate("https://example.test/query.git");var module=ModuleDescriptor.create(repo,"module-a","a");
        for(int i=0;i<4;i++){
            var document=SourceDocument.create(repo,module,"src/main/java/p/A"+i+".java",ContentDigest.sha256Utf8("source"+i),SourceClassification.MAIN);
            var payload=GraphEvidence.capture("source.document",document);f.evidence.add(payload);f.nodes.add(new KnowledgeGraph.Node(document.identity().value(),f.context,"SOURCE_DOCUMENT",List.of(payload.identity())));
        }
        var limits=new Limits(20,100_000,50,100,100,1000,100,20);var graph=f.graph();
        var result=new ArchitectureQueryService(graph,()->StopReason.NONE,Optional.empty()).entities(f.request(limits),"",Page.first());
        assertEquals(com.evolution.analysis.contract.assessment.AssessmentStatus.PARTIAL,result.status());assertEquals(StopReason.INPUT,result.bounds().stopReason());
        assertTrue(result.bounds().truncated());assertTrue(result.exactTotal().isEmpty());assertFalse(result.gaps().isEmpty());
    }
    @Test void malformedPackageCanonicalNamesKeepEvidenceAndReturnTypedGaps(){
        for(String canonical:List.of("java:v1:[broken","java:v1:{}","java:v1:[]","java:v1:[null]","java:v1:[true,[]]",
                "java:v1:[\"type\",[]]","java:v1:[\"type\",\"not-package-parts\",\"A\"]","java:v1:[\"type\",[],\"A\",0]")){
            var f=new Fixture();var payload=GraphEvidence.capture("java.declaration",Map.of("entity",Map.of("canonicalName",canonical,"origin","PROJECT","stableScope",id("module")),"spelling","A"));
            f.evidence.add(payload);f.nodes.add(new KnowledgeGraph.Node(id("bad-package"),f.context,"PACKAGE",List.of(payload.identity())));
            var graph=f.graph();var service=new ArchitectureQueryService(graph);var result=assertDoesNotThrow(()->service.entities(f.request(),"",Page.first()));
            assertEquals(1,result.items().size());assertTrue(result.items().getFirst().canonicalName().isEmpty());assertEquals(List.of(payload.identity()),result.items().getFirst().evidence());
            assertEquals(com.evolution.analysis.contract.assessment.AssessmentStatus.PARTIAL,result.status());
            assertTrue(result.gaps().stream().anyMatch(g->g.reasonCode().equals("INVALID_CANONICAL_NAME")));
            assertEquals(payload,graph.evidence(payload.identity()).orElseThrow());
        }
    }

    @Test void memoizedQueryCacheProducesBitIdenticalResultsRespectsCancellationAndBoundsEvictions(){
        var f = new Fixture().node("a").node("b").node("c").edge("a", "b").edge("b", "c").edge("c", "a");
        var graph = f.graph();
        var req = f.request();

        var cached = new ArchitectureQueryService(graph);
        var uncached = ArchitectureQueryService.withoutMemoization(graph);

        var e1 = cached.entities(req, "", Page.first());
        var e2 = cached.entities(req, "", Page.first());
        var eUncached = uncached.entities(req, "", Page.first());
        assertEquals(eUncached, e1);
        assertEquals(e1, e2);
        assertEquals(eUncached.identity(), e2.identity());

        var c1 = cached.findCycles(req);
        var c2 = cached.findCycles(req);
        var cUncached = uncached.findCycles(req);
        assertEquals(cUncached, c1);
        assertEquals(c1, c2);
        assertEquals(cUncached.identity(), c2.identity());

        var s1 = cached.summary(req);
        var s2 = cached.summary(req);
        assertEquals(uncached.summary(req), s1);
        assertEquals(s1, s2);

        var stats = cached.cacheStats();
        assertTrue(stats.hits() >= 3, () -> "Expected >= 3 cache hits, got: " + stats);
        assertEquals(3, stats.entries());

        // Operational cancellation guard must NEVER return a stale COMPLETED cached result!
        var cancelFlag = new java.util.concurrent.atomic.AtomicBoolean(false);
        var guarded = new ArchitectureQueryService(graph, () -> cancelFlag.get() ? StopReason.CANCELLED : StopReason.NONE, Optional.empty());
        var ok = guarded.summary(req);
        assertEquals(Operation.COMPLETED, ok.operation());
        cancelFlag.set(true);
        var cancelled = guarded.summary(req);
        assertEquals(Operation.CANCELLED, cancelled.operation());

        // Bounded capacity evicts LRU entries cleanly
        var smallCache = new ArchitectureQueryService(graph, graph.identity(), () -> StopReason.NONE, Optional.empty(), true, 2);
        smallCache.entities(req, "", Page.first());
        smallCache.summary(req);
        smallCache.findCycles(req);
        assertEquals(2, smallCache.cacheStats().entries());
        assertTrue(smallCache.cacheStats().evictions() >= 1);
    }

    @Test void composeQueryAndSchemaViewHideDeclarationBodiesAndHostPathsAndReplayDeterministically() {
        var f = new Fixture();
        var repo = RepositoryIdentity.fromCanonicalCoordinate("https://example.test/compose-contract.git");
        var module = ModuleDescriptor.create(repo, "app", "app");
        var validDoc = SourceDocument.create(repo, module, "app/src/main/java/p/SafeType.java",
                ContentDigest.sha256Utf8("class SafeType {}"), SourceClassification.MAIN);
        var validDocEv = GraphEvidence.capture("source.document", validDoc);
        var badDocEv = GraphEvidence.capture("source.document",
                Map.of("identity", id("host-doc"), "path", "C:/PRIVATE_HOST_PATH/Bad.java"));
        var safeEntity = Entity.create(EntityOrigin.PROJECT, EntityScope.project(module.identity()), EntityKind.TYPE,
                "p.SafeType", Optional.of(new SourceSpan(validDoc.identity(), 4, 1, 18, 1)));
        var leakyDecl = GraphEvidence.capture("java.declaration", Map.of(
                "entity", safeEntity,
                "spelling", "class SafeType { String secret = \"PRIVATE_BODY_SENTINEL\"; }"));
        f.evidence.addAll(List.of(validDocEv, badDocEv, leakyDecl));
        f.nodes.add(new KnowledgeGraph.Node(validDoc.identity().value(), f.context, "SOURCE_DOCUMENT", List.of(validDocEv.identity())));
        f.nodes.add(new KnowledgeGraph.Node(id("host-doc"), f.context, "SOURCE_DOCUMENT", List.of(badDocEv.identity())));
        f.nodes.add(new KnowledgeGraph.Node(safeEntity.identity().value(), f.context, "TYPE", List.of(leakyDecl.identity())));

        var graph = f.graph();
        var service = new ArchitectureQueryService(graph);
        var query = GraphComposeQuery.of(
                List.of(new GraphComposeQuery.NodePattern("n", Optional.empty(), Optional.empty(), Optional.empty())),
                List.of(), List.of());
        var compose = service.composeQuery(graph, query);
        var schema = service.schemaView(graph);

        String composeJson = com.evolution.analysis.contract.serialization.CanonicalJson.write(compose.toView());
        String schemaJson = com.evolution.analysis.contract.serialization.CanonicalJson.write(schema.toView());
        assertFalse(composeJson.contains("PRIVATE_BODY_SENTINEL"), "Declaration body must never leak in composeQuery");
        assertFalse(composeJson.contains("PRIVATE_HOST_PATH"), "Host path must never leak in composeQuery pointerRef");
        assertFalse(schemaJson.contains("PRIVATE_HOST_PATH"), "Host path must never leak in schemaView");
        assertTrue(composeJson.contains("app/src/main/java/p/SafeType.java:4-18@"),
                "Validated relative span pointerRef must be emitted: " + composeJson);

        var reloaded = new GraphSnapshotCodec().decode(new GraphSnapshotCodec().encode(graph), GraphJson.Limits.defaults());
        var reloadedSvc = new ArchitectureQueryService(reloaded);
        assertEquals(compose.identity(), reloadedSvc.composeQuery(reloaded, query).identity());
        assertEquals(schema.identity(), reloadedSvc.schemaView(reloaded).identity());
    }

    @Test void jaxrsAndServletEndpointEvidenceRetainRouteMetadataWithoutRedaction() {
        var f = new Fixture();
        var jaxrs = GraphEvidence.capture("jaxrs.endpoint-declaration", Map.of(
                "schema", "jaxrs.endpoint-declaration:m8.4-v1",
                "module", "web",
                "sourceSet", "MAIN",
                "scope", "DECLARATION_ONLY",
                "activation", "UNKNOWN",
                "runtimeObserved", false,
                "route", Map.ofEntries(
                        Map.entry("controller", id("ctrl")),
                        Map.entry("handler", id("mth")),
                        Map.entry("module", "web"),
                        Map.entry("path", "/api/items"),
                        Map.entry("methods", List.of("GET", "POST")),
                        Map.entry("consumes", List.of("application/json")),
                        Map.entry("produces", List.of("application/json")),
                        Map.entry("implicitHead", true),
                        Map.entry("kind", "JAX_RS"),
                        Map.entry("spec", "jakarta.ws.rs"),
                        Map.entry("derivation", "CLASS_PLUS_METHOD"))));
        var servlet = GraphEvidence.capture("servlet.endpoint-declaration", Map.of(
                "schema", "servlet.endpoint-declaration:m8.4-v1",
                "module", "web",
                "sourceSet", "MAIN",
                "scope", "DECLARATION_ONLY",
                "activation", "UNKNOWN",
                "runtimeObserved", false,
                "route", Map.ofEntries(
                        Map.entry("controller", id("srv")),
                        Map.entry("handler", id("doGet")),
                        Map.entry("module", "web"),
                        Map.entry("path", "/health"),
                        Map.entry("methods", List.of("GET")),
                        Map.entry("implicitHead", false),
                        Map.entry("kind", "SERVLET"),
                        Map.entry("spec", "jakarta.servlet"),
                        Map.entry("derivation", "WEB_SERVLET_ANNOTATION"))));
        f.evidence.addAll(List.of(jaxrs, servlet));
        f.nodes.add(new KnowledgeGraph.Node(id("ep-jaxrs"), f.context, "ENDPOINT", List.of(jaxrs.identity())));
        f.nodes.add(new KnowledgeGraph.Node(id("ep-servlet"), f.context, "ENDPOINT", List.of(servlet.identity())));
        var svc = new ArchitectureQueryService(f.graph());

        var jView = svc.evidence(f.request(), jaxrs.identity()).items().getFirst();
        assertTrue(jView.redacted());
        var jRoute = GraphJson.object(jView.metadata().get("route"));
        assertEquals("/api/items", jRoute.get("path"));
        assertEquals(List.of("GET", "POST"), jRoute.get("methods"));
        assertEquals("JAX_RS", jRoute.get("kind"));
        assertEquals("jakarta.ws.rs", jRoute.get("spec"));

        var sView = svc.evidence(f.request(), servlet.identity()).items().getFirst();
        assertTrue(sView.redacted());
        var sRoute = GraphJson.object(sView.metadata().get("route"));
        assertEquals("/health", sRoute.get("path"));
        assertEquals(List.of("GET"), sRoute.get("methods"));
        assertEquals("SERVLET", sRoute.get("kind"));
        assertEquals("jakarta.servlet", sRoute.get("spec"));

        var jEntity = svc.entity(f.request(), id("ep-jaxrs")).items().getFirst();
        assertEquals(Optional.of("GET,POST /api/items"), jEntity.canonicalName());
        assertEquals(Optional.of("GET,POST /api/items"), jEntity.spelling());
        assertEquals(Optional.of("web"), jEntity.module());
        assertEquals(Optional.of("MAIN"), jEntity.sourceSet());
        assertEquals(Optional.of("PROJECT"), jEntity.origin());

        var sEntity = svc.entity(f.request(), id("ep-servlet")).items().getFirst();
        assertEquals(Optional.of("GET /health"), sEntity.canonicalName());
        assertEquals(Optional.of("GET /health"), sEntity.spelling());
        assertEquals(Optional.of("web"), sEntity.module());
        assertEquals(Optional.of("MAIN"), sEntity.sourceSet());
        assertEquals(Optional.of("PROJECT"), sEntity.origin());

        var obsSvc = GraphEvidence.capture("architecture.service-identity", Map.ofEntries(
                Map.entry("provider", "test"),
                Map.entry("serviceName", "fluentd"),
                Map.entry("name", "fluentd"),
                Map.entry("directory", "fluentd"),
                Map.entry("spec", "cross-layer-reconciliation"),
                Map.entry("hasDockerfile", true),
                Map.entry("componentRole", "SERVICE_COMPONENT"),
                Map.entry("isTestOnlyModule", false),
                Map.entry("evidenceLayers", List.of("BUILD")),
                Map.entry("infraCategory", "OBSERVABILITY"),
                Map.entry("trust", "DECLARATIVE_CONFIG"),
                Map.entry("runtimeObserved", false)));
        f.evidence.add(obsSvc);
        f.nodes.add(new KnowledgeGraph.Node(id("svc-obs"), f.context, "SERVICE_COMPONENT", List.of(obsSvc.identity())));
        var obsSvcView = new ArchitectureQueryService(f.graph()).evidence(f.request(), obsSvc.identity()).items().getFirst();
        assertEquals("OBSERVABILITY", obsSvcView.metadata().get("infraCategory"));
    }
}

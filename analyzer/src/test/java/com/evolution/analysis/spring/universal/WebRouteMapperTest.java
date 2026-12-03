package com.evolution.analysis.spring.universal;

import static org.junit.jupiter.api.Assertions.*;

import com.evolution.analysis.contract.analysis.*;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.*;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.contract.source.*;
import com.evolution.analysis.frontend.*;
import com.evolution.analysis.spring.SpringFrameworkEvidence;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;

class WebRouteMapperTest {
    private static final VersionedIdentifier PROVIDER = new VersionedIdentifier("frontend.test", "1");
    private static final Derivation DIRECT = new Derivation(DerivationKind.DIRECT, PROVIDER, List.of());
    private static final RepositoryIdentity REPO =
            RepositoryIdentity.fromCanonicalCoordinate("https://example.test/web-routes.git");

    @Test
    void mapsSourceScopedWebMappingsAndMediaTypeConstantsWithoutSpringWebJar() {
        String explicitController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.http.MediaType;
                @RestController
                @RequestMapping("/api")
                public class ExplicitController {
                    @GetMapping(value = "/html", produces = MediaType.TEXT_HTML_VALUE)
                    public String html() { return "ok"; }
                    @PostMapping(path = "/json", consumes = org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED_VALUE,
                            produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_JSON_UTF8_VALUE})
                    public String json() { return "{}"; }
                }
                """;
        String wildcardController = """
                package demo;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class WildcardController {
                    @PutMapping("/items/{id}")
                    public void put() {}
                    @DeleteMapping("/items/{id}")
                    public void delete() {}
                    @PatchMapping("/items/{id}")
                    public void patch() {}
                }
                """;
        String nonSpringController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import com.example.custom.GetMapping;
                @RestController
                public class CustomMappingController {
                    @GetMapping("/ignored")
                    public void custom() {}
                }
                """;
        String badMediaController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                public class BadMediaController {
                    @GetMapping(value = "/bad", produces = CustomMedia.UNKNOWN_VALUE)
                    public void bad() {}
                }
                """;

        var module = ModuleDescriptor.create(REPO, ".", "app");
        var docsByPath = new LinkedHashMap<String, SourceDocument>();
        var files = new ArrayList<SnapshotFile>();
        var docs = new ArrayList<SourceDocument>();
        var sourceInputs = new ArrayList<SourceInput>();
        for (var e : new TreeMap<>(Map.of(
                "src/main/java/demo/ExplicitController.java", explicitController,
                "src/main/java/demo/WildcardController.java", wildcardController,
                "src/main/java/demo/CustomMappingController.java", nonSpringController,
                "src/main/java/demo/BadMediaController.java", badMediaController)).entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var doc = SourceDocument.create(REPO, module, e.getKey(), ContentDigest.sha256(bytes), SourceClassification.MAIN);
            docs.add(doc);
            files.add(SnapshotFile.from(doc));
            sourceInputs.add(new SourceInput(doc, bytes));
            docsByPath.put(e.getKey(), doc);
        }

        var snapshot = RepositorySnapshot.create(REPO, Optional.empty(), false, files, docs);
        var platform = PlatformInput.create(21, "21", "test", List.of(
                new PlatformInput.Artifact("java.base.jmod", ContentDigest.sha256Utf8("jbase"),
                        Path.of("java.base.jmod"), PlatformInput.Format.JMOD)));
        var plan = new FrontendPlan(Optional.of(21), Optional.of(21), false,
                ContentDigest.sha256Utf8("cp"), ContentDigest.sha256Utf8("dec"));
        var options = FrontendRequest.options(plan, module.identity(), SourceClassification.MAIN, docs, platform);
        var comp = new ManifestComponent(PROVIDER, ContentDigest.sha256Utf8("comp"));
        var manifest = AnalysisManifest.create(PROVIDER, snapshot, List.of(module), List.of(platform.entry()),
                AnalysisConfiguration.create(PROVIDER, options), comp, comp, comp);
        var request = new FrontendRequest(manifest, module.identity(), SourceClassification.MAIN,
                plan, sourceInputs, platform, List.of());

        var scope = EntityScope.project(module.identity());
        var declarations = new ArrayList<DeclarationRecord>();
        var typeDecls = new ArrayList<TypeDeclarationRecord>();
        var anns = new ArrayList<AnnotationUseRecord>();
        var rels = new ArrayList<RelationshipOccurrence>();

        var explicitDoc = docsByPath.get("src/main/java/demo/ExplicitController.java");
        var explicitType = typeEntity(scope, explicitDoc, "demo", "ExplicitController", 9);
        var htmlMethod = methodEntity(scope, explicitDoc, "demo", "ExplicitController", "html", 11);
        var jsonMethod = methodEntity(scope, explicitDoc, "demo", "ExplicitController", "json", 14);
        addController(declarations, typeDecls, explicitType, "public class ExplicitController {}");
        addMethod(declarations, rels, explicitType, htmlMethod, "public String html()");
        addMethod(declarations, rels, explicitType, jsonMethod, "public String json()");
        anns.add(ann(explicitDoc, explicitType.identity(), 7, 0, "@RestController"));
        anns.add(ann(explicitDoc, explicitType.identity(), 8, 1, "@RequestMapping(\"/api\")"));
        anns.add(ann(explicitDoc, htmlMethod.identity(), 10, 2,
                "@GetMapping(value = \"/html\", produces = MediaType.TEXT_HTML_VALUE)"));
        anns.add(ann(explicitDoc, jsonMethod.identity(), 12, 3,
                "@PostMapping(path = \"/json\", consumes = org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED_VALUE, produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_JSON_UTF8_VALUE})"));

        var wildcardDoc = docsByPath.get("src/main/java/demo/WildcardController.java");
        var wildcardType = typeEntity(scope, wildcardDoc, "demo", "WildcardController", 4);
        var putMethod = methodEntity(scope, wildcardDoc, "demo", "WildcardController", "put", 6);
        var deleteMethod = methodEntity(scope, wildcardDoc, "demo", "WildcardController", "delete", 8);
        var patchMethod = methodEntity(scope, wildcardDoc, "demo", "WildcardController", "patch", 10);
        addController(declarations, typeDecls, wildcardType, "public class WildcardController {}");
        addMethod(declarations, rels, wildcardType, putMethod, "public void put()");
        addMethod(declarations, rels, wildcardType, deleteMethod, "public void delete()");
        addMethod(declarations, rels, wildcardType, patchMethod, "public void patch()");
        anns.add(ann(wildcardDoc, wildcardType.identity(), 3, 4, "@RestController"));
        anns.add(ann(wildcardDoc, putMethod.identity(), 5, 5, "@PutMapping(\"/items/{id}\")"));
        anns.add(ann(wildcardDoc, deleteMethod.identity(), 7, 6, "@DeleteMapping(\"/items/{id}\")"));
        anns.add(ann(wildcardDoc, patchMethod.identity(), 9, 7, "@PatchMapping(\"/items/{id}\")"));

        var customDoc = docsByPath.get("src/main/java/demo/CustomMappingController.java");
        var customType = typeEntity(scope, customDoc, "demo", "CustomMappingController", 5);
        var customMethod = methodEntity(scope, customDoc, "demo", "CustomMappingController", "custom", 7);
        addController(declarations, typeDecls, customType, "public class CustomMappingController {}");
        addMethod(declarations, rels, customType, customMethod, "public void custom()");
        anns.add(ann(customDoc, customType.identity(), 4, 8, "@RestController"));
        anns.add(ann(customDoc, customMethod.identity(), 6, 9, "@GetMapping(\"/ignored\")"));

        var badDoc = docsByPath.get("src/main/java/demo/BadMediaController.java");
        var badType = typeEntity(scope, badDoc, "demo", "BadMediaController", 5);
        var badMethod = methodEntity(scope, badDoc, "demo", "BadMediaController", "bad", 7);
        addController(declarations, typeDecls, badType, "public class BadMediaController {}");
        addMethod(declarations, rels, badType, badMethod, "public void bad()");
        anns.add(ann(badDoc, badType.identity(), 4, 10, "@RestController"));
        anns.add(ann(badDoc, badMethod.identity(), 6, 11,
                "@GetMapping(value = \"/bad\", produces = CustomMedia.UNKNOWN_VALUE)"));

        var observations = rels.stream()
                .map(occ -> new ObservationRecord(occ.span().document(), occ.relationship().kind(),
                        Optional.of(occ.span()), SemanticStatus.RESOLVED,
                        ObservationRecord.EvidenceState.VERIFIED, ObservationRecord.EvidenceState.VERIFIED,
                        Optional.of(occ.identity()), occ.relationship().kind().value(), List.of()))
                .toList();
        var outcomes = docs.stream()
                .map(d -> new SourceOutcome(d.identity(), SourceOutcome.State.PROCESSED, List.of()))
                .toList();
        var countsByKind = new HashMap<String, Integer>();
        for (var occ : rels) {
            countsByKind.merge(occ.relationship().kind().value(), 1, Integer::sum);
        }
        var coverage = FrontendRequest.CATEGORIES.stream()
                .map(c -> {
                    int cnt = countsByKind.getOrDefault("java." + c, 0);
                    return new CategoryCoverage(new RelationshipKind("java." + c), CategoryCoverage.Support.IMPLEMENTED,
                            cnt, cnt, 0);
                })
                .toList();
        var frontend = new FrontendResult(manifest.identity(), PROVIDER, FrontendResult.State.COMPLETED,
                declarations, rels, observations, outcomes, coverage, List.of(), List.of(), anns, List.of(), typeDecls);

        var framework = new SpringFrameworkEvidence(false, Optional.of(plan.classpathManifest()), List.of());
        var evidence = new SpringSourceEvidence(request, frontend, framework,
                SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED);
        var result = WebRouteMapper.map(evidence, Map.of(), 100);

        assertEquals(5, result.routes().size(), "Expected 5 mapped routes across explicit and wildcard controllers: " + result.routes());

        var htmlRoute = result.routes().stream().filter(r -> r.path().equals("/api/html")).findFirst().orElseThrow();
        assertEquals(List.of("GET"), htmlRoute.methods());
        assertEquals(List.of("text/html"), htmlRoute.produces());

        var jsonRoute = result.routes().stream().filter(r -> r.path().equals("/api/json")).findFirst().orElseThrow();
        assertEquals(List.of("POST"), jsonRoute.methods());
        assertEquals(List.of("application/x-www-form-urlencoded"), jsonRoute.consumes());
        assertEquals(List.of("application/json", "application/json;charset=UTF-8"), jsonRoute.produces());

        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/items/{id}") && r.methods().equals(List.of("PUT"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/items/{id}") && r.methods().equals(List.of("DELETE"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/items/{id}") && r.methods().equals(List.of("PATCH"))));

        // Negative controls: non-Spring @GetMapping is ignored (not mapped); unknown MediaType constant stays UNKNOWN
        assertFalse(result.routes().stream().anyMatch(r -> r.path().contains("ignored")),
                "Non-Spring @GetMapping import must never produce a route");
        var customRow = result.rows().stream().filter(r -> r.handler().equals(customMethod.identity())).findFirst().orElseThrow();
        assertEquals(WebRouteMapper.Status.UNKNOWN, customRow.status());
        var badRow = result.rows().stream().filter(r -> r.handler().equals(badMethod.identity())).findFirst().orElseThrow();
        assertEquals(WebRouteMapper.Status.UNKNOWN, badRow.status());
    }

    @Test
    void mapsInheritedRequestMappingsAndRepositoryRestResourceWithoutMappingFeignInterfaces() {
        String apiIface = """
                package demo;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RequestMapping("/v1/orders")
                public interface OrdersApi {
                    @GetMapping("/{id}")
                    String findOne();
                    @GetMapping("/summary")
                    String summary();
                }
                """;
        String concreteCtrl = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                @RequestMapping("/tenant")
                public class OrdersController implements OrdersApi {
                    @GetMapping("/summary")
                    public String summary() { return "overridden"; }
                }
                """;
        String baseClass = """
                package demo;
                import org.springframework.web.bind.annotation.PostMapping;
                public abstract class AbstractAuditController {
                    @PostMapping("/audit")
                    public String recordAudit() { return "ok"; }
                }
                """;
        String subCtrl = """
                package demo;
                import org.springframework.stereotype.Controller;
                import org.springframework.web.bind.annotation.RequestMapping;
                @Controller
                @RequestMapping("/admin")
                public class AdminAuditController extends AbstractAuditController {}
                """;
        String feignClient = """
                package demo;
                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;
                @FeignClient(name = "billing-service")
                public interface BillingClient {
                    @GetMapping("/feign/invoices")
                    String list();
                }
                """;
        String catalogRepo = """
                package demo;
                import org.springframework.data.repository.CrudRepository;
                import org.springframework.data.rest.core.annotation.RepositoryRestResource;
                import org.springframework.data.rest.core.annotation.RestResource;
                @RepositoryRestResource(path = "catalog-items")
                public interface CatalogItemRepository extends CrudRepository<String, Long> {
                    String findBySku(String sku);
                    @RestResource(path = "label")
                    String findByLabel(String label);
                    @RestResource(exported = false)
                    String findBySecret(String secret);
                    String findById(Long id);
                    default String findByLocal(String local) { return local; }
                }
                """;
        String hiddenRepo = """
                package demo;
                import org.springframework.data.rest.core.annotation.RepositoryRestResource;
                @RepositoryRestResource(path = "secret", exported = false)
                public interface SecretRepository {}
                """;
        String restAwareCtrl = """
                package demo;
                import org.springframework.data.rest.webmvc.BasePathAwareController;
                import org.springframework.web.bind.annotation.GetMapping;
                @BasePathAwareController
                public class HalSearchController {
                    @GetMapping("/hal/search")
                    public String search() { return "hal"; }
                }
                """;

        var module = ModuleDescriptor.create(REPO, ".", "app");
        var docsByPath = new LinkedHashMap<String, SourceDocument>();
        var files = new ArrayList<SnapshotFile>();
        var docs = new ArrayList<SourceDocument>();
        var sourceInputs = new ArrayList<SourceInput>();
        var raw = new TreeMap<String, String>();
        raw.put("src/main/java/demo/OrdersApi.java", apiIface);
        raw.put("src/main/java/demo/OrdersController.java", concreteCtrl);
        raw.put("src/main/java/demo/AbstractAuditController.java", baseClass);
        raw.put("src/main/java/demo/AdminAuditController.java", subCtrl);
        raw.put("src/main/java/demo/BillingClient.java", feignClient);
        raw.put("src/main/java/demo/CatalogItemRepository.java", catalogRepo);
        raw.put("src/main/java/demo/SecretRepository.java", hiddenRepo);
        raw.put("src/main/java/demo/HalSearchController.java", restAwareCtrl);
        for (var e : raw.entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var doc = SourceDocument.create(REPO, module, e.getKey(), ContentDigest.sha256(bytes), SourceClassification.MAIN);
            docs.add(doc);
            files.add(SnapshotFile.from(doc));
            sourceInputs.add(new SourceInput(doc, bytes));
            docsByPath.put(e.getKey(), doc);
        }

        var snapshot = RepositorySnapshot.create(REPO, Optional.empty(), false, files, docs);
        var platform = PlatformInput.create(21, "21", "test", List.of(
                new PlatformInput.Artifact("java.base.jmod", ContentDigest.sha256Utf8("jbase"),
                        Path.of("java.base.jmod"), PlatformInput.Format.JMOD)));
        var plan = new FrontendPlan(Optional.of(21), Optional.of(21), false,
                ContentDigest.sha256Utf8("cp"), ContentDigest.sha256Utf8("dec"));
        var options = FrontendRequest.options(plan, module.identity(), SourceClassification.MAIN, docs, platform);
        var comp = new ManifestComponent(PROVIDER, ContentDigest.sha256Utf8("comp"));
        var core = new ClasspathEntry(ClasspathEntryKind.DEPENDENCY, "org.springframework:spring-core:5.3.31@jar",
                ContentDigest.sha256Utf8("core"));
        var manifest = AnalysisManifest.create(PROVIDER, snapshot, List.of(module), List.of(platform.entry(), core),
                AnalysisConfiguration.create(PROVIDER, options), comp, comp, comp);
        var request = new FrontendRequest(manifest, module.identity(), SourceClassification.MAIN,
                plan, sourceInputs, platform, List.of(new BinaryInput(core, Path.of("spring-core.jar"))));

        var scope = EntityScope.project(module.identity());
        var declarations = new ArrayList<DeclarationRecord>();
        var typeDecls = new ArrayList<TypeDeclarationRecord>();
        var anns = new ArrayList<AnnotationUseRecord>();
        var rels = new ArrayList<RelationshipOccurrence>();

        var ifaceDoc = docsByPath.get("src/main/java/demo/OrdersApi.java");
        var ifaceType = typeEntity(scope, ifaceDoc, "demo", "OrdersApi", 5);
        var ifaceFindOne = methodEntity(scope, ifaceDoc, "demo", "OrdersApi", "findOne", 7);
        var ifaceSummary = methodEntity(scope, ifaceDoc, "demo", "OrdersApi", "summary", 9);
        declarations.add(new DeclarationRecord(ifaceType, "public interface OrdersApi {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(ifaceType.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        addMethod(declarations, rels, ifaceType, ifaceFindOne, "String findOne()");
        addMethod(declarations, rels, ifaceType, ifaceSummary, "String summary()");
        anns.add(ann(ifaceDoc, ifaceType.identity(), 4, 1, "@RequestMapping(\"/v1/orders\")"));
        anns.add(ann(ifaceDoc, ifaceFindOne.identity(), 6, 2, "@GetMapping(\"/{id}\")"));
        anns.add(ann(ifaceDoc, ifaceSummary.identity(), 8, 3, "@GetMapping(\"/summary\")"));

        var ctrlDoc = docsByPath.get("src/main/java/demo/OrdersController.java");
        var ctrlType = typeEntity(scope, ctrlDoc, "demo", "OrdersController", 7);
        var ctrlSummary = methodEntity(scope, ctrlDoc, "demo", "OrdersController", "summary", 9);
        addController(declarations, typeDecls, ctrlType, "public class OrdersController implements OrdersApi {}");
        addMethod(declarations, rels, ctrlType, ctrlSummary, "public String summary()");
        anns.add(ann(ctrlDoc, ctrlType.identity(), 5, 4, "@RestController"));
        anns.add(ann(ctrlDoc, ctrlType.identity(), 6, 5, "@RequestMapping(\"/tenant\")"));
        anns.add(ann(ctrlDoc, ctrlSummary.identity(), 8, 6, "@GetMapping(\"/summary\")"));
        rels.add(RelationshipOccurrence.create(
                SemanticRelationship.create(ctrlType.identity(), new RelationshipKind("java.implements"),
                        new RelationshipTarget.Resolved(ifaceType.identity())),
                ctrlType.declaration().orElseThrow(), 0, SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));

        var baseDoc = docsByPath.get("src/main/java/demo/AbstractAuditController.java");
        var baseType = typeEntity(scope, baseDoc, "demo", "AbstractAuditController", 3);
        var auditMethod = methodEntity(scope, baseDoc, "demo", "AbstractAuditController", "recordAudit", 5);
        declarations.add(new DeclarationRecord(baseType, "public abstract class AbstractAuditController {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(baseType.identity(), TypeDeclarationRecord.Kind.CLASS, true, true));
        addMethod(declarations, rels, baseType, auditMethod, "public String recordAudit()");
        anns.add(ann(baseDoc, auditMethod.identity(), 4, 7, "@PostMapping(\"/audit\")"));

        var subDoc = docsByPath.get("src/main/java/demo/AdminAuditController.java");
        var subType = typeEntity(scope, subDoc, "demo", "AdminAuditController", 6);
        addController(declarations, typeDecls, subType, "public class AdminAuditController extends AbstractAuditController {}");
        anns.add(ann(subDoc, subType.identity(), 4, 8, "@Controller"));
        anns.add(ann(subDoc, subType.identity(), 5, 9, "@RequestMapping(\"/admin\")"));
        rels.add(RelationshipOccurrence.create(
                SemanticRelationship.create(subType.identity(), new RelationshipKind("java.extends"),
                        new RelationshipTarget.Resolved(baseType.identity())),
                subType.declaration().orElseThrow(), 0, SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));

        var feignDoc = docsByPath.get("src/main/java/demo/BillingClient.java");
        var feignType = typeEntity(scope, feignDoc, "demo", "BillingClient", 5);
        var feignList = methodEntity(scope, feignDoc, "demo", "BillingClient", "list", 7);
        declarations.add(new DeclarationRecord(feignType, "public interface BillingClient {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(feignType.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        addMethod(declarations, rels, feignType, feignList, "String list()");
        anns.add(ann(feignDoc, feignType.identity(), 4, 10, "@FeignClient(name = \"billing-service\")"));
        anns.add(ann(feignDoc, feignList.identity(), 6, 11, "@GetMapping(\"/feign/invoices\")"));

        var catRepoDoc = docsByPath.get("src/main/java/demo/CatalogItemRepository.java");
        var catRepoType = typeEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", 6);
        declarations.add(new DeclarationRecord(catRepoType, "public interface CatalogItemRepository extends CrudRepository<String, Long> {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(catRepoType.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        anns.add(ann(catRepoDoc, catRepoType.identity(), 5, 12, "@RepositoryRestResource(path = \"catalog-items\")"));
        var bySku = methodEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", "findBySku", 7);
        var byLabel = methodEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", "findByLabel", 9);
        var bySecret = methodEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", "findBySecret", 11);
        var byId = methodEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", "findById", 12);
        var byLocal = methodEntity(scope, catRepoDoc, "demo", "CatalogItemRepository", "findByLocal", 13);
        addMethod(declarations, rels, catRepoType, bySku, "String findBySku(String sku);");
        addMethod(declarations, rels, catRepoType, byLabel, "String findByLabel(String label);");
        addMethod(declarations, rels, catRepoType, bySecret, "String findBySecret(String secret);");
        addMethod(declarations, rels, catRepoType, byId, "String findById(Long id);");
        addMethod(declarations, rels, catRepoType, byLocal, "default String findByLocal(String local) { return local; }");
        anns.add(ann(catRepoDoc, byLabel.identity(), 8, 105, "@RestResource(path = \"label\")"));
        anns.add(ann(catRepoDoc, bySecret.identity(), 10, 106, "@RestResource(exported = false)"));

        var hidRepoDoc = docsByPath.get("src/main/java/demo/SecretRepository.java");
        var hidRepoType = typeEntity(scope, hidRepoDoc, "demo", "SecretRepository", 4);
        declarations.add(new DeclarationRecord(hidRepoType, "public interface SecretRepository {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(hidRepoType.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        anns.add(ann(hidRepoDoc, hidRepoType.identity(), 3, 13, "@RepositoryRestResource(path = \"secret\", exported = false)"));

        var halDoc = docsByPath.get("src/main/java/demo/HalSearchController.java");
        var halType = typeEntity(scope, halDoc, "demo", "HalSearchController", 5);
        var halMethod = methodEntity(scope, halDoc, "demo", "HalSearchController", "search", 7);
        addController(declarations, typeDecls, halType, "public class HalSearchController {}");
        addMethod(declarations, rels, halType, halMethod, "public String search()");
        anns.add(ann(halDoc, halType.identity(), 4, 14, "@BasePathAwareController"));
        anns.add(ann(halDoc, halMethod.identity(), 6, 15, "@GetMapping(\"/hal/search\")"));

        var observations = rels.stream()
                .map(occ -> new ObservationRecord(occ.span().document(), occ.relationship().kind(),
                        Optional.of(occ.span()), SemanticStatus.RESOLVED,
                        ObservationRecord.EvidenceState.VERIFIED, ObservationRecord.EvidenceState.VERIFIED,
                        Optional.of(occ.identity()), occ.relationship().kind().value(), List.of()))
                .toList();
        var outcomes = docs.stream()
                .map(d -> new SourceOutcome(d.identity(), SourceOutcome.State.PROCESSED, List.of()))
                .toList();
        var countsByKind = new HashMap<String, Integer>();
        for (var occ : rels) {
            countsByKind.merge(occ.relationship().kind().value(), 1, Integer::sum);
        }
        var coverage = FrontendRequest.CATEGORIES.stream()
                .map(c -> {
                    int cnt = countsByKind.getOrDefault("java." + c, 0);
                    return new CategoryCoverage(new RelationshipKind("java." + c), CategoryCoverage.Support.IMPLEMENTED,
                            cnt, cnt, 0);
                })
                .toList();
        var frontend = new FrontendResult(manifest.identity(), PROVIDER, FrontendResult.State.COMPLETED,
                declarations, rels, observations, outcomes, coverage, List.of(), List.of(), anns, List.of(), typeDecls);

        var framework = new SpringFrameworkEvidence(false, Optional.of(plan.classpathManifest()), List.of());
        var evidence = new SpringSourceEvidence(request, frontend, framework,
                SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED);
        var result = WebRouteMapper.map(evidence, Map.of("spring.data.rest.base-path", "/data-api"), 100);

        // Inherited interface method maps onto concrete OrdersController (/tenant/{id}); overridden summary maps only once cleanly
        assertTrue(result.routes().stream().anyMatch(r ->
                r.controller().equals(ctrlType.identity()) && r.path().equals("/tenant/{id}") && r.methods().equals(List.of("GET"))),
                () -> "Expected inherited OrdersApi.findOne onto OrdersController: " + result.routes());
        assertEquals(1, result.routes().stream().filter(r -> r.path().equals("/tenant/summary")).count(),
                () -> "Overridden controller method must not duplicate route: " + result.routes());
        // Abstract superclass method maps onto concrete AdminAuditController (/admin/audit)
        assertTrue(result.routes().stream().anyMatch(r ->
                r.controller().equals(subType.identity()) && r.path().equals("/admin/audit") && r.methods().equals(List.of("POST"))),
                () -> "Expected inherited AbstractAuditController.recordAudit onto AdminAuditController: " + result.routes());
        // @BasePathAwareController maps /hal/search
        assertTrue(result.routes().stream().anyMatch(r ->
                r.controller().equals(halType.identity()) && r.path().equals("/hal/search") && r.methods().equals(List.of("GET"))));
        // @RepositoryRestResource emits collection + item endpoints under spring.data.rest.base-path, respecting exported=false
        assertTrue(result.routes().stream().anyMatch(r ->
                r.controller().equals(catRepoType.identity()) && r.path().equals("/data-api/catalog-items")
                        && r.methods().equals(List.of("GET", "POST"))));
        assertTrue(result.routes().stream().anyMatch(r ->
                r.controller().equals(catRepoType.identity()) && r.path().equals("/data-api/catalog-items/{id}")
                        && r.methods().equals(List.of("DELETE", "GET", "PATCH", "PUT"))));
        assertEquals(List.of("/data-api/catalog-items/search/findBySku", "/data-api/catalog-items/search/label"),
                result.routes().stream()
                        .filter(r -> r.controller().equals(catRepoType.identity()) && r.path().contains("/search/"))
                        .peek(r -> assertEquals(List.of("GET"), r.methods()))
                        .map(WebRouteMapper.Route::path).sorted().toList());
        assertFalse(result.routes().stream().anyMatch(r -> r.path().contains("secret")),
                "exported=false RepositoryRestResource must not expose routes");
        // Negative control: @FeignClient-only interface must stay NOT_CONTROLLER with zero routes
        assertFalse(result.routes().stream().anyMatch(r -> r.path().contains("/feign/invoices")),
                "@FeignClient-only interface must never be mapped as a server controller");
        var feignRow = result.rows().stream().filter(r -> r.handler().equals(feignList.identity())).findFirst().orElseThrow();
        assertEquals(WebRouteMapper.Status.NOT_CONTROLLER, feignRow.status());

        var partialFramework = new SpringFrameworkEvidence(false, Optional.of(plan.classpathManifest()),
                List.of(new SpringFrameworkEvidence.Artifact("org.springframework:spring-core:5.3.31",
                        core.logicalName(), core.contentDigest())));
        var partialSource = new SpringSourceEvidence(request, frontend, partialFramework,
                SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED);
        var partialRoutes = WebRouteMapper.map(partialSource, Map.of(), 100).routes();
        assertTrue(partialRoutes.stream().anyMatch(r -> r.handler().equals(ifaceFindOne.identity())
                && r.path().equals("/tenant/{id}")));
        assertFalse(partialRoutes.stream().anyMatch(r -> r.path().contains("/feign/")));
    }

    @Test
    void mapsRegexTemplatePrefixesAndDerivesDefaultRestResourcePathsWithoutWildcardLeakage() {
        String regexController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                @RequestMapping("/resources/{ownerId:.*}/entries")
                public class RegexPrefixController {
                    @GetMapping
                    public String list() { return "ok"; }
                    @GetMapping("/{entryId:.*}")
                    public String one() { return "ok"; }
                }
                """;
        String quantifierController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                @RequestMapping("/records/{id:[0-9]{1,4}}")
                public class QuantifierPrefixController {
                    @GetMapping("/detail")
                    public String detail() { return "ok"; }
                }
                """;
        String antStarController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                @RequestMapping("/api/*/entries")
                public class AntStarController {
                    @GetMapping("/one")
                    public String one() { return "no"; }
                }
                """;
        String antQuestionController = """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                @RequestMapping("/api/?/entries")
                public class AntQuestionController {
                    @GetMapping("/two")
                    public String two() { return "no"; }
                }
                """;
        String defaultRestRepo = """
                package demo;
                import org.springframework.data.repository.CrudRepository;
                import org.springframework.data.rest.core.annotation.RepositoryRestResource;
                @RepositoryRestResource
                public interface WidgetRepository extends CrudRepository<String, Long> {
                    @RepositoryRestResource
                    interface OrderRepository extends CrudRepository<String, Long> {}
                }
                """;

        var module = ModuleDescriptor.create(REPO, ".", "app");
        var docsByPath = new LinkedHashMap<String, SourceDocument>();
        var files = new ArrayList<SnapshotFile>();
        var docs = new ArrayList<SourceDocument>();
        var sourceInputs = new ArrayList<SourceInput>();
        var raw = new TreeMap<String, String>();
        raw.put("src/main/java/demo/RegexPrefixController.java", regexController);
        raw.put("src/main/java/demo/QuantifierPrefixController.java", quantifierController);
        raw.put("src/main/java/demo/AntStarController.java", antStarController);
        raw.put("src/main/java/demo/AntQuestionController.java", antQuestionController);
        raw.put("src/main/java/demo/WidgetRepository.java", defaultRestRepo);
        for (var e : raw.entrySet()) {
            byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
            var doc = SourceDocument.create(REPO, module, e.getKey(), ContentDigest.sha256(bytes), SourceClassification.MAIN);
            docs.add(doc);
            files.add(SnapshotFile.from(doc));
            sourceInputs.add(new SourceInput(doc, bytes));
            docsByPath.put(e.getKey(), doc);
        }

        var snapshot = RepositorySnapshot.create(REPO, Optional.empty(), false, files, docs);
        var platform = PlatformInput.create(21, "21", "test", List.of(
                new PlatformInput.Artifact("java.base.jmod", ContentDigest.sha256Utf8("jbase"),
                        Path.of("java.base.jmod"), PlatformInput.Format.JMOD)));
        var plan = new FrontendPlan(Optional.of(21), Optional.of(21), false,
                ContentDigest.sha256Utf8("cp"), ContentDigest.sha256Utf8("dec"));
        var options = FrontendRequest.options(plan, module.identity(), SourceClassification.MAIN, docs, platform);
        var comp = new ManifestComponent(PROVIDER, ContentDigest.sha256Utf8("comp"));
        var manifest = AnalysisManifest.create(PROVIDER, snapshot, List.of(module), List.of(platform.entry()),
                AnalysisConfiguration.create(PROVIDER, options), comp, comp, comp);
        var request = new FrontendRequest(manifest, module.identity(), SourceClassification.MAIN,
                plan, sourceInputs, platform, List.of());

        var scope = EntityScope.project(module.identity());
        var declarations = new ArrayList<DeclarationRecord>();
        var typeDecls = new ArrayList<TypeDeclarationRecord>();
        var anns = new ArrayList<AnnotationUseRecord>();
        var rels = new ArrayList<RelationshipOccurrence>();

        var regexDoc = docsByPath.get("src/main/java/demo/RegexPrefixController.java");
        var regexType = typeEntity(scope, regexDoc, "demo", "RegexPrefixController", 7);
        var regexList = methodEntity(scope, regexDoc, "demo", "RegexPrefixController", "list", 9);
        var regexOne = methodEntity(scope, regexDoc, "demo", "RegexPrefixController", "one", 11);
        addController(declarations, typeDecls, regexType, "public class RegexPrefixController {}");
        addMethod(declarations, rels, regexType, regexList, "public String list()");
        addMethod(declarations, rels, regexType, regexOne, "public String one()");
        anns.add(ann(regexDoc, regexType.identity(), 5, 200, "@RestController"));
        anns.add(ann(regexDoc, regexType.identity(), 6, 201, "@RequestMapping(\"/resources/{ownerId:.*}/entries\")"));
        anns.add(ann(regexDoc, regexList.identity(), 8, 202, "@GetMapping"));
        anns.add(ann(regexDoc, regexOne.identity(), 10, 203, "@GetMapping(\"/{entryId:.*}\")"));

        var quantDoc = docsByPath.get("src/main/java/demo/QuantifierPrefixController.java");
        var quantType = typeEntity(scope, quantDoc, "demo", "QuantifierPrefixController", 7);
        var quantDetail = methodEntity(scope, quantDoc, "demo", "QuantifierPrefixController", "detail", 9);
        addController(declarations, typeDecls, quantType, "public class QuantifierPrefixController {}");
        addMethod(declarations, rels, quantType, quantDetail, "public String detail()");
        anns.add(ann(quantDoc, quantType.identity(), 5, 204, "@RestController"));
        anns.add(ann(quantDoc, quantType.identity(), 6, 205, "@RequestMapping(\"/records/{id:[0-9]{1,4}}\")"));
        anns.add(ann(quantDoc, quantDetail.identity(), 8, 206, "@GetMapping(\"/detail\")"));

        var starDoc = docsByPath.get("src/main/java/demo/AntStarController.java");
        var starType = typeEntity(scope, starDoc, "demo", "AntStarController", 7);
        var starOne = methodEntity(scope, starDoc, "demo", "AntStarController", "one", 9);
        addController(declarations, typeDecls, starType, "public class AntStarController {}");
        addMethod(declarations, rels, starType, starOne, "public String one()");
        anns.add(ann(starDoc, starType.identity(), 5, 207, "@RestController"));
        anns.add(ann(starDoc, starType.identity(), 6, 208, "@RequestMapping(\"/api/*/entries\")"));
        anns.add(ann(starDoc, starOne.identity(), 8, 209, "@GetMapping(\"/one\")"));

        var qDoc = docsByPath.get("src/main/java/demo/AntQuestionController.java");
        var qType = typeEntity(scope, qDoc, "demo", "AntQuestionController", 7);
        var qTwo = methodEntity(scope, qDoc, "demo", "AntQuestionController", "two", 9);
        addController(declarations, typeDecls, qType, "public class AntQuestionController {}");
        addMethod(declarations, rels, qType, qTwo, "public String two()");
        anns.add(ann(qDoc, qType.identity(), 5, 210, "@RestController"));
        anns.add(ann(qDoc, qType.identity(), 6, 211, "@RequestMapping(\"/api/?/entries\")"));
        anns.add(ann(qDoc, qTwo.identity(), 8, 212, "@GetMapping(\"/two\")"));

        var repoDoc = docsByPath.get("src/main/java/demo/WidgetRepository.java");
        var widgetRepo = typeEntity(scope, repoDoc, "demo", "WidgetRepository", 5);
        declarations.add(new DeclarationRecord(widgetRepo, "public interface WidgetRepository extends CrudRepository<String, Long> {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(widgetRepo.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        anns.add(ann(repoDoc, widgetRepo.identity(), 4, 213, "@RepositoryRestResource"));

        var memberRepo = Entity.create(EntityOrigin.PROJECT, scope, EntityKind.TYPE,
                JavaSymbolName.memberType(JavaSymbolName.topLevelType("demo", "WidgetRepository"), "OrderRepository").canonicalName(),
                Optional.of(new SourceSpan(repoDoc.identity(), 7, 5, 7, 30)));
        declarations.add(new DeclarationRecord(memberRepo, "interface OrderRepository extends CrudRepository<String, Long> {}", SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(memberRepo.identity(), TypeDeclarationRecord.Kind.INTERFACE, true, true));
        anns.add(ann(repoDoc, memberRepo.identity(), 6, 214, "@RepositoryRestResource"));

        var observations = rels.stream()
                .map(occ -> new ObservationRecord(occ.span().document(), occ.relationship().kind(),
                        Optional.of(occ.span()), SemanticStatus.RESOLVED,
                        ObservationRecord.EvidenceState.VERIFIED, ObservationRecord.EvidenceState.VERIFIED,
                        Optional.of(occ.identity()), occ.relationship().kind().value(), List.of()))
                .toList();
        var outcomes = docs.stream()
                .map(d -> new SourceOutcome(d.identity(), SourceOutcome.State.PROCESSED, List.of()))
                .toList();
        var countsByKind = new HashMap<String, Integer>();
        for (var occ : rels) {
            countsByKind.merge(occ.relationship().kind().value(), 1, Integer::sum);
        }
        var coverage = FrontendRequest.CATEGORIES.stream()
                .map(c -> {
                    int cnt = countsByKind.getOrDefault("java." + c, 0);
                    return new CategoryCoverage(new RelationshipKind("java." + c), CategoryCoverage.Support.IMPLEMENTED,
                            cnt, cnt, 0);
                })
                .toList();
        var frontend = new FrontendResult(manifest.identity(), PROVIDER, FrontendResult.State.COMPLETED,
                declarations, rels, observations, outcomes, coverage, List.of(), List.of(), anns, List.of(), typeDecls);

        var framework = new SpringFrameworkEvidence(false, Optional.of(plan.classpathManifest()), List.of());
        var evidence = new SpringSourceEvidence(request, frontend, framework,
                SpringFrameworkEvidence.ValidationMode.COMPATIBLE_FAMILY_OR_SOURCE_SCOPED);
        var result = WebRouteMapper.map(evidence, Map.of(), 100);

        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/resources/{ownerId:.*}/entries")
                && r.methods().equals(List.of("GET"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/resources/{ownerId:.*}/entries/{entryId:.*}")
                && r.methods().equals(List.of("GET"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.path().equals("/records/{id:[0-9]{1,4}}/detail")
                && r.methods().equals(List.of("GET"))));

        // Negative controls: Ant wildcard prefixes must stay UNKNOWN (ROUTE_UNSUPPORTED)
        assertFalse(result.routes().stream().anyMatch(r -> r.path().contains("/api/")),
                "Ant wildcard class prefixes must not produce routes: " + result.routes());
        var starRow = result.rows().stream().filter(r -> r.handler().equals(starOne.identity())).findFirst().orElseThrow();
        assertEquals(WebRouteMapper.Status.UNKNOWN, starRow.status());
        var qRow = result.rows().stream().filter(r -> r.handler().equals(qTwo.identity())).findFirst().orElseThrow();
        assertEquals(WebRouteMapper.Status.UNKNOWN, qRow.status());

        // Default @RepositoryRestResource derives /widgets and /orders cleanly without raw canonical strings
        assertFalse(result.routes().stream().anyMatch(r -> r.path().contains("java:v1:")),
                "Raw canonical names must never leak into HTTP route paths: " + result.routes());
        assertTrue(result.routes().stream().anyMatch(r -> r.controller().equals(widgetRepo.identity())
                && r.path().equals("/widgets") && r.methods().equals(List.of("GET", "POST"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.controller().equals(widgetRepo.identity())
                && r.path().equals("/widgets/{id}") && r.methods().equals(List.of("DELETE", "GET", "PATCH", "PUT"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.controller().equals(memberRepo.identity())
                && r.path().equals("/orders") && r.methods().equals(List.of("GET", "POST"))));
        assertTrue(result.routes().stream().anyMatch(r -> r.controller().equals(memberRepo.identity())
                && r.path().equals("/orders/{id}") && r.methods().equals(List.of("DELETE", "GET", "PATCH", "PUT"))));
    }

    private static Entity typeEntity(EntityScope scope, SourceDocument doc, String pkg, String name, int line) {
        return Entity.create(EntityOrigin.PROJECT, scope, EntityKind.TYPE,
                JavaSymbolName.topLevelType(pkg, name).canonicalName(),
                Optional.of(new SourceSpan(doc.identity(), line, 1, line, 20)));
    }

    private static Entity methodEntity(EntityScope scope, SourceDocument doc, String pkg, String typeName, String method, int line) {
        return Entity.create(EntityOrigin.PROJECT, scope, EntityKind.METHOD,
                JavaSymbolName.method(JavaSymbolName.topLevelType(pkg, typeName), method, List.of()).canonicalName(),
                Optional.of(new SourceSpan(doc.identity(), line, 5, line, 25)));
    }

    private static void addController(List<DeclarationRecord> declarations, List<TypeDeclarationRecord> typeDecls,
                                      Entity type, String spelling) {
        declarations.add(new DeclarationRecord(type, spelling, SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        typeDecls.add(new TypeDeclarationRecord(type.identity(), TypeDeclarationRecord.Kind.CLASS, false, true));
    }

    private static void addMethod(List<DeclarationRecord> declarations, List<RelationshipOccurrence> rels,
                                  Entity owner, Entity method, String spelling) {
        declarations.add(new DeclarationRecord(method, spelling, SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
        rels.add(RelationshipOccurrence.create(
                SemanticRelationship.create(owner.identity(), new RelationshipKind("java.declares"),
                        new RelationshipTarget.Resolved(method.identity())),
                method.declaration().orElseThrow(), 0, SemanticStatus.RESOLVED, DIRECT, List.of(), List.of()));
    }

    private static AnnotationUseRecord ann(SourceDocument doc, EntityIdentity owner, int line, int idx, String spelling) {
        return new AnnotationUseRecord(
                "java:v1:[\"annotation-use\",\"demo.WebRoutes\"," + idx + "]",
                owner,
                new SourceSpan(doc.identity(), line, 1, line, Math.max(2, spelling.length())),
                "declaration-syntax",
                spelling);
    }
}

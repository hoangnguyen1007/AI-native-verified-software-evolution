package com.evolution.analysis.javaparser;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.identity.SnapshotIdentity;
import com.evolution.analysis.contract.semantic.SemanticStatus;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.evidence.EvidenceContext;
import com.evolution.analysis.frontend.FrontendResult;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.CompilationUnit;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PassiveGeneratedStubSynthesizerTest {
    @Test
    void lombokMemberDescriptorsCoverAllMajorAnnotations() {
        String code = """
                package com.acme.dto;
                import lombok.*;
                import lombok.extern.slf4j.Slf4j;
                @Data
                @Builder
                @AllArgsConstructor
                @NoArgsConstructor
                @With
                @Slf4j
                public class InvoiceDto {
                    private String id;
                    private boolean active;
                    private final int version = 1;
                }
                @Value
                class ImmutableKey {
                    String tenant;
                }
                """;
        CompilationUnit cu = new JavaParser().parse(code).getResult().orElseThrow();
        var descriptors = PassiveGeneratedStubSynthesizer.synthesizeLombokMemberDescriptors(cu);
        assertFalse(descriptors.isEmpty());
        assertTrue(descriptors.stream().allMatch(d -> d.trustTier() == TrustTier.SYNTHETIC_GENERATED_PASSIVE));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("getId")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("setId")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("isActive")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("withId")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("builder")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberName().equals("log")
                && d.returnType().equals("org.slf4j.Logger")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.InvoiceDto") && d.memberKind().equals("CONSTRUCTOR")
                && d.annotationName().equals("NoArgsConstructor")));
        assertTrue(descriptors.stream().anyMatch(d -> d.ownerFqn().equals("com.acme.dto.ImmutableKey") && d.memberName().equals("getTenant")));
    }

    @Test
    void mapStructAndLombokBuilderPassiveStubsResolveAcrossFilesWithoutInventingDeclarations() {
        var files = new LinkedHashMap<String, String>();
        files.put("org/mapstruct/Mapper.java", "package org.mapstruct; public @interface Mapper { String componentModel() default \"\"; }");
        files.put("lombok/Builder.java", "package lombok; public @interface Builder {}");
        files.put("com/acme/OrderMapper.java", """
                package com.acme;
                import org.mapstruct.Mapper;
                @Mapper(componentModel = "spring")
                public interface OrderMapper {
                    String mapCode(String input);
                }
                """);
        files.put("com/acme/OrderCommand.java", """
                package com.acme;
                import lombok.Builder;
                @Builder
                public class OrderCommand {
                    String code;
                }
                """);
        files.put("com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public String run() {
                        OrderMapper mapper = new OrderMapperImpl();
                        OrderCommandBuilder b = new OrderCommandBuilder().code("abc");
                        return mapper.mapCode("x") + String.valueOf(b);
                    }
                }
                """);

        var request = TestInputs.request(files, List.of());
        var frontend = new JavaParserFrontend();
        FrontendResult first = frontend.analyze(request);
        FrontendResult replay = frontend.analyze(request);

        assertEquals(first, replay, "Passive stub synthesis must replay bit-identically");
        assertTrue(first.diagnostics().stream().anyMatch(d -> d.code().equals("java.passive-generated-stub")
                && "SYNTHETIC_GENERATED_PASSIVE".equals(d.details().get("trustTier"))),
                "Expected java.passive-generated-stub INFO diagnostic with SYNTHETIC_GENERATED_PASSIVE metadata");
        assertTrue(first.declarations().stream().noneMatch(d ->
                d.entity().canonicalName().contains("OrderMapperImpl")
                        || d.entity().canonicalName().contains("OrderCommandBuilder")),
                "Passive synthetic stubs must never forge canonical PROJECT/DEPENDENCY DeclarationRecords");
        assertTrue(first.declarations().stream().noneMatch(d ->
                d.derivation().method().id().equals("java.passive-generated-stub")),
                "Canonical declarations must never carry passive stub derivation");
        assertTrue(first.occurrences().stream().anyMatch(o ->
                o.relationship().kind().value().equals("java.calls")
                        && o.status() == SemanticStatus.RESOLVED),
                "Expected resolved java.calls occurrence alongside passive stub synthesis");
    }

    @Test
    void existingRealImplementationPreventsPassiveStubOverride() {
        var files = new LinkedHashMap<String, String>();
        files.put("org/mapstruct/Mapper.java", "package org.mapstruct; public @interface Mapper {}");
        files.put("com/acme/ItemMapper.java", """
                package com.acme;
                import org.mapstruct.Mapper;
                @Mapper
                public interface ItemMapper {
                    String convert(String in);
                }
                """);
        files.put("com/acme/ItemMapperImpl.java", """
                package com.acme;
                public class ItemMapperImpl implements ItemMapper {
                    @Override public String convert(String in) { return in; }
                }
                """);

        var result = new JavaParserFrontend().analyze(TestInputs.request(files, List.of()));
        assertFalse(result.diagnostics().stream().anyMatch(d -> d.code().equals("java.passive-generated-stub")),
                "Real handwritten ItemMapperImpl must suppress passive stub synthesis");
        assertTrue(result.declarations().stream().anyMatch(d -> d.entity().canonicalName().contains("ItemMapperImpl")),
                "Real handwritten ItemMapperImpl must keep its canonical PROJECT declaration");
    }

    @Test
    void protobufAndOpenApiGeneratorsProduceValidParseableJavaAndTypedCapabilityGaps() {
        String proto = """
                syntax = "proto3";
                package acme.billing;
                option java_package = "com.example.billing.proto";
                option java_multiple_files = true;
                enum InvoiceStatus {
                    PENDING = 0;
                    PAID = 1;
                }
                message InvoiceRequest {
                    string invoice_id = 1;
                    repeated string line_items = 2;
                }
                message InvoiceResponse {
                    bool accepted = 1;
                }
                service BillingService {
                    rpc CreateInvoice(InvoiceRequest) returns (InvoiceResponse);
                }
                """;
        var protoStubs = PassiveGeneratedStubSynthesizer.synthesizeFromProto("billing/billing.proto", proto);
        assertEquals(4, protoStubs.size());
        assertTrue(protoStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.billing.proto.BillingServiceGrpc")));
        assertTrue(protoStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.billing.proto.InvoiceRequest")
                && s.javaSource().contains("getLineItems()")));
        var jp = new JavaParser();
        for (var stub : protoStubs) {
            assertEquals(TrustTier.SYNTHETIC_GENERATED_PASSIVE, stub.trustTier());
            assertTrue(jp.parse(stub.javaSource()).isSuccessful(), "Invalid generated proto stub: " + stub.qualifiedName());
        }

        String openApiYaml = """
                openapi: 3.0.3
                components:
                  schemas:
                    LedgerEntry:
                      type: object
                      properties:
                        entry_id:
                          type: integer
                          format: int64
                        description:
                          type: string
                paths:
                  /ledger:
                    post:
                      tags:
                        - Ledger
                      operationId: postLedgerEntry
                """;
        var yamlStubs = PassiveGeneratedStubSynthesizer.synthesizeFromOpenApi("api/openapi.yaml", openApiYaml, "com.example.api");
        assertTrue(yamlStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.api.model.LedgerEntry")
                && s.javaSource().contains("Long getEntryId()")));
        assertTrue(yamlStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.api.api.LedgerApi")
                && s.javaSource().contains("postLedgerEntry()")));
        for (var stub : yamlStubs) {
            assertTrue(jp.parse(stub.javaSource()).isSuccessful(), "Invalid OpenAPI YAML stub: " + stub.qualifiedName());
        }

        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "components": {
                    "schemas": {
                      "OrderSummary": {
                        "type": "object",
                        "properties": {
                          "items": { "type": "array", "items": { "type": "string" } }
                        }
                      }
                    }
                  },
                  "paths": {
                    "/orders": {
                      "get": { "tags": ["Orders"], "operationId": "listOrders" }
                    }
                  }
                }
                """;
        var jsonStubs = PassiveGeneratedStubSynthesizer.synthesizeFromOpenApi("openapi.json", openApiJson, "com.example.json");
        assertTrue(jsonStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.json.model.OrderSummary")));
        assertTrue(jsonStubs.stream().anyMatch(s -> s.qualifiedName().equals("com.example.json.api.OrdersApi")));
        for (var stub : jsonStubs) {
            assertTrue(jp.parse(stub.javaSource()).isSuccessful(), "Invalid OpenAPI JSON stub: " + stub.qualifiedName());
        }

        // Verify typed CapabilityGapRecord creation via synthesizer
        var synth = new PassiveGeneratedStubSynthesizer();
        CompilationUnit mapperCu = jp.parse("package p; import org.mapstruct.Mapper; @Mapper interface FooMapper {}").getResult().orElseThrow();
        synth.observeUnit(mapperCu);
        var env = new ResolutionEnvironment(TestInputs.request("package p; class Holder {}"));
        synth.populate(TestInputs.request("package p; class Holder {}"), env, jp);
        assertEquals(1, synth.synthesizedCount());
        CapabilityGapRecord gap = synth.toCapabilityGap(
                EvidenceContext.forSnapshot(new SnapshotIdentity("snapshot:" + ContentDigest.sha256Utf8("snap").value())),
                TestInputs.MODULE.identity());
        assertEquals(PassiveGeneratedStubSynthesizer.REASON_CODE, gap.reasonCode());
        assertTrue(gap.limitations().contains("trustTier=SYNTHETIC_GENERATED_PASSIVE"));
        assertTrue(gap.limitations().contains("stub=p.FooMapperImpl"));
    }
}

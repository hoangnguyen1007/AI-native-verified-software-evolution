package com.evolution.backend.analysis;

import com.evolution.analysis.graph.InMemoryGraphStore;
import com.evolution.backend.query.PublishedReports;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RepositoryConnectionsTest {
    @TempDir Path root;
    @Test void sealedRemoteReplayReleasesTheAcquisitionWriterBeforePlanning()throws Exception{
        var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var repo=com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate("https://example.test/captured.git");
        var blocker=new AnalysisJobs.Registration(new AnalysisJobs.Setup("held",repo,21,false,Optional.empty(),Optional.empty()),control->{held.countDown();release.await(30,java.util.concurrent.TimeUnit.SECONDS);return new AnalysisJobs.Outcome(AnalysisJobs.Completion.EMPTY,Optional.empty(),List.of(),List.of(),Optional.empty(),Optional.empty());});
        var graphs=new InMemoryGraphStore();
        try(var jobs=new AnalysisJobs(List.of(blocker),graphs,new PublishedReports(),new AnalysisJobs.Limits(1,4,64,0,1_000))){
            jobs.submit("held","block");assertTrue(held.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var connections=new RepositoryConnections(jobs,Path.of(System.getProperty("java.home")),21,root,root,Optional.empty(),root.resolve("missing-git").toString());
            var selection=connections.connect("https://example.test/captured.git",Optional.empty());var job=jobs.submit(selection.setup(),"remote").job();
            var content=new com.evolution.analysis.filesystem.StreamingContentStore(root.resolve("acquisition/content"));
            var request=new com.evolution.analysis.acquisition.streaming.StreamingAcquisitionRequest(repo,Optional.empty(),false,List.of());
            var pin=content.put(new java.io.ByteArrayInputStream("1".repeat(40).getBytes(java.nio.charset.StandardCharsets.US_ASCII)),()->false);
            var source=content.put(new java.io.ByteArrayInputStream("class Captured {}".getBytes(java.nio.charset.StandardCharsets.UTF_8)),()->false);
            try(var inventory=new com.evolution.analysis.filesystem.SqliteInventoryStore(root.resolve("acquisition/metadata"),content)){
                var row=inventory.create(job.id(),com.evolution.analysis.contract.serialization.CanonicalJson.sha256(List.of(request.identity(),"https://example.test/captured.git","HEAD")),Optional.of(pin));
                inventory.entries(job.id(),List.of(new com.evolution.analysis.filesystem.SqliteInventoryStore.Observation(new com.evolution.analysis.acquisition.streaming.InventoryEntry(com.evolution.analysis.acquisition.streaming.LogicalPath.utf8("Captured.java"),com.evolution.analysis.acquisition.streaming.InventoryEntry.Kind.FILE,"100644",com.evolution.analysis.acquisition.streaming.InventoryEntry.Population.SOURCE,com.evolution.analysis.acquisition.streaming.InventoryEntry.Disposition.ACQUIRED,Optional.of(source),Optional.empty(),Optional.empty(),List.of(),Optional.empty()),"captured-fixture")));
                row=inventory.transition(job.id(),row.revision(),com.evolution.analysis.acquisition.streaming.JobJournal.State.RUNNING,"FRONTIER_CLOSED",Optional.of(pin));
                inventory.seal(job.id(),repo,request.identity());inventory.transition(job.id(),row.revision(),com.evolution.analysis.acquisition.streaming.JobJournal.State.COMPLETE,"PINNED_COMMIT",Optional.of(pin));
            }
            release.countDown();long deadline=System.nanoTime()+90_000_000_000L;
            while(!AnalysisJobs.terminal(job.state())&&System.nanoTime()<deadline){Thread.sleep(20);job=jobs.get(UUID.fromString(job.id()));}
            assertEquals(AnalysisJobs.State.PARTIAL,job.state(),()->com.evolution.analysis.contract.serialization.CanonicalJson.write(jobs.history(50,Optional.empty())));
            assertEquals(1,graphs.load(job.result().orElseThrow().graph().orElseThrow()).orElseThrow().nodes().stream().filter(node->node.kind().equals("TYPE")).count());
        }finally{release.countDown();}
    }
    @Test void connectsActualLocalDirectoriesAndReusesTheSameSelection() throws Exception {
        var source = Files.createDirectory(root.resolve("application"));
        var cache = Files.createDirectory(root.resolve("cache"));
        try (var jobs = new AnalysisJobs(List.of(),new InMemoryGraphStore(),new PublishedReports(),AnalysisJobs.Limits.defaults())) {
            var connections = new RepositoryConnections(jobs,Path.of(System.getProperty("java.home")),21,cache,root,Optional.empty());
            var first = connections.connect(source.toString(),Optional.empty());
            assertEquals("application",first.label());
            assertEquals("LOCAL",first.kind());
            assertEquals(first,connections.connect(source.toString(),Optional.empty()));
            assertEquals(1,jobs.setups().size());
            assertThrows(IllegalArgumentException.class,() -> connections.connect(root.resolve("missing").toString(),Optional.empty()));
            assertThrows(IllegalArgumentException.class,() -> connections.connect(root.resolve("cache").toString(),Optional.of("x".repeat(262145))));
        }
    }
    @Test void disconnectsRepositoryAndCleansCatalogOnDisk() throws Exception {
        var source = Files.createDirectory(root.resolve("to-delete"));
        var cache = Files.createDirectory(root.resolve("cache-delete"));
        try (var jobs = new AnalysisJobs(List.of(), new InMemoryGraphStore(), new PublishedReports(), AnalysisJobs.Limits.defaults())) {
            var connections = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21, cache, root, Optional.empty());
            var conn = connections.connect(source.toString(), Optional.empty());
            assertEquals(1, connections.list().size());
            assertEquals(1, jobs.setups().size());

            connections.disconnect(conn.setup());
            assertEquals(0, connections.list().size());
            assertEquals(0, jobs.setups().size());
        }
        try (var jobs = new AnalysisJobs(List.of(), new InMemoryGraphStore(), new PublishedReports(), AnalysisJobs.Limits.defaults())) {
            var connections = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21, cache, root, Optional.empty());
            assertEquals(0, connections.list().size());
            assertEquals(0, jobs.setups().size());
        }
    }
    @Test void rejectsCredentialedLocalNetworkAndExecutableRemoteOperands() {
        for (var source : List.of("http://github.com/team/repo","https://user:secret@github.com/team/repo",
                "ssh://git@github.com/team/repo","https://127.0.0.1/repo","https://github.com:444/team/repo",
                "https://github.com/team/repo?token=secret","https://github.com/team/../repo","https://github.com/team/repo#main",
                "https://github.com/team/repo%2fother","git@github.com:team/repo")) {
            assertThrows(IllegalArgumentException.class,() -> RepositoryConnections.remote(source),source);
        }
        assertEquals("https://github.com/team/repo",RepositoryConnections.remote("https://github.com/team/repo"));
        assertEquals("https://self-hosted.example/repo",RepositoryConnections.remote("https://self-hosted.example/repo"));
        assertEquals("https://gitlab.com/team/sub/repo.git",RepositoryConnections.remote("https://gitlab.com/team/sub/repo.git"));
    }
    @Test void unavailableGitRetainsDeterministicAcquisitionDiagnosticsWithoutInventingASnapshot() throws Exception {
        try (var jobs=new AnalysisJobs(List.of(),new InMemoryGraphStore(),new PublishedReports(),AnalysisJobs.Limits.defaults())) {
            var connections=new RepositoryConnections(jobs,Path.of(System.getProperty("java.home")),21,root,root,Optional.empty(),root.resolve("missing-git").toString());
            var selection=connections.connect("https://github.com/team/repo",Optional.empty());
            AnalysisJobs.Result previous=null;
            for (String key : List.of("first","replay")) {
                var job=jobs.submit(selection.setup(),key).job(); long end=System.nanoTime()+5_000_000_000L;
                while (!AnalysisJobs.terminal(job.state()) && System.nanoTime()<end) { Thread.sleep(10); job=jobs.get(UUID.fromString(job.id())); }
                assertEquals(AnalysisJobs.State.FAILED,job.state());
                var result=job.result().orElseThrow(); assertTrue(result.graph().isEmpty()); assertTrue(result.snapshot().isEmpty());
                assertEquals(1,result.inputProblemCount());
                var problems=jobs.inputProblems(UUID.fromString(job.id()),50,Optional.empty());
                assertEquals("source.git-cas",problems.items().getFirst().provider().id());
                assertEquals("m8.4-v2",problems.items().getFirst().provider().version());
                assertEquals("GIT_ACQUISITION_UNAVAILABLE",problems.items().getFirst().problem().subject());
                if (previous!=null) assertEquals(previous,result); previous=result;
            }
        }
    }
    @Test void configuredInternalHttpsEndpointKeepsItsExactPathAndPort()throws Exception{
        var policy=new com.evolution.analysis.filesystem.GitHostPolicy(Set.of("internal.example"),Map.of(),host->new java.net.InetAddress[]{java.net.InetAddress.getLoopbackAddress()},uri->Optional.empty());
        try(var jobs=new AnalysisJobs(List.of(),new InMemoryGraphStore(),new PublishedReports(),AnalysisJobs.Limits.defaults())){
            var connections=new RepositoryConnections(jobs,Path.of(System.getProperty("java.home")),21,root,root,Optional.empty(),"git",policy);
            String source="https://internal.example:8443/repositories/project";
            assertEquals(com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate(source),connections.connect(source,Optional.empty()).repository());
        }
    }

    @Test void disconnectRejectsRunningJobWithoutRemovingConnection() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var repo = com.evolution.analysis.contract.identity.RepositoryIdentity.fromCanonicalCoordinate("urn:test:active-disconnect");
        var reg = new AnalysisJobs.Registration(
                new AnalysisJobs.Setup("active", repo, 21, false, Optional.empty(), Optional.empty()),
                control -> {
                    entered.countDown();
                    release.await(30, java.util.concurrent.TimeUnit.SECONDS);
                    return new AnalysisJobs.Outcome(AnalysisJobs.Completion.EMPTY, Optional.empty(), List.of(), List.of(),
                            Optional.empty(), Optional.empty());
                });
        try (var jobs = new AnalysisJobs(List.of(reg), new InMemoryGraphStore(), new PublishedReports(),
                AnalysisJobs.Limits.defaults())) {
            var connections = new RepositoryConnections(jobs, Path.of(System.getProperty("java.home")), 21, root, root,
                    Optional.empty());
            connections.describe("active", "active", "LOCAL", repo);
            var job = jobs.submit("active", "run-1").job();
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

            var rejected = assertThrows(AnalysisJobs.Rejected.class, () -> connections.disconnect("active"));
            assertEquals("JOB_RUNNING", rejected.code());
            assertTrue(connections.has("active"), "Connection must remain intact when unregister rejects a running job");
            assertEquals(1, jobs.setups().size());

            release.countDown();
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (!AnalysisJobs.terminal(jobs.get(UUID.fromString(job.id())).state()) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            connections.disconnect("active");
            assertFalse(connections.has("active"));
            assertEquals(0, jobs.setups().size());
        } finally {
            release.countDown();
        }
    }

    @Test void sanitizeRemoteCodePreservesTypedAndHttpCodesWithoutLeakingPathsOrSecrets() {
        assertEquals("GIT_NOT_FOUND", RepositoryConnections.sanitizeRemoteCode("GIT_NOT_FOUND"));
        assertEquals("GIT_ACCESS_REQUIRED", RepositoryConnections.sanitizeRemoteCode("GIT_ACCESS_REQUIRED"));
        assertEquals("REMOTE_HTTP_404", RepositoryConnections.sanitizeRemoteCode("remote returned HTTP 404 for https://user:secret@host/repo"));
        assertEquals("REMOTE_HTTP_503", RepositoryConnections.sanitizeRemoteCode("Upstream HTTP 503 Service Unavailable"));
        assertEquals("REMOTE_FETCH_FAILED", RepositoryConnections.sanitizeRemoteCode("C:/private/secret/path failed"));
        assertEquals("REMOTE_FETCH_FAILED", RepositoryConnections.sanitizeRemoteCode(""));
    }
}

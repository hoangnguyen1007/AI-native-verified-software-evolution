package com.evolution.analysis.filesystem;

import com.evolution.analysis.acquisition.*;
import com.evolution.analysis.acquisition.streaming.*;
import com.evolution.analysis.concurrent.BoundedTasks;
import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.source.*;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.*;
import static com.evolution.analysis.acquisition.streaming.InventoryEntry.*;

/** Comprehensive local capture: iterative streaming traversal, persisted frontier, captured immutable bytes.
 * Local filesystems supply mutation detection, not an atomic filesystem snapshot. */
public final class StreamingRepositoryAcquirer {
    private static final int BATCH_LIMIT = 1024;
    private static final int PARALLEL_VERIFY_MIN_FILES = 24;
    private static final long PARALLEL_VERIFY_MIN_BYTES = 262_144L;

    public record Receipt(String revision, JobJournal.State state, Optional<InventoryManifest> manifest, String reason) {}

    public record FileDelta(
            String baseRevision,
            long addedFiles,
            long modifiedFiles,
            long deletedFiles,
            long unchangedFiles,
            long racyRehashedFiles,
            Set<String> addedPaths,
            Set<String> modifiedPaths,
            Set<String> deletedPaths) {
        public FileDelta {
            Objects.requireNonNull(baseRevision);
            addedPaths = Set.copyOf(addedPaths);
            modifiedPaths = Set.copyOf(modifiedPaths);
            deletedPaths = Set.copyOf(deletedPaths);
        }

        public boolean isEmpty() {
            return addedFiles == 0 && modifiedFiles == 0 && deletedFiles == 0;
        }

        public long totalChanged() {
            return addedFiles + modifiedFiles + deletedFiles;
        }
    }

    public record IncrementalReceipt(
            Receipt receipt,
            boolean incrementalUsed,
            String fallbackReason,
            Optional<FileDelta> delta) {
        public IncrementalReceipt {
            Objects.requireNonNull(receipt);
            fallbackReason = fallbackReason == null ? "" : fallbackReason;
            delta = delta == null ? Optional.empty() : delta;
        }
    }

    private static final long RACY_GIT_GUARD_MS = 2_000L;
    private final StreamingContentStore content;
    private final SqliteInventoryStore inventory;

    public StreamingRepositoryAcquirer(StreamingContentStore content, SqliteInventoryStore inventory) {
        this.content = content;
        this.inventory = inventory;
    }

    public Receipt acquire(Path selectedRoot, String revision, StreamingAcquisitionRequest request, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(cancelled);
        var job = inventory.create(revision, request.identity(), Optional.empty());
        if (job.state() == JobJournal.State.COMPLETE) {
            return inventory.verifySeal(revision, cancelled)
                    ? new Receipt(revision, job.state(), inventory.manifest(revision), "")
                    : new Receipt(revision, JobJournal.State.WAITING_FOR_INPUT, Optional.empty(), "SEALED_CONTENT_UNAVAILABLE");
        }
        if (job.state() == JobJournal.State.CANCELLED || job.state() == JobJournal.State.FAILED) {
            return new Receipt(revision, job.state(), Optional.empty(), job.reason());
        }
        boolean freshRevision = job.revision() == 0;
        job = inventory.transition(revision, job.revision(), JobJournal.State.RUNNING, "", Optional.empty());
        try {
            var sealed = inventory.manifest(revision);
            if (sealed.isPresent()) {
                var payload = content.put(new ByteArrayInputStream(CanonicalJson.write(sealed.orElseThrow()).getBytes(java.nio.charset.StandardCharsets.UTF_8)), cancelled);
                inventory.transition(revision, job.revision(), JobJournal.State.COMPLETE, "", Optional.of(payload));
                return new Receipt(revision, JobJournal.State.COMPLETE, sealed, "");
            }
            Path root = selectedRoot.toAbsolutePath().normalize();
            StreamingContentStore.safe(root);
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.equals(root.toRealPath()))
                throw new IOException("ROOT_UNAVAILABLE");

            var batch = new ArrayList<SqliteInventoryStore.Observation>(BATCH_LIMIT);
            var small = new LinkedHashMap<ContentHandle, byte[]>(SmallBlobPacks.MAX_ROWS * 2);
            var verifiedInRun = new HashSet<ContentHandle>(1024);

            class Frame implements AutoCloseable {
                final Path path; final String logical; final BasicFileAttributes before; final DirectoryStream<Path> stream; final Iterator<Path> iterator;
                Frame(Path path, String logical, BasicFileAttributes knownBefore) throws IOException {
                    this.path = path;
                    this.logical = logical;
                    this.before = knownBefore != null ? knownBefore : childAttributes(path);
                    if (this.before.isSymbolicLink() || this.before.isOther()) throw new IOException("UNSAFE_PATH");
                    this.stream = Files.newDirectoryStream(path);
                    this.iterator = stream.iterator();
                }
                public void close() throws IOException { stream.close(); }
            }

            var stack = new ArrayDeque<Frame>();
            stack.push(new Frame(root, "", null));
            try {
                while (!stack.isEmpty()) {
                    check(cancelled);
                    var frame = stack.peek();
                    if (!frame.iterator.hasNext()) {
                        if (!stamp(frame.before).equals(stamp(childAttributes(frame.path)))) {
                            if (frame.logical.isEmpty()) throw new IOException("SOURCE_DIRECTORY_CHANGED");
                            batch.add(new SqliteInventoryStore.Observation(gap(logicalPath(root, frame.path, false), Kind.DIRECTORY, "DIRECTORY_CHANGED"), ""));
                        }
                        frame.close();
                        stack.pop();
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    Path file = frame.iterator.next();
                    BasicFileAttributes attrs;
                    try {
                        attrs = childAttributes(file);
                    } catch (IOException unavailable) {
                        LogicalPath fallbackPath = logicalPath(root, file, Files.isSymbolicLink(file));
                        batch.add(new SqliteInventoryStore.Observation(gap(fallbackPath, Kind.SPECIAL, "ENTRY_UNAVAILABLE"), ""));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    boolean isSymlink = attrs.isSymbolicLink();
                    LogicalPath path = logicalPath(root, file, isSymlink);
                    String logical = path.utf8().orElse("raw-name-" + path.key());
                    // Windows junctions report isDirectory()==true && isOther()==true; treat reparse points as non-directory special/unsafe.
                    Kind kind = isSymlink ? Kind.SYMBOLIC_LINK
                            : (attrs.isDirectory() && !attrs.isOther()) ? Kind.DIRECTORY
                            : (attrs.isRegularFile() && !attrs.isOther()) ? Kind.FILE
                            : Kind.SPECIAL;
                    InventoryEntry entry;
                    if (request.excludes(logical)) {
                        entry = new InventoryEntry(path, kind, "", classify(logical), Disposition.EXCLUDED, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                    } else if (kind == Kind.DIRECTORY) {
                        entry = new InventoryEntry(path, kind, "040000", classify(logical), Disposition.ACQUIRED, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                        batch.add(new SqliteInventoryStore.Observation(entry, stamp(attrs)));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        try {
                            stack.push(new Frame(file, logical, attrs));
                        } catch (IOException unavailable) {
                            batch.add(new SqliteInventoryStore.Observation(gap(path, kind, "DIRECTORY_UNAVAILABLE"), ""));
                            flushIfFull(revision, batch, small, verifiedInRun);
                        }
                        continue;
                    } else if (kind == Kind.FILE) {
                        var previous = freshRevision ? Optional.<SqliteInventoryStore.Observation>empty() : inventory.observation(revision, path);
                        var handle = Optional.<ContentHandle>empty();
                        if (previous.isPresent() && previous.orElseThrow().stamp().equals(stamp(attrs)) && previous.orElseThrow().entry().content().isPresent()) {
                            var captured = previous.orElseThrow().entry().content().orElseThrow();
                            if ((verifiedInRun.contains(captured) || content.verify(captured, cancelled)) && matches(file, captured, cancelled)) {
                                verifiedInRun.add(captured);
                                handle = Optional.of(captured);
                            } else if (previous.orElseThrow().entry().disposition() == Disposition.ACQUIRED) {
                                throw new IOException("SOURCE_CHANGED_SINCE_CHECKPOINT");
                            }
                        }
                        try {
                            if (handle.isEmpty()) {
                                handle = Optional.of(captureFile(file, attrs.size(), small, verifiedInRun, cancelled));
                            }
                            if (!stamp(attrs).equals(stamp(childAttributes(file))) || handle.orElseThrow().size() != attrs.size())
                                throw new IOException("SOURCE_CHANGED_DURING_READ");
                            entry = new InventoryEntry(path, kind, "100644", classify(logical), Disposition.ACQUIRED, handle, Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                            if (isLfsPointer(handle.orElseThrow(), small))
                                entry = new InventoryEntry(path, kind, "100644", classify(logical), Disposition.GAP, handle, Optional.empty(), Optional.empty(), List.of(), Optional.of("LFS_OBJECT_REQUIRED"));
                        } catch (IOException failure) {
                            if (isStorageFailure(failure)) throw failure;
                            entry = gap(path, kind, "FILE_UNAVAILABLE_OR_CHANGED");
                        }
                    } else if (kind == Kind.SYMBOLIC_LINK) {
                        String target = Files.readSymbolicLink(file).toString();
                        byte[] linkBytes = target.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        var handle = captureBytes(linkBytes, small, verifiedInRun, cancelled);
                        Path destination = file.getParent().resolve(target).normalize();
                        boolean contained = !Path.of(target).isAbsolute() && destination.startsWith(root);
                        entry = new InventoryEntry(path, kind, "120000", classify(logical), contained ? Disposition.ACQUIRED : Disposition.GAP, Optional.of(handle), Optional.of(target), Optional.empty(), List.of(), contained ? Optional.empty() : Optional.of("LINK_OUTSIDE_SELECTION"));
                    } else {
                        if (attrs.isOther() && attrs.isDirectory()) throw new IOException("UNSAFE_PATH");
                        entry = gap(path, kind, "NON_REGULAR_ENTRY");
                    }
                    batch.add(new SqliteInventoryStore.Observation(entry, stamp(attrs)));
                    flushIfFull(revision, batch, small, verifiedInRun);
                }
            } finally {
                for (var frame : stack) frame.close();
                flush(revision, batch, small, verifiedInRun);
            }

            // A second stat/hash pass detects changes to previously visited regions, including deleted entries and same-size/mtime mutations.
            int verifyWorkers = BoundedTasks.automaticWorkers();
            int maxPendingVerify = verifyWorkers * 4;
            try (var pool = verifyWorkers > 1 ? new BoundedTasks(verifyWorkers, maxPendingVerify, "evo-intake-verify", cancelled) : null) {
                Optional<String> cursor = Optional.empty();
                do {
                    var page = inventory.observationPage(revision, 512, cursor);
                    int acquiredFiles = 0;
                    long pageFileBytes = 0;
                    for (var observed : page.entries()) {
                        check(cancelled);
                        var entry = observed.entry();
                        if (entry.disposition() == Disposition.ACQUIRED && entry.kind() == Kind.FILE) {
                            acquiredFiles++;
                            pageFileBytes += entry.content().map(ContentHandle::size).orElse(0L);
                        }
                    }
                    boolean parallelPage = pool != null && acquiredFiles >= PARALLEL_VERIFY_MIN_FILES && pageFileBytes >= PARALLEL_VERIFY_MIN_BYTES;
                    if (parallelPage) {
                        var tasks = new ArrayDeque<VerifyItem>(maxPendingVerify);
                        for (var observed : page.entries()) {
                            var entry = observed.entry();
                            if (entry.disposition() != Disposition.ACQUIRED) continue;
                            Path file = physicalPath(root, entry.path());
                            if (entry.kind() == Kind.FILE) {
                                if (tasks.size() >= maxPendingVerify) {
                                    var completed = tasks.removeFirst();
                                    if (!completed.task().await()) {
                                        batch.add(new SqliteInventoryStore.Observation(gap(completed.entry().path(), completed.entry().kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                                        flushIfFull(revision, batch, small, verifiedInRun);
                                    }
                                }
                                ContentHandle expected = entry.content().orElseThrow();
                                String expectedStamp = observed.stamp();
                                tasks.addLast(new VerifyItem(entry, pool.submit(() -> {
                                    try {
                                        var currentAttrs = childAttributes(file);
                                        if (currentAttrs.isOther() && currentAttrs.isDirectory()) return false;
                                        return expectedStamp.equals(stamp(currentAttrs)) && matches(file, expected, cancelled);
                                    } catch (IOException failure) {
                                        return false;
                                    }
                                })));
                            } else {
                                while (!tasks.isEmpty()) {
                                    var completed = tasks.removeFirst();
                                    if (!completed.task().await()) {
                                        batch.add(new SqliteInventoryStore.Observation(gap(completed.entry().path(), completed.entry().kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                                        flushIfFull(revision, batch, small, verifiedInRun);
                                    }
                                }
                                boolean valid;
                                try {
                                    valid = observed.stamp().equals(stamp(attributes(file)));
                                    if (entry.kind() == Kind.SYMBOLIC_LINK && valid) valid = validLink(root, file, entry.target().orElseThrow(), revision);
                                } catch (IOException failure) { valid = false; }
                                if (!valid) {
                                    batch.add(new SqliteInventoryStore.Observation(gap(entry.path(), entry.kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                                    flushIfFull(revision, batch, small, verifiedInRun);
                                }
                            }
                        }
                        while (!tasks.isEmpty()) {
                            var completed = tasks.removeFirst();
                            if (!completed.task().await()) {
                                batch.add(new SqliteInventoryStore.Observation(gap(completed.entry().path(), completed.entry().kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                                flushIfFull(revision, batch, small, verifiedInRun);
                            }
                        }
                    } else {
                        for (var observed : page.entries()) {
                            var entry = observed.entry();
                            if (entry.disposition() != Disposition.ACQUIRED) continue;
                            Path file = physicalPath(root, entry.path());
                            boolean valid;
                            try {
                                var currentAttrs = childAttributes(file);
                                if (currentAttrs.isOther() && currentAttrs.isDirectory()) valid = false;
                                else {
                                    valid = observed.stamp().equals(stamp(currentAttrs));
                                    if (entry.kind() == Kind.FILE && valid) valid = matches(file, entry.content().orElseThrow(), cancelled);
                                    if (entry.kind() == Kind.SYMBOLIC_LINK && valid) valid = validLink(root, file, entry.target().orElseThrow(), revision);
                                }
                            } catch (IOException failure) { valid = false; }
                            if (!valid) {
                                batch.add(new SqliteInventoryStore.Observation(gap(entry.path(), entry.kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                                flushIfFull(revision, batch, small, verifiedInRun);
                            }
                        }
                    }
                    cursor = page.continuation();
                } while (cursor.isPresent());
            }
            flush(revision, batch, small, verifiedInRun);
            check(cancelled);
            job = inventory.transition(revision, job.revision(), JobJournal.State.RUNNING, "FRONTIER_CLOSED", Optional.empty());
            var manifest = inventory.seal(revision, request.repository(), request.identity(), verifiedInRun);
            var payload = content.put(new ByteArrayInputStream(CanonicalJson.write(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8)), cancelled);
            job = inventory.transition(revision, job.revision(), JobJournal.State.COMPLETE, "", Optional.of(payload));
            return new Receipt(revision, job.state(), Optional.of(manifest), "");
        } catch (CancellationException cancelledWork) {
            job = inventory.transition(revision, job.revision(), JobJournal.State.WAITING_FOR_INPUT, "CANCELLED_CHECKPOINT", Optional.empty());
            return new Receipt(revision, job.state(), Optional.empty(), job.reason());
        } catch (DirectoryIteratorException interruptedDirectory) {
            job = inventory.transition(revision, job.revision(), JobJournal.State.WAITING_FOR_INPUT, "DIRECTORY_READ_FAILED", Optional.empty());
            return new Receipt(revision, job.state(), Optional.empty(), job.reason());
        } catch (IOException failure) {
            String reason = stableReason(failure);
            JobJournal.State state = isStorageFailure(failure) ? JobJournal.State.WAITING_FOR_RESOURCES : JobJournal.State.WAITING_FOR_INPUT;
            try { job = inventory.transition(revision, job.revision(), state, reason, Optional.empty()); }
            catch (IOException cannotWrite) { /* Prior durable RUNNING checkpoint is resumable after storage recovery. */ }
            return new Receipt(revision, state, Optional.empty(), reason);
        }
    }

    /**
     * True L1 incremental local acquisition:
     * Auto-discovers the latest compatible sealed base revision (or uses {@code requestedBaseRevision}),
     * bulk-clones base inventory rows via one journaled {@code clone_base} op, walks the local tree
     * with a stat-cache + 2-second Racy-Git guard, hashes/stores ONLY added, modified, or racy files,
     * removes deleted entries in batches, runs scoped Pass-2 verification, and seals a bit-for-bit
     * identical {@link InventoryManifest}.
     */
    public IncrementalReceipt acquireIncremental(
            Path selectedRoot,
            String revision,
            Optional<String> requestedBaseRevision,
            StreamingAcquisitionRequest request,
            boolean verifyAll,
            BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(selectedRoot);
        Objects.requireNonNull(revision);
        Objects.requireNonNull(requestedBaseRevision);
        Objects.requireNonNull(request);
        Objects.requireNonNull(cancelled);

        var job = inventory.create(revision, request.identity(), Optional.empty());
        if (job.state() == JobJournal.State.COMPLETE) {
            var receipt = inventory.verifySeal(revision, cancelled)
                    ? new Receipt(revision, job.state(), inventory.manifest(revision), "")
                    : new Receipt(revision, JobJournal.State.WAITING_FOR_INPUT, Optional.empty(), "SEALED_CONTENT_UNAVAILABLE");
            return new IncrementalReceipt(receipt, false, "ALREADY_COMPLETE", Optional.empty());
        }
        if (job.state() == JobJournal.State.CANCELLED || job.state() == JobJournal.State.FAILED) {
            return new IncrementalReceipt(new Receipt(revision, job.state(), Optional.empty(), job.reason()),
                    false, "TERMINAL_STATE", Optional.empty());
        }
        if (job.revision() > 0) {
            var receipt = acquire(selectedRoot, revision, request, cancelled);
            return new IncrementalReceipt(receipt, false, "RESUMING_EXISTING_REVISION", Optional.empty());
        }

        SqliteInventoryStore.SealedHead baseHead = resolveCompatibleBase(revision, requestedBaseRevision, request);
        if (baseHead == null) {
            var receipt = acquire(selectedRoot, revision, request, cancelled);
            return new IncrementalReceipt(receipt, false, "NO_COMPATIBLE_BASE_SNAPSHOT", Optional.empty());
        }
        if (inventory.hasUncapturedEntries(baseHead.revision())) {
            var receipt = acquire(selectedRoot, revision, request, cancelled);
            return new IncrementalReceipt(receipt, false, "BASE_HAS_UNCAPTURED_ENTRIES", Optional.empty());
        }

        job = inventory.transition(revision, job.revision(), JobJournal.State.RUNNING, "INCREMENTAL_CLONE_BASE", Optional.empty());
        try {
            var sealed = inventory.manifest(revision);
            if (sealed.isPresent()) {
                var payload = content.put(new ByteArrayInputStream(CanonicalJson.write(sealed.orElseThrow()).getBytes(java.nio.charset.StandardCharsets.UTF_8)), cancelled);
                inventory.transition(revision, job.revision(), JobJournal.State.COMPLETE, "", Optional.of(payload));
                return new IncrementalReceipt(new Receipt(revision, JobJournal.State.COMPLETE, sealed, ""), false, "ALREADY_SEALED", Optional.empty());
            }

            Path root = selectedRoot.toAbsolutePath().normalize();
            StreamingContentStore.safe(root);
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.equals(root.toRealPath())) {
                throw new IOException("ROOT_UNAVAILABLE");
            }

            long scanStartMs = System.currentTimeMillis();
            long racyCutoffMs = baseHead.sealedAtMillis() > 0 ? (baseHead.sealedAtMillis() - RACY_GIT_GUARD_MS) : Long.MIN_VALUE;

            var noChangeAlias = tryFastNoChangeAlias(
                    root, revision, baseHead, request, verifyAll, scanStartMs, racyCutoffMs, cancelled);
            if (noChangeAlias != null) {
                var manifest = noChangeAlias.receipt().manifest().orElseThrow();
                var payload = content.put(
                        new ByteArrayInputStream(CanonicalJson.write(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        cancelled);
                inventory.transition(revision, job.revision(), JobJournal.State.COMPLETE, "", Optional.of(payload));
                return noChangeAlias;
            }

            inventory.cloneBase(revision, baseHead.revision(), baseHead.inventory());
            // Stream base observations via indexed primary-key lookups rather than loading 100% of rows into RAM.
            var visitedRawKeys = new HashSet<String>();
            var touchedKeys = new HashSet<String>();
            var addedPaths = new LinkedHashSet<String>();
            var modifiedPaths = new LinkedHashSet<String>();
            var deletedPaths = new LinkedHashSet<String>();
            long addedFiles = 0, modifiedFiles = 0, deletedFiles = 0, unchangedFiles = 0, racyRehashedFiles = 0;

            var batch = new ArrayList<SqliteInventoryStore.Observation>(BATCH_LIMIT);
            var small = new LinkedHashMap<ContentHandle, byte[]>(SmallBlobPacks.MAX_ROWS * 2);
            var verifiedInRun = new HashSet<ContentHandle>(1024);

            class Frame implements AutoCloseable {
                final Path path; final String logical; final BasicFileAttributes before; final DirectoryStream<Path> stream; final Iterator<Path> iterator;
                Frame(Path path, String logical, BasicFileAttributes knownBefore) throws IOException {
                    this.path = path;
                    this.logical = logical;
                    this.before = knownBefore != null ? knownBefore : childAttributes(path);
                    if (this.before.isSymbolicLink() || this.before.isOther()) throw new IOException("UNSAFE_PATH");
                    this.stream = Files.newDirectoryStream(path);
                    this.iterator = stream.iterator();
                }
                public void close() throws IOException { stream.close(); }
            }

            var stack = new ArrayDeque<Frame>();
            stack.push(new Frame(root, "", null));
            try {
                while (!stack.isEmpty()) {
                    check(cancelled);
                    var frame = stack.peek();
                    if (!frame.iterator.hasNext()) {
                        if (!stamp(frame.before).equals(stamp(childAttributes(frame.path)))) {
                            if (frame.logical.isEmpty()) throw new IOException("SOURCE_DIRECTORY_CHANGED");
                            batch.add(new SqliteInventoryStore.Observation(gap(logicalPath(root, frame.path, false), Kind.DIRECTORY, "DIRECTORY_CHANGED"), ""));
                        }
                        frame.close();
                        stack.pop();
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    Path file = frame.iterator.next();
                    BasicFileAttributes attrs;
                    try {
                        attrs = childAttributes(file);
                    } catch (IOException unavailable) {
                        LogicalPath fallbackPath = logicalPath(root, file, Files.isSymbolicLink(file));
                        if (fallbackPath.utf8().isEmpty()) visitedRawKeys.add(fallbackPath.key());
                        batch.add(new SqliteInventoryStore.Observation(gap(fallbackPath, Kind.SPECIAL, "ENTRY_UNAVAILABLE"), ""));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    boolean isSymlink = attrs.isSymbolicLink();
                    LogicalPath path = logicalPath(root, file, isSymlink);
                    String key = path.key();
                    if (path.utf8().isEmpty()) visitedRawKeys.add(key);
                    String logical = path.utf8().orElse("raw-name-" + key);
                    Kind kind = isSymlink ? Kind.SYMBOLIC_LINK
                            : (attrs.isDirectory() && !attrs.isOther()) ? Kind.DIRECTORY
                            : (attrs.isRegularFile() && !attrs.isOther()) ? Kind.FILE
                            : Kind.SPECIAL;
                    String currentStamp = stamp(attrs);
                    SqliteInventoryStore.Observation base = inventory.observation(revision, path).orElse(null);
                    boolean baseWasAcquiredFile = base != null && base.entry().kind() == Kind.FILE
                            && base.entry().disposition() == Disposition.ACQUIRED;
                    long mtimeMs = attrs.lastModifiedTime().toMillis();
                    boolean nonRacy = !verifyAll && racyCutoffMs != Long.MIN_VALUE
                            && mtimeMs < racyCutoffMs && mtimeMs <= scanStartMs;

                    if (request.excludes(logical)) {
                        if (baseWasAcquiredFile) {
                            deletedFiles++;
                            path.utf8().ifPresent(deletedPaths::add);
                            touchedKeys.add(key);
                        }
                        if (base != null && base.entry().disposition() == Disposition.EXCLUDED
                                && base.entry().kind() == kind && base.stamp().equals(currentStamp)) {
                            continue;
                        }
                        var entry = new InventoryEntry(path, kind, "", classify(logical), Disposition.EXCLUDED,
                                Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                        batch.add(new SqliteInventoryStore.Observation(entry, currentStamp));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    if (kind == Kind.DIRECTORY) {
                        if (baseWasAcquiredFile) {
                            deletedFiles++;
                            path.utf8().ifPresent(deletedPaths::add);
                            touchedKeys.add(key);
                        }
                        boolean unchangedDir = base != null && base.entry().kind() == Kind.DIRECTORY
                                && base.entry().disposition() == Disposition.ACQUIRED && base.stamp().equals(currentStamp);
                        if (!unchangedDir) {
                            var entry = new InventoryEntry(path, kind, "040000", classify(logical), Disposition.ACQUIRED,
                                    Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                            batch.add(new SqliteInventoryStore.Observation(entry, currentStamp));
                            flushIfFull(revision, batch, small, verifiedInRun);
                        }
                        try {
                            stack.push(new Frame(file, logical, attrs));
                        } catch (IOException unavailable) {
                            batch.add(new SqliteInventoryStore.Observation(gap(path, kind, "DIRECTORY_UNAVAILABLE"), ""));
                            flushIfFull(revision, batch, small, verifiedInRun);
                        }
                        continue;
                    }
                    if (kind == Kind.FILE) {
                        if (nonRacy && baseWasAcquiredFile
                                && base.entry().content().isPresent()
                                && base.stamp().equals(currentStamp)) {
                            ContentHandle baseHandle = base.entry().content().orElseThrow();
                            if (verifiedInRun.contains(baseHandle) || content.verify(baseHandle, cancelled)) {
                                verifiedInRun.add(baseHandle);
                                unchangedFiles++;
                                continue;
                            }
                        }
                        InventoryEntry entry;
                        try {
                            ContentHandle handle = captureFile(file, attrs.size(), small, verifiedInRun, cancelled);
                            if (!currentStamp.equals(stamp(childAttributes(file))) || handle.size() != attrs.size()) {
                                throw new IOException("SOURCE_CHANGED_DURING_READ");
                            }
                            entry = new InventoryEntry(path, kind, "100644", classify(logical), Disposition.ACQUIRED,
                                    Optional.of(handle), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
                            if (isLfsPointer(handle, small)) {
                                entry = new InventoryEntry(path, kind, "100644", classify(logical), Disposition.GAP,
                                        Optional.of(handle), Optional.empty(), Optional.empty(), List.of(), Optional.of("LFS_OBJECT_REQUIRED"));
                            }
                            if (base != null && base.entry().kind() == Kind.FILE
                                    && base.entry().disposition() == entry.disposition()
                                    && base.entry().content().equals(entry.content())
                                    && base.entry().problem().equals(entry.problem())) {
                                unchangedFiles++;
                                racyRehashedFiles++;
                                if (base.stamp().equals(currentStamp)) {
                                    continue;
                                }
                            } else if (!baseWasAcquiredFile) {
                                addedFiles++;
                                if (path.utf8().isPresent()) addedPaths.add(path.utf8().orElseThrow());
                                touchedKeys.add(key);
                            } else {
                                modifiedFiles++;
                                if (path.utf8().isPresent()) modifiedPaths.add(path.utf8().orElseThrow());
                                touchedKeys.add(key);
                            }
                        } catch (IOException failure) {
                            if (isStorageFailure(failure)) throw failure;
                            entry = gap(path, kind, "FILE_UNAVAILABLE_OR_CHANGED");
                            if (baseWasAcquiredFile) {
                                deletedFiles++;
                                path.utf8().ifPresent(deletedPaths::add);
                            }
                            touchedKeys.add(key);
                        }
                        batch.add(new SqliteInventoryStore.Observation(entry, currentStamp));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    if (kind == Kind.SYMBOLIC_LINK) {
                        if (baseWasAcquiredFile) {
                            deletedFiles++;
                            path.utf8().ifPresent(deletedPaths::add);
                        }
                        if (nonRacy && base != null && base.entry().kind() == Kind.SYMBOLIC_LINK
                                && base.entry().disposition() == Disposition.ACQUIRED
                                && base.stamp().equals(currentStamp)
                                && base.entry().content().isPresent()
                                && (verifiedInRun.contains(base.entry().content().orElseThrow())
                                        || content.verify(base.entry().content().orElseThrow(), cancelled))) {
                            verifiedInRun.add(base.entry().content().orElseThrow());
                            continue;
                        }
                        String target = Files.readSymbolicLink(file).toString();
                        byte[] linkBytes = target.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        var handle = captureBytes(linkBytes, small, verifiedInRun, cancelled);
                        Path destination = file.getParent().resolve(target).normalize();
                        boolean contained = !Path.of(target).isAbsolute() && destination.startsWith(root);
                        var entry = new InventoryEntry(path, kind, "120000", classify(logical),
                                contained ? Disposition.ACQUIRED : Disposition.GAP, Optional.of(handle),
                                Optional.of(target), Optional.empty(), List.of(),
                                contained ? Optional.empty() : Optional.of("LINK_OUTSIDE_SELECTION"));
                        if (base == null) {
                            addedFiles++;
                            path.utf8().ifPresent(addedPaths::add);
                        } else if (!baseWasAcquiredFile && (base.entry().kind() != Kind.SYMBOLIC_LINK
                                || !base.entry().content().equals(entry.content())
                                || base.entry().disposition() != entry.disposition())) {
                            modifiedFiles++;
                            path.utf8().ifPresent(modifiedPaths::add);
                        }
                        touchedKeys.add(key);
                        batch.add(new SqliteInventoryStore.Observation(entry, currentStamp));
                        flushIfFull(revision, batch, small, verifiedInRun);
                        continue;
                    }
                    if (attrs.isOther() && attrs.isDirectory()) throw new IOException("UNSAFE_PATH");
                    if (baseWasAcquiredFile) {
                        deletedFiles++;
                        path.utf8().ifPresent(deletedPaths::add);
                        touchedKeys.add(key);
                    }
                    var specialEntry = gap(path, kind, "NON_REGULAR_ENTRY");
                    batch.add(new SqliteInventoryStore.Observation(specialEntry, currentStamp));
                    flushIfFull(revision, batch, small, verifiedInRun);
                }
            } finally {
                for (var frame : stack) frame.close();
                flush(revision, batch, small, verifiedInRun);
            }

            // Stream-detect deleted entries present in cloned base but absent from current filesystem (O(1) RAM).
            var deletions = new ArrayList<LogicalPath>();
            Optional<String> delCursor = Optional.empty();
            do {
                check(cancelled);
                var page = inventory.observationPage(revision, 512, delCursor);
                for (var obs : page.entries()) {
                    var lp = obs.entry().path();
                    boolean stillExists;
                    if (lp.utf8().isPresent()) {
                        Path candidate = root.resolve(lp.utf8().orElseThrow()).normalize();
                        stillExists = candidate.startsWith(root) && Files.exists(candidate, LinkOption.NOFOLLOW_LINKS);
                    } else {
                        stillExists = visitedRawKeys.contains(lp.key());
                    }
                    if (!stillExists) {
                        deletions.add(lp);
                        if (obs.entry().kind() == Kind.FILE && obs.entry().disposition() == Disposition.ACQUIRED) {
                            deletedFiles++;
                            lp.utf8().ifPresent(deletedPaths::add);
                        }
                        if (deletions.size() >= SqliteInventoryStore.MAX_ENTRY_BATCH) {
                            inventory.deleteEntries(revision, deletions);
                            deletions.clear();
                        }
                    }
                }
                delCursor = page.continuation();
            } while (delCursor.isPresent());
            if (!deletions.isEmpty()) {
                inventory.deleteEntries(revision, deletions);
                deletions.clear();
            }

            // Scoped Pass-2 verification: full SHA-256 on added/modified/verifyAll files; fast lstat check on unchanged entries.
            Optional<String> cursor = Optional.empty();
            do {
                var page = inventory.observationPage(revision, 512, cursor);
                for (var observed : page.entries()) {
                    check(cancelled);
                    var entry = observed.entry();
                    if (entry.disposition() != Disposition.ACQUIRED) continue;
                    Path file = physicalPath(root, entry.path());
                    boolean valid;
                    try {
                        var currentAttrs = childAttributes(file);
                        if (currentAttrs.isOther() && currentAttrs.isDirectory()) {
                            valid = false;
                        } else {
                            valid = observed.stamp().equals(stamp(currentAttrs));
                            if (valid && entry.kind() == Kind.FILE && (verifyAll || touchedKeys.contains(entry.path().key()))) {
                                valid = matches(file, entry.content().orElseThrow(), cancelled);
                            }
                            if (valid && entry.kind() == Kind.SYMBOLIC_LINK) {
                                valid = validLink(root, file, entry.target().orElseThrow(), revision);
                            }
                        }
                    } catch (IOException failure) {
                        valid = false;
                    }
                    if (!valid) {
                        batch.add(new SqliteInventoryStore.Observation(gap(entry.path(), entry.kind(), "SOURCE_CHANGED_OR_LINK_UNCLOSED"), ""));
                        flushIfFull(revision, batch, small, verifiedInRun);
                    }
                }
                cursor = page.continuation();
            } while (cursor.isPresent());

            flush(revision, batch, small, verifiedInRun);
            check(cancelled);
            job = inventory.transition(revision, job.revision(), JobJournal.State.RUNNING, "FRONTIER_CLOSED", Optional.empty());
            var manifest = inventory.seal(revision, request.repository(), request.identity(), verifiedInRun);
            var payload = content.put(new ByteArrayInputStream(CanonicalJson.write(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8)), cancelled);
            job = inventory.transition(revision, job.revision(), JobJournal.State.COMPLETE, "", Optional.of(payload));
            var delta = new FileDelta(baseHead.revision(), addedFiles, modifiedFiles, deletedFiles, unchangedFiles,
                    racyRehashedFiles, addedPaths, modifiedPaths, deletedPaths);
            return new IncrementalReceipt(new Receipt(revision, job.state(), Optional.of(manifest), ""), true, "", Optional.of(delta));
        } catch (CancellationException cancelledWork) {
            job = inventory.transition(revision, job.revision(), JobJournal.State.WAITING_FOR_INPUT, "CANCELLED_CHECKPOINT", Optional.empty());
            return new IncrementalReceipt(new Receipt(revision, job.state(), Optional.empty(), job.reason()), false, job.reason(), Optional.empty());
        } catch (DirectoryIteratorException interruptedDirectory) {
            job = inventory.transition(revision, job.revision(), JobJournal.State.WAITING_FOR_INPUT, "DIRECTORY_READ_FAILED", Optional.empty());
            return new IncrementalReceipt(new Receipt(revision, job.state(), Optional.empty(), job.reason()), false, job.reason(), Optional.empty());
        } catch (IOException failure) {
            String reason = stableReason(failure);
            JobJournal.State state = isStorageFailure(failure) ? JobJournal.State.WAITING_FOR_RESOURCES : JobJournal.State.WAITING_FOR_INPUT;
            try { job = inventory.transition(revision, job.revision(), state, reason, Optional.empty()); }
            catch (IOException cannotWrite) { }
            return new IncrementalReceipt(new Receipt(revision, state, Optional.empty(), reason), false, reason, Optional.empty());
        }
    }

    private SqliteInventoryStore.SealedHead resolveCompatibleBase(
            String currentRevision,
            Optional<String> requestedBase,
            StreamingAcquisitionRequest request) throws IOException {
        if (requestedBase.isPresent()) {
            String baseRev = requestedBase.orElseThrow();
            if (baseRev.equals(currentRevision)) return null;
            var head = inventory.sealedHead(baseRev);
            if (head.isPresent()
                    && head.orElseThrow().repository().equals(request.repository())
                    && head.orElseThrow().selection().equals(request.identity())) {
                return head.orElseThrow();
            }
            return null;
        }
        var latest = inventory.latestSealed(request.repository(), request.identity());
        if (latest.isEmpty() || latest.orElseThrow().revision().equals(currentRevision)) return null;
        return latest.orElseThrow();
    }

    private record VerifyItem(InventoryEntry entry, BoundedTasks.Task<Boolean> task) {}

    private IncrementalReceipt tryFastNoChangeAlias(
            Path root,
            String revision,
            SqliteInventoryStore.SealedHead baseHead,
            StreamingAcquisitionRequest request,
            boolean verifyAll,
            long scanStartMs,
            long racyCutoffMs,
            BooleanSupplier cancelled) throws IOException {
        var baseManifestOpt = inventory.manifest(baseHead.revision());
        if (baseManifestOpt.isEmpty() || baseManifestOpt.orElseThrow().entries() > 250_000L) {
            return null;
        }
        Map<String, SqliteInventoryStore.Observation> baseObsMap = inventory.loadObservationsByKey(baseHead.revision());
        if (baseObsMap.isEmpty()) {
            return null;
        }
        record FileCheck(Path file, ContentHandle handle, String expectedStamp) {}
        var filesToVerify = new ArrayList<FileCheck>();
        var matchedKeys = new HashSet<String>(Math.max(16, baseObsMap.size() * 2));
        long unchangedFiles = 0L;
        long racyOrVerified = 0L;

        class FastFrame implements AutoCloseable {
            final Path path; final String logical; final BasicFileAttributes before;
            final DirectoryStream<Path> stream; final Iterator<Path> iterator;
            FastFrame(Path path, String logical, BasicFileAttributes knownBefore) throws IOException {
                this.path = path;
                this.logical = logical;
                this.before = knownBefore != null ? knownBefore : childAttributes(path);
                if (this.before.isSymbolicLink() || this.before.isOther()) throw new IOException("UNSAFE_PATH");
                this.stream = Files.newDirectoryStream(path);
                this.iterator = stream.iterator();
            }
            @Override public void close() throws IOException { stream.close(); }
        }

        var stack = new ArrayDeque<FastFrame>();
        try {
            stack.push(new FastFrame(root, "", null));
            while (!stack.isEmpty()) {
                check(cancelled);
                var frame = stack.peek();
                if (!frame.iterator.hasNext()) {
                    if (!stamp(frame.before).equals(stamp(childAttributes(frame.path)))) {
                        return null;
                    }
                    frame.close();
                    stack.pop();
                    continue;
                }
                Path file = frame.iterator.next();
                BasicFileAttributes attrs;
                try {
                    attrs = childAttributes(file);
                } catch (IOException unavailable) {
                    return null;
                }
                boolean isSymlink = attrs.isSymbolicLink();
                LogicalPath path = logicalPath(root, file, isSymlink);
                String key = path.key();
                SqliteInventoryStore.Observation base = baseObsMap.get(key);
                if (base == null || !matchedKeys.add(key)) {
                    return null;
                }
                String logical = path.utf8().orElse("raw-name-" + key);
                Kind kind = isSymlink ? Kind.SYMBOLIC_LINK
                        : (attrs.isDirectory() && !attrs.isOther()) ? Kind.DIRECTORY
                        : (attrs.isRegularFile() && !attrs.isOther()) ? Kind.FILE
                        : Kind.SPECIAL;
                String currentStamp = stamp(attrs);

                if (request.excludes(logical)) {
                    if (base.entry().disposition() != Disposition.EXCLUDED
                            || base.entry().kind() != kind
                            || !base.stamp().equals(currentStamp)) {
                        return null;
                    }
                    continue;
                }
                if (kind == Kind.DIRECTORY) {
                    if (base.entry().kind() != Kind.DIRECTORY
                            || base.entry().disposition() != Disposition.ACQUIRED
                            || !base.stamp().equals(currentStamp)) {
                        return null;
                    }
                    stack.push(new FastFrame(file, logical, attrs));
                    continue;
                }
                if (kind == Kind.FILE) {
                    if (base.entry().kind() != Kind.FILE
                            || base.entry().disposition() != Disposition.ACQUIRED
                            || !base.stamp().equals(currentStamp)
                            || base.entry().content().isEmpty()) {
                        return null;
                    }
                    ContentHandle baseHandle = base.entry().content().orElseThrow();
                    if (!content.hasObjectFast(baseHandle)) {
                        return null;
                    }
                    unchangedFiles++;
                    long mtimeMs = attrs.lastModifiedTime().toMillis();
                    boolean nonRacy = !verifyAll && racyCutoffMs != Long.MIN_VALUE
                            && mtimeMs < racyCutoffMs && mtimeMs <= scanStartMs;
                    if (!nonRacy) {
                        racyOrVerified++;
                        filesToVerify.add(new FileCheck(file, baseHandle, currentStamp));
                    }
                    continue;
                }
                if (kind == Kind.SYMBOLIC_LINK) {
                    if (base.entry().kind() != Kind.SYMBOLIC_LINK
                            || base.entry().disposition() != Disposition.ACQUIRED
                            || !base.stamp().equals(currentStamp)
                            || base.entry().content().isEmpty()
                            || !content.hasObjectFast(base.entry().content().orElseThrow())) {
                        return null;
                    }
                    String target = Files.readSymbolicLink(file).toString();
                    if (!Optional.of(target).equals(base.entry().target())) {
                        return null;
                    }
                    continue;
                }
                return null;
            }
        } catch (IOException treeModifiedOrUnsafe) {
            return null;
        } finally {
            for (var f : stack) {
                try { f.close(); } catch (IOException ignored) {}
            }
        }

        if (matchedKeys.size() != baseObsMap.size()) {
            return null;
        }

        if (!filesToVerify.isEmpty()) {
            int workers = BoundedTasks.automaticWorkers();
            if (workers > 1 && filesToVerify.size() >= PARALLEL_VERIFY_MIN_FILES) {
                int maxPending = workers * 4;
                try (var pool = new BoundedTasks(workers, maxPending, "evo-nochange-verify", cancelled)) {
                    var pending = new ArrayDeque<BoundedTasks.Task<Boolean>>(maxPending);
                    for (var fc : filesToVerify) {
                        check(cancelled);
                        if (pending.size() >= maxPending) {
                            if (!pending.removeFirst().await()) return null;
                        }
                        pending.addLast(pool.submit(() -> {
                            try {
                                var currentAttrs = childAttributes(fc.file());
                                if (currentAttrs.isOther() && currentAttrs.isDirectory()) return false;
                                return fc.expectedStamp().equals(stamp(currentAttrs))
                                        && matches(fc.file(), fc.handle(), cancelled);
                            } catch (IOException failure) {
                                return false;
                            }
                        }));
                    }
                    while (!pending.isEmpty()) {
                        if (!pending.removeFirst().await()) return null;
                    }
                }
            } else {
                for (var fc : filesToVerify) {
                    check(cancelled);
                    try {
                        var currentAttrs = childAttributes(fc.file());
                        if (currentAttrs.isOther() && currentAttrs.isDirectory()) return null;
                        if (!fc.expectedStamp().equals(stamp(currentAttrs))
                                || !matches(fc.file(), fc.handle(), cancelled)) {
                            return null;
                        }
                    } catch (IOException failure) {
                        return null;
                    }
                }
            }
        }

        InventoryManifest aliased = inventory.aliasSealedRevision(
                revision, baseHead, request.repository(), request.identity());
        var delta = new FileDelta(
                baseHead.revision(), 0L, 0L, 0L, unchangedFiles, racyOrVerified,
                Set.of(), Set.of(), Set.of());
        return new IncrementalReceipt(
                new Receipt(revision, JobJournal.State.COMPLETE, Optional.of(aliased), ""),
                true, "NO_CHANGE_ALIAS_REUSE", Optional.of(delta));
    }

    private boolean validLink(Path root, Path file, String target, String revision) throws IOException {
        var visited = new HashSet<Path>(); Path current = file;
        while (true) {
            if (!visited.add(current)) return false;
            Path destination = current.getParent().resolve(target).normalize();
            if (!destination.startsWith(root) || destination.equals(root)) return false;
            String logical = root.relativize(destination).toString().replace('\\', '/');
            var found = inventory.observation(revision, LogicalPath.utf8(logical));
            if (found.isEmpty()) return false;
            var e = found.orElseThrow().entry();
            if (e.disposition() != Disposition.ACQUIRED) return false;
            if (e.kind() != Kind.SYMBOLIC_LINK) return true;
            current = destination;
            target = e.target().orElseThrow();
        }
    }

    private ContentHandle captureFile(Path file, long declaredSize, Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun, BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        if (declaredSize > SmallBlobPacks.MAX_BLOB) {
            return content.putLocalFile(file, verifiedInRun, cancelled);
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] prefix = input.readNBytes(SmallBlobPacks.MAX_BLOB + 1);
            check(cancelled);
            if (prefix.length > SmallBlobPacks.MAX_BLOB) {
                var stored = content.put(new SequenceInputStream(new ByteArrayInputStream(prefix), input), cancelled);
                verifiedInRun.add(stored);
                return stored;
            }
            return registerSmall(prefix, small, verifiedInRun);
        }
    }

    private ContentHandle captureBytes(byte[] bytes, Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun, BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        if (bytes.length > SmallBlobPacks.MAX_BLOB) {
            var stored = content.put(new ByteArrayInputStream(bytes), cancelled);
            verifiedInRun.add(stored);
            return stored;
        }
        return registerSmall(bytes, small, verifiedInRun);
    }

    private ContentHandle registerSmall(byte[] bytes, Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun) throws IOException {
        MessageDigest md = StreamingContentStore.borrowSha256();
        ContentHandle handle;
        try {
            handle = new ContentHandle(new ContentDigest("sha256:" + HexFormat.of().formatHex(md.digest(bytes))), bytes.length);
        } finally {
            StreamingContentStore.releaseSha256(md);
        }
        small.putIfAbsent(handle, bytes);
        if (small.size() >= SmallBlobPacks.MAX_ROWS) {
            flushSmall(small, verifiedInRun);
        }
        return handle;
    }

    private boolean isLfsPointer(ContentHandle handle, Map<ContentHandle, byte[]> small) throws IOException {
        if (handle.size() > 1024 || handle.size() < 42) return false;
        byte[] bytes = small.get(handle);
        if (bytes != null) return startsWithLfsPrefix(bytes);
        try (var input = content.open(handle)) { return startsWithLfsPrefix(input.readAllBytes()); }
    }

    private static final byte[] LFS_PREFIX = "version https://git-lfs.github.com/spec/v1\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static boolean startsWithLfsPrefix(byte[] bytes) {
        if (bytes.length < LFS_PREFIX.length) return false;
        return Arrays.equals(bytes, 0, LFS_PREFIX.length, LFS_PREFIX, 0, LFS_PREFIX.length);
    }

    private static InventoryEntry gap(LogicalPath path, Kind kind, String reason) {
        return new InventoryEntry(path, kind, "", classify(path.utf8().orElse("")), Disposition.GAP, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.of(reason));
    }

    private void flushSmall(Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun) throws IOException {
        if (small.isEmpty()) return;
        boolean interrupted = Thread.interrupted();
        try {
            content.putSmallBatch(small, verifiedInRun);
            small.clear();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void flushIfFull(String revision, List<SqliteInventoryStore.Observation> batch, Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun) throws IOException {
        if (batch.size() >= BATCH_LIMIT) flush(revision, batch, small, verifiedInRun);
    }

    private void flush(String revision, List<SqliteInventoryStore.Observation> batch, Map<ContentHandle, byte[]> small, Set<ContentHandle> verifiedInRun) throws IOException {
        if (batch.isEmpty() && small.isEmpty()) return;
        boolean interrupted = Thread.interrupted();
        try {
            if (!small.isEmpty()) {
                content.putSmallBatch(small, verifiedInRun);
                small.clear();
            }
            if (!batch.isEmpty()) {
                inventory.entries(revision, batch);
                batch.clear();
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static BasicFileAttributes childAttributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    static BasicFileAttributes attributes(Path path) throws IOException {
        StreamingContentStore.safe(path.getParent());
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static LogicalPath logicalPath(Path root, Path file, boolean isSymlink) throws IOException {
        String relative = root.relativize(file).toString().replace('\\', '/');
        if (relative.indexOf('\uFFFD') < 0) {
            try { return LogicalPath.utf8(relative); }
            catch (IllegalArgumentException invalid) { throw new IOException("INVALID_LOGICAL_PATH"); }
        }
        if (isSymlink) {
            throw new IOException("RAW_LINK_NAME_ENCODING_REQUIRED");
        }
        String base = java.net.URI.create(root.toUri().toASCIIString()).getRawPath(); if (!base.endsWith("/")) base += "/";
        String raw = java.net.URI.create(file.toUri().toASCIIString()).getRawPath(); if (!raw.startsWith(base)) throw new IOException("PATH_OUTSIDE_ROOT");
        String encodedRel = raw.substring(base.length()); if (encodedRel.endsWith("/")) encodedRel = encodedRel.substring(0, encodedRel.length() - 1);
        var bytes = new ByteArrayOutputStream();
        for (int i = 0; i < encodedRel.length(); i++) {
            char c = encodedRel.charAt(i);
            if (c == '%') {
                if (i + 2 >= encodedRel.length()) throw new IOException("INVALID_LOGICAL_PATH");
                try { bytes.write(Integer.parseInt(encodedRel.substring(i + 1, i + 3), 16)); }
                catch (NumberFormatException invalid) { throw new IOException("INVALID_LOGICAL_PATH"); }
                i += 2;
            } else {
                if (c > 127) throw new IOException("INVALID_LOGICAL_PATH");
                bytes.write(c);
            }
        }
        try { return LogicalPath.of(bytes.toByteArray()); }
        catch (IllegalArgumentException invalid) { throw new IOException("INVALID_LOGICAL_PATH"); }
    }

    private static Path physicalPath(Path root, LogicalPath path) throws IOException {
        var utf8 = path.utf8();
        if (utf8.isPresent()) {
            try {
                Path physical = root.resolve(utf8.orElseThrow()).normalize();
                if (!physical.startsWith(root)) throw new IOException("PATH_OUTSIDE_ROOT");
                StreamingContentStore.safeWithin(root, physical.getParent());
                return physical;
            } catch (InvalidPathException unmappable) {
                // Fall through to URI byte mapping when OS path rejects a valid UTF-8 logical name (e.g. CON:x on Windows).
            }
        }
        String base = root.toUri().toASCIIString(); if (!base.endsWith("/")) base += "/";
        var encoded = new StringBuilder();
        for (byte b : path.bytes()) {
            int value = b & 255;
            if (value == '/') encoded.append('/');
            else encoded.append('%').append(HexFormat.of().toHexDigits(b));
        }
        try {
            Path physical = Path.of(java.net.URI.create(base + encoded));
            if (!physical.normalize().startsWith(root)) throw new IOException("PATH_OUTSIDE_ROOT");
            StreamingContentStore.safeWithin(root, physical.getParent());
            return physical;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("PATH_MAPPING_UNAVAILABLE");
        }
    }

    static String stamp(BasicFileAttributes a) {
        return (a.isDirectory() ? 0 : a.size()) + ":" + a.lastModifiedTime() + ":" + a.fileKey() + ":" + a.isDirectory() + ":" + a.isSymbolicLink();
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static boolean matches(Path file, ContentHandle handle, BooleanSupplier cancelled) throws IOException {
        MessageDigest digest = StreamingContentStore.borrowSha256();
        byte[] buffer = StreamingContentStore.borrowBuffer();
        long size = 0;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = input.read(buffer)) != -1) {
                check(cancelled);
                digest.update(buffer, 0, n);
                size = Math.addExact(size, n);
            }
            return size == handle.size() && handle.digest().value().equals("sha256:" + HexFormat.of().formatHex(digest.digest()));
        } finally {
            StreamingContentStore.releaseBuffer(buffer);
            StreamingContentStore.releaseSha256(digest);
        }
    }

    private static boolean isStorageFailure(IOException failure) {
        return failure instanceof FileSystemException || String.valueOf(failure.getMessage()).matches(".*(DISK|CAS_|JOURNAL_|STORAGE).*");
    }

    private static String stableReason(IOException failure) {
        String reason = failure.getMessage();
        return reason != null && reason.matches("[A-Z_]+") ? reason : "ACQUISITION_IO_UNAVAILABLE";
    }

    /** Selected file metadata backed by CAS without eagerly materializing bytes into heap. */
    public record SelectedFile(String path, ContentHandle handle) {
        public SelectedFile {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(handle, "handle");
        }
    }

    /** Streaming compatibility selection result with deterministic identity parity to {@link RepositoryAcquisitionResult}. */
    public record StreamingCompatibilityResult(
            VersionedIdentifier provider,
            ContentDigest identity,
            RepositorySnapshot snapshot,
            List<SelectedFile> files,
            long totalBytes,
            List<RepositoryAcquisitionResult.Problem> problems) {
        public StreamingCompatibilityResult {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(snapshot, "snapshot");
            files = List.copyOf(files);
            problems = List.copyOf(problems);
        }
    }

    private record CompatibilityBundle(
            StreamingCompatibilityResult streaming,
            RepositoryAcquisitionResult fullResult) {}

    /** Small-input adapter only. A failed budget never truncates the sealed inventory or invents a root snapshot. */
    public RepositoryAcquisitionResult compatibility(String revision, RepositoryAcquisitionRequest request, Predicate<InventoryEntry> selected) throws IOException {
        return compatibility(revision, request, selected, "caller-selected-files:m8.4-v2");
    }

    public RepositoryAcquisitionResult compatibility(String revision, RepositoryAcquisitionRequest request, Predicate<InventoryEntry> selected, String selectionPolicy) throws IOException {
        return collectCompatibilitySelection(revision, request, selected, selectionPolicy, true).fullResult();
    }

    /** Selects files from the sealed CAS inventory without eagerly loading every file's bytes into heap. */
    public StreamingCompatibilityResult compatibilityStreaming(String revision, RepositoryAcquisitionRequest request, Predicate<InventoryEntry> selected, String selectionPolicy) throws IOException {
        return collectCompatibilitySelection(revision, request, selected, selectionPolicy, false).streaming();
    }

    private CompatibilityBundle collectCompatibilitySelection(String revision, RepositoryAcquisitionRequest request, Predicate<InventoryEntry> selected, String selectionPolicy, boolean loadBytes) throws IOException {
        var sealedManifest = inventory.manifest(revision);
        if (sealedManifest.isEmpty()) throw new IOException("INVENTORY_NOT_SEALED");
        var files = loadBytes ? new ArrayList<AcquiredFile>() : List.<AcquiredFile>of();
        var selectedFiles = new ArrayList<SelectedFile>();
        var inventoryDigests = new TreeMap<String, ContentDigest>();
        var snapshotFiles = new ArrayList<SnapshotFile>();
        var directories = new TreeSet<String>(); directories.add(".");
        var skippedLinks = new ArrayList<String>();
        var attempts = new ArrayList<RepositoryAcquisitionResult.Attempt>();
        long bytes = 0; Optional<String> cursor = Optional.empty();
        do {
            var page = inventory.page(revision, 1000, cursor);
            for (var e : page.entries()) {
                if (e.disposition() != Disposition.ACQUIRED || !selected.test(e)) continue;
                String path = e.path().utf8().orElseThrow(() -> new IOException("V1_PATH_UNREPRESENTABLE"));
                int slashes = 0;
                for (int i = 0; i < path.length(); i++) if (path.charAt(i) == '/') slashes++;
                if (slashes > request.policy().maxDepth()) throw new IOException("COMPATIBILITY_WORKER_REQUIRED");
                try { ContractChecks.repositoryRelativePath(path, "v1 path"); }
                catch (IllegalArgumentException invalid) { throw new IOException("V1_PATH_UNREPRESENTABLE"); }
                if (e.kind() == Kind.DIRECTORY) {
                    if (directories.size() >= request.policy().maxDirectories()) throw new IOException("COMPATIBILITY_WORKER_REQUIRED");
                    directories.add(path);
                    continue;
                }
                if (e.kind() == Kind.SYMBOLIC_LINK) {
                    skippedLinks.add(path);
                    attempts.add(new RepositoryAcquisitionResult.Attempt(RepositoryAcquisitionResult.AttemptKind.EXCLUSION, path, RepositoryAcquisitionResult.Outcome.EXCLUDED, Optional.empty()));
                    continue;
                }
                if (e.kind() != Kind.FILE) throw new IOException("V1_KIND_UNREPRESENTABLE");
                var handle = e.content().orElseThrow();
                bytes = Math.addExact(bytes, handle.size());
                for (int slash = path.lastIndexOf('/'); slash > 0; slash = path.lastIndexOf('/', slash - 1)) {
                    directories.add(path.substring(0, slash));
                    if (directories.size() > request.policy().maxDirectories()) throw new IOException("COMPATIBILITY_WORKER_REQUIRED");
                }
                if (selectedFiles.size() >= request.policy().maxFiles() || handle.size() > request.policy().maxFileBytes() || bytes > request.policy().maxTotalBytes())
                    throw new IOException("COMPATIBILITY_WORKER_REQUIRED");
                selectedFiles.add(new SelectedFile(path, handle));
                inventoryDigests.putIfAbsent(path, handle.digest());
                snapshotFiles.add(new SnapshotFile(path, handle.digest()));
                if (loadBytes) {
                    byte[] value = content.readVerifiedBytes(handle);
                    files.add(new AcquiredFile(path, value));
                }
            }
            cursor = page.continuation();
        } while (cursor.isPresent());
        var snapshot = RepositorySnapshot.create(request.repository(), request.revision(), request.dirty(), snapshotFiles, List.of());
        var problems = selectedFiles.stream().noneMatch(f -> f.path().equals(request.rootPom()))
                ? List.of(new RepositoryAcquisitionResult.Problem(RepositoryAcquisitionResult.Reason.MISSING_ROOT_POM, request.rootPom(), RepositoryAcquisitionResult.Requirement.BUILD_MODEL_INPUT))
                : List.<RepositoryAcquisitionResult.Problem>of();
        var baseSelection = Map.<String, Object>of(
                "schema", "compatibility.selection:m8.4-v2",
                "inventory", sealedManifest.orElseThrow().inventory(),
                "request", request.identity(),
                "snapshot", snapshot.identity(),
                "selectedFiles", selectedFiles.size(),
                "selectedBytes", bytes,
                "selectionPolicy", Objects.requireNonNull(selectionPolicy));
        Map<String, Object> selection;
        if (skippedLinks.isEmpty()) selection = baseSelection;
        else {
            var extended = new TreeMap<>(baseSelection);
            extended.put("skippedSymbolicLinks", List.copyOf(skippedLinks));
            selection = Map.copyOf(extended);
        }
        var handle = content.put(new ByteArrayInputStream(CanonicalJson.write(selection).getBytes(java.nio.charset.StandardCharsets.UTF_8)), () -> false);
        var selectionIdentity = CanonicalJson.sha256(selection);
        inventory.create(revision + ".compat." + selectionIdentity.value().substring(7), selectionIdentity, Optional.of(handle));
        var provider = new VersionedIdentifier("repository.cas-compatibility", "m8.4-v2");
        var immutableDirectories = List.copyOf(directories);
        var immutableAttempts = List.copyOf(attempts);
        ContentDigest resultIdentity = ContentDigest.sha256Utf8(CanonicalJson.write(Map.of(
                "schema", RepositoryAcquisitionResult.SCHEMA,
                "request", request.identity(),
                "provider", provider,
                "completion", RepositoryAcquisitionResult.Completion.COMPLETE,
                "snapshot", Optional.of(snapshot).map(RepositorySnapshot::identity),
                "files", inventoryDigests,
                "directories", immutableDirectories,
                "problems", problems,
                "attempts", immutableAttempts,
                "limitations", RepositoryAcquisitionResult.LIMITATIONS)));
        var streaming = new StreamingCompatibilityResult(provider, resultIdentity, snapshot, selectedFiles, bytes, problems);
        RepositoryAcquisitionResult fullResult = loadBytes
                ? new RepositoryAcquisitionResult(RepositoryAcquisitionResult.SCHEMA, request, provider,
                        RepositoryAcquisitionResult.Completion.COMPLETE, Optional.of(snapshot), files, immutableDirectories, problems, immutableAttempts, RepositoryAcquisitionResult.LIMITATIONS)
                : null;
        return new CompatibilityBundle(streaming, fullResult);
    }
}

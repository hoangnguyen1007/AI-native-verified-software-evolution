package com.evolution.analysis.filesystem;

import com.evolution.analysis.acquisition.streaming.*;
import com.evolution.analysis.contract.common.ContentDigest;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.BooleanSupplier;

/** Disk CAS. A failed write never publishes a handle. Existing evidence is verified, never overwritten. */
public final class StreamingContentStore implements RepositoryContentStore {
    @FunctionalInterface interface Force { void flush(FileChannel channel) throws IOException; }
    @FunctionalInterface interface Space { long usable() throws IOException; }

    private static final int BUFFER_BYTES = 64 * 1024;
    private static final int IN_MEMORY_WRITE_THRESHOLD = 2 * 1024 * 1024;
    private static final int MAX_POOLED = 16;
    private static final ConcurrentLinkedQueue<byte[]> BUFFER_POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger POOLED_BUFFERS = new AtomicInteger();
    private static final ConcurrentLinkedQueue<MessageDigest> DIGEST_POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger POOLED_DIGESTS = new AtomicInteger();

    private final Path root, staging, sha256Root;
    private final long reserveBytes;
    private final boolean checkDiskBudget;
    private final Force force;
    private final Space space;
    private final SmallBlobPacks packs;
    private final AtomicIntegerArray createdShards = new AtomicIntegerArray(256);
    private final Set<ContentHandle> verifiedInSession = ConcurrentHashMap.newKeySet();
    private volatile int loosePresence; // 0 = unknown, 1 = empty, 2 = has shard(s)

    private static final class DirectBytes extends ByteArrayOutputStream {
        DirectBytes(int initialCapacity) { super(initialCapacity); }
        byte[] rawBuffer() { return buf; }
    }

    public StreamingContentStore(Path root) throws IOException { this(root, 0); }
    public StreamingContentStore(Path root, long reserveBytes) throws IOException {
        this(root, reserveBytes, channel -> channel.force(true));
    }
    StreamingContentStore(Path root, long reserveBytes, Force force) throws IOException {
        this(root, reserveBytes, force, null);
    }
    StreamingContentStore(Path root, long reserveBytes, Force force, Space space) throws IOException {
        if (reserveBytes < 0) throw new IllegalArgumentException("Negative disk reserve");
        this.force = Objects.requireNonNull(force);
        this.root = directory(root);
        this.staging = directory(this.root.resolve("staging"));
        this.reserveBytes = reserveBytes;
        this.checkDiskBudget = reserveBytes > 0 || space != null;
        this.sha256Root = directory(this.root.resolve("sha256"));
        this.packs = new SmallBlobPacks(this.root, reserveBytes);
        var store = space == null ? Files.getFileStore(staging) : null;
        this.space = space == null ? store::getUsableSpace : space;
    }

    static byte[] borrowBuffer() {
        byte[] buffer = BUFFER_POOL.poll();
        if (buffer != null) {
            POOLED_BUFFERS.decrementAndGet();
            return buffer;
        }
        return new byte[BUFFER_BYTES];
    }

    static void releaseBuffer(byte[] buffer) {
        if (buffer != null && buffer.length == BUFFER_BYTES && POOLED_BUFFERS.get() < MAX_POOLED) {
            POOLED_BUFFERS.incrementAndGet();
            BUFFER_POOL.offer(buffer);
        }
    }

    static MessageDigest borrowSha256() {
        MessageDigest digest = DIGEST_POOL.poll();
        if (digest != null) {
            POOLED_DIGESTS.decrementAndGet();
            digest.reset();
            return digest;
        }
        return sha256();
    }

    static void releaseSha256(MessageDigest digest) {
        if (digest != null && POOLED_DIGESTS.get() < MAX_POOLED) {
            digest.reset();
            POOLED_DIGESTS.incrementAndGet();
            DIGEST_POOL.offer(digest);
        }
    }

    static Path directory(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        safe(absolute);
        Files.createDirectories(absolute);
        if (!Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) throw new IOException("UNSAFE_STORAGE");
        return absolute.toRealPath();
    }

    /** Require existing storage without following linked ancestors; canonicalize
     * benign platform aliases such as Windows 8.3 names only after validation. */
    public static Path existingDirectory(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        safe(absolute);
        if (!Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) throw new IOException("UNSAFE_STORAGE");
        return absolute.toRealPath();
    }

    static void safe(Path path) throws IOException {
        for (Path p = path.toAbsolutePath().normalize(); p != null; p = p.getParent()) {
            try {
                var attributes = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                // Windows junctions are reparse points (isOther), not symbolic links.
                if (attributes.isSymbolicLink() || attributes.isOther()) throw new IOException("UNSAFE_PATH");
            } catch (NoSuchFileException missing) { /* Prospective storage paths may not exist yet. */ }
        }
    }

    /** Validate a descendant path up to an already-canonicalized root, including the root itself,
     * without re-statting invariant OS ancestors above the root on every CAS operation. */
    static void safeWithin(Path verifiedRoot, Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(verifiedRoot)) throw new IOException("UNSAFE_PATH");
        for (Path p = normalized; p != null; p = p.getParent()) {
            try {
                var attributes = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isSymbolicLink() || attributes.isOther()) throw new IOException("UNSAFE_PATH");
            } catch (NoSuchFileException missing) { /* Prospective storage paths may not exist yet. */ }
            if (p.equals(verifiedRoot)) break;
        }
    }

    static void ensureSubdirectory(Path root, Path dir) throws IOException {
        safeWithin(root, dir);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(dir);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("UNSAFE_STORAGE");
        }
    }

    void ensureStaging() throws IOException {
        ensureSubdirectory(root, staging);
    }

    static void createLinkWithRetry(Path target, Path source) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Files.createLink(target, source);
                return;
            } catch (FileAlreadyExistsException | NoSuchFileException | UnsupportedOperationException exact) {
                throw exact;
            } catch (FileSystemException transientLock) {
                last = transientLock;
            }
            if (attempt < 2) {
                try {
                    Thread.sleep(25L << attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            }
        }
        throw last;
    }

    static void deleteIfExistsQuietly(Path path) throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Files.deleteIfExists(path);
                return;
            } catch (NoSuchFileException missing) {
                return;
            } catch (FileSystemException transientLock) {
                if (attempt == 2) throw transientLock;
            }
            try {
                Thread.sleep(25L << attempt);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void ensureShard(String hexPrefix, Path shard) throws IOException {
        int index = Integer.parseInt(hexPrefix, 16);
        if (createdShards.get(index) == 1 && Files.isDirectory(shard, LinkOption.NOFOLLOW_LINKS)) {
            safeWithin(root, shard);
            return;
        }
        ensureSubdirectory(root, shard);
        createdShards.set(index, 1);
        loosePresence = 2;
    }

    private boolean mayHaveLooseObjects() {
        int state = loosePresence;
        if (state != 0) return state == 2;
        try (var children = Files.newDirectoryStream(sha256Root)) {
            boolean any = children.iterator().hasNext();
            loosePresence = any ? 2 : 1;
            return any;
        } catch (IOException ignored) {
            return false;
        }
    }

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    @Override public ContentHandle put(InputStream input, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(input);
        return writeInternal(output -> {
            byte[] buffer = borrowBuffer();
            try {
                int count;
                while ((count = input.read(buffer)) != -1) if (count > 0) output.write(buffer, 0, count);
            } finally {
                releaseBuffer(buffer);
            }
        }, cancelled);
    }

    /** Fast local-file capture: single-read in-memory hash for files up to 2 MB (zero double read on miss,
     * zero temp file / fsync on warm hit), and hash-first skip for larger warm-CAS files. */
    ContentHandle putLocalFile(Path sourceFile, Set<ContentHandle> verifiedInRun, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(sourceFile);
        Objects.requireNonNull(cancelled);
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
        long fileSize = Files.size(sourceFile);
        if (fileSize <= 2L * 1024 * 1024) {
            if (reserveBytes > 0 && space.usable() < reserveBytes) throw new IOException("WAITING_FOR_DISK");
            byte[] raw;
            try (var input = Files.newInputStream(sourceFile, LinkOption.NOFOLLOW_LINKS)) {
                raw = input.readNBytes((int) Math.min(fileSize + 1, 2 * 1024 * 1024 + 1));
            }
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (raw.length <= 2 * 1024 * 1024) {
                MessageDigest hash = borrowSha256();
                ContentHandle candidate;
                try {
                    candidate = new ContentHandle(new ContentDigest("sha256:" + HexFormat.of().formatHex(hash.digest(raw))), raw.length);
                } finally {
                    releaseSha256(hash);
                }
                if (hasLoose(candidate) || packs.contains(candidate)) {
                    if (verifiedInRun == null || !verifiedInRun.contains(candidate)) {
                        if (!verify(candidate, cancelled)) throw new IOException("CAS_CORRUPT");
                        if (verifiedInRun != null) verifiedInRun.add(candidate);
                    }
                    verifiedInSession.add(candidate);
                    return candidate;
                }
                ContentHandle stored = writeInternal(out -> out.write(raw), cancelled);
                if (verifiedInRun != null) verifiedInRun.add(stored);
                verifiedInSession.add(stored);
                return stored;
            }
        }
        if (mayHaveLooseObjects()) {
            if (reserveBytes > 0 && space.usable() < reserveBytes) throw new IOException("WAITING_FOR_DISK");
            byte[] buffer = borrowBuffer();
            MessageDigest hash = borrowSha256();
            long bytes = 0;
            ContentHandle candidate;
            try (var input = Files.newInputStream(sourceFile, LinkOption.NOFOLLOW_LINKS)) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                    hash.update(buffer, 0, count);
                    bytes = Math.addExact(bytes, count);
                }
                candidate = new ContentHandle(new ContentDigest("sha256:" + HexFormat.of().formatHex(hash.digest())), bytes);
            } catch (ArithmeticException overflow) {
                throw new IOException("CONTENT_SIZE_OVERFLOW");
            } finally {
                releaseSha256(hash);
                releaseBuffer(buffer);
            }
            Path existing = path(candidate);
            if (Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                if (verifiedInRun == null || !verifiedInRun.contains(candidate)) {
                    if (!verify(candidate, cancelled)) throw new IOException("CAS_CORRUPT");
                    if (verifiedInRun != null) verifiedInRun.add(candidate);
                }
                verifiedInSession.add(candidate);
                return candidate;
            }
        }
        try (var input = Files.newInputStream(sourceFile, LinkOption.NOFOLLOW_LINKS)) {
            ContentHandle stored = put(input, cancelled);
            if (verifiedInRun != null) verifiedInRun.add(stored);
            verifiedInSession.add(stored);
            return stored;
        }
    }

    @Override public ContentHandle write(ContentWriter writer, BooleanSupplier cancelled) throws IOException {
        return writeInternal(writer, cancelled);
    }

    private ContentHandle writeInternal(ContentWriter writer, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(writer); Objects.requireNonNull(cancelled);
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
        MessageDigest hash = borrowSha256();
        long[] size = {0};
        Path[] temp = { null };
        FileChannel[] channel = { null };
        try {
            var budget = checkDiskBudget ? new DiskBudget() : null;
            DirectBytes[] mem = { new DirectBytes(8192) };
            var output = new OutputStream() {
                @Override public void write(int value) throws IOException { write(new byte[]{(byte)value}, 0, 1); }
                @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                    Objects.checkFromIndexSize(offset, count, bytes.length);
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                    if (count == 0) return;
                    while (count > 0) {
                        int chunk = budget != null ? budget.claim(count) : count;
                        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                        long nextSize = Math.addExact(size[0], chunk);
                        if (mem[0] != null) {
                            if (nextSize <= IN_MEMORY_WRITE_THRESHOLD) {
                                mem[0].write(bytes, offset, chunk);
                            } else {
                                ensureStaging();
                                Path part = Files.createTempFile(staging, "blob-", ".part");
                                temp[0] = part;
                                FileChannel ch = FileChannel.open(part, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                                channel[0] = ch;
                                int bufferedLen = mem[0].size();
                                if (bufferedLen > 0) {
                                    var buf = ByteBuffer.wrap(mem[0].rawBuffer(), 0, bufferedLen);
                                    while (buf.hasRemaining()) ch.write(buf);
                                }
                                mem[0] = null;
                                var buf = ByteBuffer.wrap(bytes, offset, chunk);
                                while (buf.hasRemaining()) ch.write(buf);
                            }
                        } else {
                            var buf = ByteBuffer.wrap(bytes, offset, chunk);
                            while (buf.hasRemaining()) channel[0].write(buf);
                        }
                        size[0] = nextSize;
                        hash.update(bytes, offset, chunk);
                        offset += chunk;
                        count -= chunk;
                    }
                }
            };
            var destination = new BufferedOutputStream(output, BUFFER_BYTES);
            writer.write(destination); destination.flush();
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (checkDiskBudget && space.usable() < reserveBytes) throw new IOException("WAITING_FOR_DISK");
            ContentHandle handle = new ContentHandle(new ContentDigest("sha256:" + HexFormat.of().formatHex(hash.digest())), size[0]);
            if (mem[0] != null) {
                if (hasLoose(handle) || packs.contains(handle)) {
                    if (!verify(handle, cancelled)) throw new IOException("CAS_CORRUPT");
                    verifiedInSession.add(handle);
                    return handle;
                }
                ensureStaging();
                temp[0] = Files.createTempFile(staging, "blob-", ".part");
                channel[0] = FileChannel.open(temp[0], StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                int bufferedLen = mem[0].size();
                if (bufferedLen > 0) {
                    var buf = ByteBuffer.wrap(mem[0].rawBuffer(), 0, bufferedLen);
                    while (buf.hasRemaining()) channel[0].write(buf);
                }
                force(channel[0]);
                channel[0].close();
                channel[0] = null;
            } else {
                if (hasLoose(handle) || packs.contains(handle)) {
                    if (!verify(handle, cancelled)) throw new IOException("CAS_CORRUPT");
                    verifiedInSession.add(handle);
                    return handle;
                }
                force(channel[0]);
                channel[0].close();
                channel[0] = null;
            }
            Path target = path(handle);
            ensureShard(handle.digest().value().substring(7, 9), target.getParent());
            try { createLinkWithRetry(target, temp[0]); loosePresence = 2; }
            catch (FileAlreadyExistsException exists) { if (!verify(handle, cancelled)) throw new IOException("CAS_CORRUPT"); }
            catch (UnsupportedOperationException unavailable) { throw new IOException("ATOMIC_PUBLICATION_UNAVAILABLE"); }
            verifiedInSession.add(handle);
            return handle;
        } catch (ArithmeticException overflow) { throw new IOException("CONTENT_SIZE_OVERFLOW"); }
        finally {
            if (channel[0] != null) {
                try { channel[0].close(); } catch (IOException ignored) {}
            }
            releaseSha256(hash);
            if (temp[0] != null) deleteIfExistsQuietly(temp[0]);
        }
    }

    /** Conservative allowance between fresh samples. Bounds probe frequency by bytes/time,
     * including a producer's single huge write; OS write failures still abort publication. */
    private final class DiskBudget {
        private static final int SAMPLE_BYTES = 8 * 1024 * 1024;
        private long allowance, sampledAt;
        private int remaining;
        int claim(int requested) throws IOException {
            long now = System.nanoTime();
            if (remaining == 0 || now - sampledAt >= 1_000_000_000L || allowance < Math.min(requested, remaining)) {
                long usable = space.usable();
                if (usable < reserveBytes) throw new IOException("WAITING_FOR_DISK");
                allowance = usable - reserveBytes; remaining = SAMPLE_BYTES; sampledAt = now;
            }
            int chunk = Math.min(requested, remaining);
            if (chunk > allowance) throw new IOException("WAITING_FOR_DISK");
            allowance -= chunk; remaining -= chunk; return chunk;
        }
    }

    private Path loosePath(ContentHandle handle) {
        String hex = handle.digest().value().substring(7);
        return sha256Root.resolve(hex.substring(0, 2)).resolve(hex.substring(2));
    }

    Path path(ContentHandle handle) throws IOException {
        Path path = loosePath(handle);
        safeWithin(root, path);
        return path;
    }

    /** Windows NTFS-safe atomic move with bounded exponential backoff for transient AV/indexer locks. */
    public static void moveAtomicWithRetry(Path source, Path target) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException | FileAlreadyExistsException transientLock) {
                last = transientLock;
                if (attempt == 4) break;
                try {
                    Thread.sleep(10L << attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("MOVE_INTERRUPTED", interrupted);
                }
            }
        }
        throw Objects.requireNonNull(last);
    }

    boolean hasLoose(ContentHandle handle) { return Files.exists(loosePath(handle), LinkOption.NOFOLLOW_LINKS); }

    /** O(1) presence + size check across loose CAS and SmallBlobPacks footer index without re-hashing payload bytes. */
    public boolean hasObjectFast(ContentHandle handle) throws IOException {
        Objects.requireNonNull(handle);
        if (hasLoose(handle)) {
            Path file = path(handle);
            return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == handle.size();
        }
        return packs.contains(handle);
    }

    /** Reads all bytes, reusing same-session SHA-256 verification when already authenticated in this store. */
    public byte[] readSessionVerifiedBytes(ContentHandle handle) throws IOException {
        Objects.requireNonNull(handle);
        if (handle.size() > Integer.MAX_VALUE - 8) throw new IOException("CONTENT_SIZE_OVERFLOW");
        if (verifiedInSession.contains(handle)) {
            if (hasLoose(handle)) {
                Path file = path(handle);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != handle.size())
                    throw new IOException("CAS_UNAVAILABLE");
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length != handle.size()) throw new IOException("CAS_CORRUPT");
                return bytes;
            }
            byte[] packed = packs.readSizeChecked(handle);
            if (packed == null) throw new IOException("CAS_UNAVAILABLE");
            return packed;
        }
        return readVerifiedBytes(handle);
    }

    /** Reads and SHA-256-authenticates all bytes of an object in a single pass. */
    public byte[] readVerifiedBytes(ContentHandle handle) throws IOException {
        Objects.requireNonNull(handle);
        if (handle.size() > Integer.MAX_VALUE - 8) throw new IOException("CONTENT_SIZE_OVERFLOW");
        if (hasLoose(handle)) {
            Path file = path(handle);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != handle.size())
                throw new IOException("CAS_UNAVAILABLE");
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length != handle.size()) throw new IOException("CAS_CORRUPT");
            MessageDigest md = borrowSha256();
            try {
                if (!handle.digest().value().equals("sha256:" + HexFormat.of().formatHex(md.digest(bytes))))
                    throw new IOException("CAS_CORRUPT");
            } finally {
                releaseSha256(md);
            }
            verifiedInSession.add(handle);
            return bytes;
        }
        byte[] packed = packs.readVerified(handle);
        if (packed == null) throw new IOException("CAS_UNAVAILABLE");
        verifiedInSession.add(handle);
        return packed;
    }

    @Override public InputStream open(ContentHandle handle) throws IOException {
        if (hasLoose(handle)) {
            Path file = path(handle);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != handle.size()) throw new IOException("CAS_UNAVAILABLE");
            return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
        }
        var packed = packs.open(handle);
        if (packed == null) throw new IOException("CAS_UNAVAILABLE");
        return packed;
    }

    /** One forced immutable pack precedes any inventory commit.
     * Bounds apply to one batch, never to repository admission. */
    void putSmallBatch(Collection<byte[]> values) throws IOException {
        packs.put(values, this);
    }

    void putSmallBatch(Map<ContentHandle, byte[]> entries, Set<ContentHandle> verifiedInRun) throws IOException {
        packs.putPrehashed(entries, verifiedInRun, this);
        verifiedInSession.addAll(entries.keySet());
    }

    void force(FileChannel channel) throws IOException { force.flush(channel); }

    @Override public InputStream range(ContentHandle handle, long offset, long length) throws IOException {
        if (offset < 0 || length < 0 || offset > handle.size() || length > handle.size() - offset) throw new IllegalArgumentException("Invalid content range");
        var input = open(handle);
        try { input.skipNBytes(offset); }
        catch (IOException invalid) { input.close(); throw invalid; }
        return new FilterInputStream(input) {
            long remaining = length;
            @Override public int read() throws IOException { if (remaining == 0) return -1; int b = in.read(); if (b == -1) throw new EOFException(); remaining--; return b; }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                Objects.checkFromIndexSize(off, len, b.length); if (len == 0) return 0; if (remaining == 0) return -1;
                int n = in.read(b, off, (int)Math.min(len, remaining)); if (n == -1) throw new EOFException(); remaining -= n; return n;
            }
        };
    }

    @Override public boolean verify(ContentHandle handle) throws IOException {
        return verify(handle, () -> false);
    }

    public boolean verify(ContentHandle handle, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new CancellationException();
        if (hasLoose(handle)) {
            Path file = path(handle);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != handle.size()) {
                return false;
            }
        } else if (handle.size() <= SmallBlobPacks.MAX_BLOB) {
            try {
                boolean ok = packs.readVerified(handle) != null;
                if (ok) verifiedInSession.add(handle);
                return ok;
            } catch (IOException corrupt) {
                if (corrupt.getMessage() != null && corrupt.getMessage().startsWith("CAS_")) {
                    return false;
                }
                throw corrupt;
            }
        }
        byte[] buffer = borrowBuffer();
        MessageDigest digest = borrowSha256();
        try (var input = open(handle)) {
            int count; long bytes = 0;
            while ((count = input.read(buffer)) != -1) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                digest.update(buffer, 0, count); bytes = Math.addExact(bytes, count);
            }
            boolean ok = bytes == handle.size() && handle.digest().value().equals("sha256:" + HexFormat.of().formatHex(digest.digest()));
            if (ok) verifiedInSession.add(handle);
            return ok;
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException unavailable) {
            if (unavailable.getMessage() != null && unavailable.getMessage().startsWith("CAS_")) {
                return false;
            }
            throw unavailable;
        } finally {
            releaseSha256(digest);
            releaseBuffer(buffer);
        }
    }
}

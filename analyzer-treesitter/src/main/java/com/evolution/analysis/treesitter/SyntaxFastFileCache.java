package com.evolution.analysis.treesitter;

import com.evolution.analysis.contract.common.ContentDigest;
import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.polyglot.SourceCoordinates;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.Pass1File;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.RawCallRef;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.RawTypeRef;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.StructuralEdge;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.StructuralEdgeKind;
import com.evolution.analysis.treesitter.TreeSitterSourceFrontend.StructuralSymbol;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded file-level Pass-1 and dependency-scoped Pass-2 cache for {@code --mode=syntax-fast}.
 *
 * <p>Pass 1 entries are keyed by {@code (provider, language, normalizedPath, fileSha256)} and
 * optionally persisted asynchronously on disk in a versioned SHA-256-authenticated binary format.
 * Pass 2 edge resolution results are keyed in memory by {@code (pass1Key, globalSymbolsDigest)}
 * (O(1) fast path for NO_CHANGE / body-only edits) and {@code (pass1Key, dependencySignature)}
 * (fine-grained dependency-bucket invalidation for signature edits), guaranteeing bit-identical
 * {@link TreeSitterSourceFrontend.SyntaxFastResult} parity with cold runs (I2).
 */
public final class SyntaxFastFileCache {
    private static final byte[] MAGIC = "SFP1".getBytes(StandardCharsets.US_ASCII);
    private static final int FORMAT_VERSION = 1;
    private static final int DEFAULT_MAX_ENTRIES = 16_384;

    private record Pass2Key(ContentDigest pass1Key, ContentDigest scopeDigest) {}

    private final Path diskDir;
    private final int maxEntries;
    private volatile boolean diskKnownEmpty;
    private final Set<String> createdPrefixDirs;
    private final ThreadPoolExecutor diskWriter;
    private final Map<ContentDigest, Pass1File> pass1Memory;
    private final Map<Pass2Key, List<StructuralEdge>> pass2GlobalMemory;
    private final Map<Pass2Key, List<StructuralEdge>> pass2DepMemory;
    private final AtomicLong pass1Hits = new AtomicLong();
    private final AtomicLong pass1Misses = new AtomicLong();
    private final AtomicLong pass2Hits = new AtomicLong();
    private final AtomicLong pass2Misses = new AtomicLong();

    public SyntaxFastFileCache() {
        this(null, DEFAULT_MAX_ENTRIES);
    }

    public SyntaxFastFileCache(Path diskDir) {
        this(diskDir, DEFAULT_MAX_ENTRIES);
    }

    public SyntaxFastFileCache(Path diskDir, int maxEntries) {
        this.diskDir = diskDir == null ? null : diskDir.toAbsolutePath().normalize();
        this.maxEntries = Math.max(128, maxEntries);
        this.diskKnownEmpty = isDiskCacheEmpty(this.diskDir);
        this.createdPrefixDirs = ConcurrentHashMap.newKeySet();
        if (this.diskDir != null) {
            ThreadPoolExecutor writer = new ThreadPoolExecutor(
                    1, 1, 5L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(4096),
                    r -> {
                        Thread t = new Thread(r, "evo-sfp1-disk-writer");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.DiscardPolicy());
            writer.allowCoreThreadTimeOut(true);
            this.diskWriter = writer;
        } else {
            this.diskWriter = null;
        }
        this.pass1Memory = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<ContentDigest, Pass1File> eldest) {
                return size() > SyntaxFastFileCache.this.maxEntries;
            }
        });
        this.pass2GlobalMemory = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Pass2Key, List<StructuralEdge>> eldest) {
                return size() > SyntaxFastFileCache.this.maxEntries;
            }
        });
        this.pass2DepMemory = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Pass2Key, List<StructuralEdge>> eldest) {
                return size() > SyntaxFastFileCache.this.maxEntries;
            }
        });
    }

    private static boolean isDiskCacheEmpty(Path dir) {
        if (dir == null || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (var stream = Files.list(dir)) {
            return stream.findFirst().isEmpty();
        } catch (IOException ignored) {
            return false;
        }
    }

    /** Waits deterministically for queued background Pass-1 disk writes to finish (for restart/persistence tests). */
    public void flushDiskWrites() {
        if (diskWriter == null) {
            return;
        }
        try {
            diskWriter.submit(() -> {}).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RejectedExecutionException ignored) {
            // Best-effort flush for pure acceleration cache.
        }
    }

    public record Stats(long pass1Hits, long pass1Misses, long pass2Hits, long pass2Misses) {}

    public Stats stats() {
        return new Stats(pass1Hits.get(), pass1Misses.get(), pass2Hits.get(), pass2Misses.get());
    }

    public void resetStats() {
        pass1Hits.set(0);
        pass1Misses.set(0);
        pass2Hits.set(0);
        pass2Misses.set(0);
    }

    static ContentDigest pass1Key(String language, String normalizedPath, ContentDigest fileSha256) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md))) {
                out.writeUTF("syntax-fast-p1:v1");
                out.writeUTF(TreeSitterSourceFrontend.SYNTAX_FAST_PROVIDER);
                out.writeUTF(language);
                out.writeUTF(normalizedPath);
                out.writeUTF(fileSha256.value());
                out.flush();
            }
            return new ContentDigest("sha256:" + HexFormat.of().formatHex(md.digest()));
        } catch (NoSuchAlgorithmException | IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    Optional<Pass1File> getPass1(ContentDigest key) {
        if (Boolean.getBoolean("evo.incremental.disabled")) {
            pass1Misses.incrementAndGet();
            return Optional.empty();
        }
        Pass1File mem = pass1Memory.get(key);
        if (mem != null) {
            pass1Hits.incrementAndGet();
            return Optional.of(mem);
        }
        if (diskDir != null && !diskKnownEmpty) {
            Optional<Pass1File> fromDisk = readDiskPass1(key);
            if (fromDisk.isPresent()) {
                pass1Memory.put(key, fromDisk.orElseThrow());
                pass1Hits.incrementAndGet();
                return fromDisk;
            }
        }
        pass1Misses.incrementAndGet();
        return Optional.empty();
    }

    void putPass1(ContentDigest key, Pass1File value) {
        if (value == null || value.failed() || Boolean.getBoolean("evo.incremental.disabled")) {
            return;
        }
        pass1Memory.put(key, value);
        if (diskWriter != null) {
            diskWriter.execute(() -> writeDiskPass1(key, value));
        }
    }

    Optional<List<StructuralEdge>> getPass2ByGlobal(ContentDigest pass1Key, ContentDigest globalSymbolsDigest) {
        if (Boolean.getBoolean("evo.incremental.disabled")) {
            return Optional.empty();
        }
        List<StructuralEdge> hit = pass2GlobalMemory.get(new Pass2Key(pass1Key, globalSymbolsDigest));
        if (hit != null) {
            pass2Hits.incrementAndGet();
            return Optional.of(hit);
        }
        return Optional.empty();
    }

    Optional<List<StructuralEdge>> getPass2ByDep(ContentDigest pass1Key, ContentDigest depSignature,
                                                  ContentDigest globalSymbolsDigest) {
        if (Boolean.getBoolean("evo.incremental.disabled")) {
            pass2Misses.incrementAndGet();
            return Optional.empty();
        }
        List<StructuralEdge> hit = pass2DepMemory.get(new Pass2Key(pass1Key, depSignature));
        if (hit != null) {
            pass2GlobalMemory.put(new Pass2Key(pass1Key, globalSymbolsDigest), hit);
            pass2Hits.incrementAndGet();
            return Optional.of(hit);
        }
        pass2Misses.incrementAndGet();
        return Optional.empty();
    }

    void putPass2(ContentDigest pass1Key, ContentDigest globalSymbolsDigest, ContentDigest depSignature,
                  List<StructuralEdge> edges) {
        if (Boolean.getBoolean("evo.incremental.disabled")) {
            return;
        }
        List<StructuralEdge> immutable = List.copyOf(edges);
        pass2GlobalMemory.put(new Pass2Key(pass1Key, globalSymbolsDigest), immutable);
        if (depSignature != null) {
            pass2DepMemory.put(new Pass2Key(pass1Key, depSignature), immutable);
        }
    }

    static ContentDigest computeGlobalSymbolsDigest(Collection<StructuralSymbol> sortedSymbols) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md))) {
                out.writeUTF("syntax-fast-global-syms:v1");
                out.writeInt(sortedSymbols.size());
                for (var sym : sortedSymbols) {
                    writeLongUtf(out, sym.fqn());
                    writeLongUtf(out, sym.kind());
                    writeLongUtf(out, sym.language());
                    writeLongUtf(out, sym.path());
                    writeLongUtf(out, sym.enclosingFqn());
                }
                out.flush();
            }
            return new ContentDigest("sha256:" + HexFormat.of().formatHex(md.digest()));
        } catch (NoSuchAlgorithmException | IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Computes a deterministic digest over ONLY the global symbol table entries that {@code pf}
     * can touch during Pass-2 {@code resolvePass2File}, enabling exact dependency-scoped invalidation.
     */
    static ContentDigest computeDependencySignature(
            Pass1File pf,
            Map<String, StructuralSymbol> byFqn,
            Map<String, List<StructuralSymbol>> typesBySimpleName,
            Map<String, List<StructuralSymbol>> methodsByOwnerAndName,
            Map<String, List<StructuralSymbol>> methodsByLangAndName) {
        try {
            var queriedFqns = new TreeSet<String>();
            var queriedTypeSimpleNames = new TreeSet<String>();
            var queriedMethodOwnerKeys = new TreeSet<String>();
            var queriedLangMethodKeys = new TreeSet<String>();

            for (var ref : pf.typeRefs()) {
                collectTypeLookupTargets(ref.rawType(), ref.ownerFqn(), pf,
                        queriedFqns, queriedTypeSimpleNames);
            }
            for (var call : pf.callRefs()) {
                String recv = call.receiver();
                if (recv.isEmpty() || "this".equals(recv) || "self".equals(recv)) {
                    queriedMethodOwnerKeys.add(call.ownerTypeFqn() + "#" + call.callee());
                }
                if (!recv.isEmpty() && !"this".equals(recv) && !"self".equals(recv)) {
                    String varType = call.localVarTypes().get(recv);
                    if (varType == null && !call.ownerTypeFqn().isEmpty()) {
                        var fields = pf.fieldTypesByOwner().get(call.ownerTypeFqn());
                        if (fields != null) varType = fields.get(recv);
                    }
                    String typeHint = varType != null ? varType : recv;
                    collectTypeLookupTargets(typeHint, call.ownerTypeFqn(), pf,
                            queriedFqns, queriedTypeSimpleNames);
                    // Also capture candidate target owner#callee buckets for any matching type
                    String cleanHint = stripGeneric(typeHint);
                    if (!cleanHint.isEmpty()) {
                        String simpleHint = cleanHint.contains(".")
                                ? cleanHint.substring(cleanHint.lastIndexOf('.') + 1) : cleanHint;
                        for (var cand : typesBySimpleName.getOrDefault(simpleHint, List.of())) {
                            if (cand.language().equals(pf.language())) {
                                queriedMethodOwnerKeys.add(cand.fqn() + "#" + call.callee());
                            }
                        }
                        for (String candFqn : candidateExactFqns(cleanHint, call.ownerTypeFqn(), pf)) {
                            StructuralSymbol s = byFqn.get(candFqn);
                            if (s != null) {
                                queriedMethodOwnerKeys.add(s.fqn() + "#" + call.callee());
                            }
                        }
                    }
                }
                if (recv.isEmpty()) {
                    queriedMethodOwnerKeys.add(pf.packageOrModule() + "#" + call.callee());
                    queriedLangMethodKeys.add(pf.language() + "|" + call.callee());
                }
            }

            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md))) {
                out.writeUTF("syntax-fast-dep-sig:v1");
                out.writeInt(queriedFqns.size());
                for (String fqn : queriedFqns) {
                    writeLongUtf(out, fqn);
                    StructuralSymbol sym = byFqn.get(fqn);
                    out.writeBoolean(sym != null);
                    if (sym != null) writeSymIdentity(out, sym);
                }
                out.writeInt(queriedTypeSimpleNames.size());
                for (String simple : queriedTypeSimpleNames) {
                    writeLongUtf(out, simple);
                    List<StructuralSymbol> cands = typesBySimpleName.getOrDefault(simple, List.of());
                    out.writeInt(cands.size());
                    for (var s : cands) {
                        if (s.language().equals(pf.language())) {
                            out.writeBoolean(true);
                            writeSymIdentity(out, s);
                        } else {
                            out.writeBoolean(false);
                        }
                    }
                }
                out.writeInt(queriedMethodOwnerKeys.size());
                for (String mKey : queriedMethodOwnerKeys) {
                    writeLongUtf(out, mKey);
                    List<StructuralSymbol> methods = methodsByOwnerAndName.getOrDefault(mKey, List.of());
                    out.writeInt(methods.size());
                    for (var m : methods) writeSymIdentity(out, m);
                }
                out.writeInt(queriedLangMethodKeys.size());
                for (String lKey : queriedLangMethodKeys) {
                    writeLongUtf(out, lKey);
                    List<StructuralSymbol> methods = methodsByLangAndName.getOrDefault(lKey, List.of());
                    out.writeInt(methods.size());
                    for (var m : methods) writeSymIdentity(out, m);
                }
                out.flush();
            }
            return new ContentDigest("sha256:" + HexFormat.of().formatHex(md.digest()));
        } catch (NoSuchAlgorithmException | IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String stripGeneric(String rawType) {
        if (rawType == null) return "";
        String clean = rawType.strip();
        int lt = clean.indexOf('<');
        return lt > 0 ? clean.substring(0, lt).strip() : clean;
    }

    private static List<String> candidateExactFqns(String clean, String ownerFqn, Pass1File pf) {
        var list = new ArrayList<String>(4 + pf.wildcardImports().size());
        list.add(clean);
        String imported = pf.explicitImports().get(clean);
        if (imported != null) list.add(imported);
        if (ownerFqn != null && !ownerFqn.isEmpty()) list.add(ownerFqn + "." + clean);
        if (!pf.packageOrModule().isEmpty()) list.add(pf.packageOrModule() + "." + clean);
        for (String wp : pf.wildcardImports()) list.add(wp + "." + clean);
        return list;
    }

    private static void collectTypeLookupTargets(
            String rawType, String ownerFqn, Pass1File pf,
            Set<String> queriedFqns, Set<String> queriedSimpleNames) {
        String clean = stripGeneric(rawType);
        if (clean.isEmpty()) return;
        queriedFqns.addAll(candidateExactFqns(clean, ownerFqn, pf));
        String simple = clean.contains(".") ? clean.substring(clean.lastIndexOf('.') + 1) : clean;
        queriedSimpleNames.add(simple);
    }

    private static void writeSymIdentity(DataOutputStream out, StructuralSymbol s) throws IOException {
        writeLongUtf(out, s.fqn());
        writeLongUtf(out, s.path());
        writeLongUtf(out, s.kind());
    }

    private Path diskPath(ContentDigest key) {
        String hex = key.value().substring(7);
        return diskDir.resolve(hex.substring(0, 2)).resolve(hex + ".sfp1");
    }

    private Optional<Pass1File> readDiskPass1(ContentDigest key) {
        Path path = diskPath(key);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            byte[] all = Files.readAllBytes(path);
            if (all.length < MAGIC.length + 32) {
                Files.deleteIfExists(path);
                return Optional.empty();
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(all, 0, all.length - 32);
            byte[] actual = md.digest();
            byte[] expected = Arrays.copyOfRange(all, all.length - 32, all.length);
            if (!MessageDigest.isEqual(actual, expected)) {
                Files.deleteIfExists(path);
                return Optional.empty();
            }
            try (var in = new DataInputStream(new ByteArrayInputStream(all, 0, all.length - 32))) {
                byte[] magic = in.readNBytes(MAGIC.length);
                if (!Arrays.equals(MAGIC, magic)) return Optional.empty();
                int version = in.readInt();
                if (version != FORMAT_VERSION) return Optional.empty();
                Pass1File pf = readPass1(in);
                if (in.read() != -1) return Optional.empty();
                return Optional.of(pf);
            }
        } catch (IOException | RuntimeException | NoSuchAlgorithmException corrupt) {
            try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            return Optional.empty();
        }
    }

    private void writeDiskPass1(ContentDigest key, Pass1File pf) {
        Path target = diskPath(key);
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            diskKnownEmpty = false;
            return;
        }
        try {
            Path parent = target.getParent();
            String prefix = parent.getFileName().toString();
            if (createdPrefixDirs.add(prefix)) {
                Files.createDirectories(parent);
            }
            var baos = new ByteArrayOutputStream(1024);
            try (var out = new DataOutputStream(baos)) {
                out.write(MAGIC);
                out.writeInt(FORMAT_VERSION);
                writePass1(out, pf);
                out.flush();
            }
            byte[] body = baos.toByteArray();
            byte[] trailer = MessageDigest.getInstance("SHA-256").digest(body);
            byte[] full = Arrays.copyOf(body, body.length + 32);
            System.arraycopy(trailer, 0, full, body.length, 32);
            Path tmp = Files.createTempFile(parent, "sfp1-", ".tmp");
            try {
                Files.write(tmp, full, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException atomicUnsupported) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                diskKnownEmpty = false;
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | NoSuchAlgorithmException ignored) {
            // Pure acceleration cache; ignore transient disk errors cleanly.
        }
    }

    private static void writePass1(DataOutputStream out, Pass1File pf) throws IOException {
        writeLongUtf(out, pf.path());
        writeLongUtf(out, pf.language());
        writeLongUtf(out, pf.packageOrModule());
        out.writeInt(pf.explicitImports().size());
        for (var e : pf.explicitImports().entrySet()) {
            writeLongUtf(out, e.getKey());
            writeLongUtf(out, e.getValue());
        }
        out.writeInt(pf.wildcardImports().size());
        for (String w : pf.wildcardImports()) {
            writeLongUtf(out, w);
        }
        out.writeInt(pf.symbols().size());
        for (var s : pf.symbols()) {
            writeLongUtf(out, s.fqn());
            writeLongUtf(out, s.simpleName());
            writeLongUtf(out, s.packageOrModule());
            writeLongUtf(out, s.kind());
            writeLongUtf(out, s.language());
            writeLongUtf(out, s.path());
            writeRange(out, s.span());
            writeLongUtf(out, s.enclosingFqn());
            out.writeInt(s.annotations().size());
            for (String a : s.annotations()) writeLongUtf(out, a);
            writeLongUtf(out, s.trustTier().name());
        }
        out.writeInt(pf.typeRefs().size());
        for (var tr : pf.typeRefs()) {
            writeLongUtf(out, tr.ownerFqn());
            writeLongUtf(out, tr.edgeKind().name());
            writeLongUtf(out, tr.rawType());
            writeRange(out, tr.span());
        }
        out.writeInt(pf.callRefs().size());
        for (var cr : pf.callRefs()) {
            writeLongUtf(out, cr.callerFqn());
            writeLongUtf(out, cr.ownerTypeFqn());
            writeLongUtf(out, cr.receiver());
            writeLongUtf(out, cr.callee());
            out.writeInt(cr.localVarTypes().size());
            for (var lv : cr.localVarTypes().entrySet()) {
                writeLongUtf(out, lv.getKey());
                writeLongUtf(out, lv.getValue());
            }
            writeRange(out, cr.span());
        }
        out.writeInt(pf.fieldTypesByOwner().size());
        for (var ft : pf.fieldTypesByOwner().entrySet()) {
            writeLongUtf(out, ft.getKey());
            out.writeInt(ft.getValue().size());
            for (var kv : ft.getValue().entrySet()) {
                writeLongUtf(out, kv.getKey());
                writeLongUtf(out, kv.getValue());
            }
        }
        out.writeBoolean(pf.failed());
    }

    private static Pass1File readPass1(DataInputStream in) throws IOException {
        String path = readLongUtf(in);
        String language = readLongUtf(in);
        String pkg = readLongUtf(in);
        int expCount = in.readInt();
        var explicitImports = new LinkedHashMap<String, String>(Math.max(4, expCount * 2));
        for (int i = 0; i < expCount; i++) {
            explicitImports.put(readLongUtf(in), readLongUtf(in));
        }
        int wildCount = in.readInt();
        var wildcardImports = new ArrayList<String>(wildCount);
        for (int i = 0; i < wildCount; i++) {
            wildcardImports.add(readLongUtf(in));
        }
        int symCount = in.readInt();
        var symbols = new ArrayList<StructuralSymbol>(symCount);
        for (int i = 0; i < symCount; i++) {
            String fqn = readLongUtf(in);
            String simple = readLongUtf(in);
            String symPkg = readLongUtf(in);
            String kind = readLongUtf(in);
            String symLang = readLongUtf(in);
            String symPath = readLongUtf(in);
            SourceCoordinates.Range span = readRange(in);
            String enclosing = readLongUtf(in);
            int annCount = in.readInt();
            var anns = new ArrayList<String>(annCount);
            for (int j = 0; j < annCount; j++) anns.add(readLongUtf(in));
            TrustTier tier = TrustTier.valueOf(readLongUtf(in));
            symbols.add(new StructuralSymbol(fqn, simple, symPkg, kind, symLang, symPath, span, enclosing, anns, tier));
        }
        int trCount = in.readInt();
        var typeRefs = new ArrayList<RawTypeRef>(trCount);
        for (int i = 0; i < trCount; i++) {
            typeRefs.add(new RawTypeRef(
                    readLongUtf(in),
                    StructuralEdgeKind.valueOf(readLongUtf(in)),
                    readLongUtf(in),
                    readRange(in)));
        }
        int crCount = in.readInt();
        var callRefs = new ArrayList<RawCallRef>(crCount);
        for (int i = 0; i < crCount; i++) {
            String caller = readLongUtf(in);
            String owner = readLongUtf(in);
            String recv = readLongUtf(in);
            String callee = readLongUtf(in);
            int lvCount = in.readInt();
            var lv = new LinkedHashMap<String, String>(Math.max(4, lvCount * 2));
            for (int j = 0; j < lvCount; j++) {
                lv.put(readLongUtf(in), readLongUtf(in));
            }
            callRefs.add(new RawCallRef(caller, owner, recv, callee, Collections.unmodifiableMap(lv), readRange(in)));
        }
        int ftCount = in.readInt();
        var fieldTypes = new LinkedHashMap<String, Map<String, String>>(Math.max(4, ftCount * 2));
        for (int i = 0; i < ftCount; i++) {
            String owner = readLongUtf(in);
            int innerCount = in.readInt();
            var inner = new LinkedHashMap<String, String>(Math.max(4, innerCount * 2));
            for (int j = 0; j < innerCount; j++) {
                inner.put(readLongUtf(in), readLongUtf(in));
            }
            fieldTypes.put(owner, Collections.unmodifiableMap(inner));
        }
        boolean failed = in.readBoolean();
        return new Pass1File(path, language, pkg,
                Collections.unmodifiableMap(explicitImports),
                Collections.unmodifiableList(wildcardImports),
                Collections.unmodifiableList(symbols),
                Collections.unmodifiableList(typeRefs),
                Collections.unmodifiableList(callRefs),
                Collections.unmodifiableMap(fieldTypes),
                failed);
    }

    private static void writeRange(DataOutputStream out, SourceCoordinates.Range r) throws IOException {
        out.writeInt(r.start());
        out.writeInt(r.end());
        out.writeInt(r.startLine());
        out.writeInt(r.startColumn());
        out.writeInt(r.endLine());
        out.writeInt(r.endColumn());
    }

    private static SourceCoordinates.Range readRange(DataInputStream in) throws IOException {
        return new SourceCoordinates.Range(
                in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
    }

    private static void writeLongUtf(DataOutputStream out, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readLongUtf(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > 16_000_000) throw new IOException("SFP1_INVALID_UTF_LEN:" + len);
        byte[] bytes = in.readNBytes(len);
        if (bytes.length != len) throw new EOFException();
        return new String(bytes, StandardCharsets.UTF_8);
    }
}

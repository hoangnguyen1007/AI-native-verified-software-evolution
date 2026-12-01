package com.evolution.backend.analysis;

import com.evolution.analysis.acquisition.streaming.InventoryEntry;
import com.evolution.analysis.acquisition.streaming.LogicalPath;
import com.evolution.analysis.contract.serialization.CanonicalJson;
import com.evolution.analysis.filesystem.SqliteInventoryStore;
import com.evolution.analysis.filesystem.StreamingContentStore;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.backend.auth.AuthenticatedUser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable per-user repository connection catalog backed by SQLite WAL storage.
 * Credentials and tokens stay in the configured broker, never in this catalog.
 */
final class ConnectionCatalog implements AutoCloseable {

    static final String SCHEMA_V3 = "repository-connection:e2-v3";
    private static final String LEGACY_SCHEMA_V2 = "repository-connection:m8.4-v2";

    record LegacySelection(String schema, String source, Optional<String> policy) {
        LegacySelection {
            if (!LEGACY_SCHEMA_V2.equals(schema)) {
                throw new IllegalArgumentException("Unknown connection schema");
            }
        }
    }

    record Selection(String schema, String setupId, String ownerUserId, String source, Optional<String> policy) {
        Selection {
            if (!SCHEMA_V3.equals(schema) && !LEGACY_SCHEMA_V2.equals(schema)) {
                throw new IllegalArgumentException("Unknown connection schema");
            }
            Objects.requireNonNull(setupId, "setupId");
            Objects.requireNonNull(source, "source");
            policy = policy == null ? Optional.empty() : policy;
            ownerUserId = normalizeOwner(ownerUserId);
        }

        Selection(String schema, String source, Optional<String> policy) {
            this(schema, "", AuthenticatedUser.LOCAL_USER_ID, source, policy);
        }
    }

    private final Path root;
    private final int maxSetupsPerUser;
    private final Connection connection;

    ConnectionCatalog(Path root) throws IOException {
        this(root, AnalysisJobs.maxSetupsPerUserFromEnvironment());
    }

    ConnectionCatalog(Path root, int maxSetupsPerUser) throws IOException {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.maxSetupsPerUser = Math.max(1, maxSetupsPerUser);
        Files.createDirectories(this.root);
        Path dbFile = this.root.resolve("connections.db");
        try {
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
            initSchema();
            migrateLegacyCatalogIfNeeded();
        } catch (SQLException err) {
            throw new IOException("CONNECTION_CATALOG_UNAVAILABLE", err);
        }
    }

    void save(String id, String source, Optional<String> policy) throws IOException {
        save(id, AuthenticatedUser.LOCAL_USER_ID, source, policy);
    }

    synchronized void save(String id, String ownerUserId, String source, Optional<String> policy) throws IOException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(source, "source");
        String owner = normalizeOwner(ownerUserId);
        String policyText = policy == null ? null : policy.orElse(null);
        long now = System.currentTimeMillis();
        boolean startedTx = false;
        try {
            execute("BEGIN IMMEDIATE");
            startedTx = true;
            try (PreparedStatement countPs = connection.prepareStatement(
                    "SELECT COUNT(*) FROM repository_connections WHERE owner_user_id = ? AND setup_id != ?")) {
                countPs.setString(1, owner);
                countPs.setString(2, id);
                try (ResultSet rs = countPs.executeQuery()) {
                    int existingCount = rs.next() ? rs.getInt(1) : 0;
                    if (existingCount >= maxSetupsPerUser) {
                        execute("ROLLBACK");
                        startedTx = false;
                        throw new IOException("CONNECTION_ALLOCATION_REQUIRED");
                    }
                }
            }
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO repository_connections (setup_id, owner_user_id, source, policy_text, created_at_ms) "
                            + "VALUES (?, ?, ?, ?, ?) "
                            + "ON CONFLICT(setup_id) DO UPDATE SET "
                            + "owner_user_id = excluded.owner_user_id, "
                            + "source = excluded.source, "
                            + "policy_text = excluded.policy_text")) {
                upsert.setString(1, id);
                upsert.setString(2, owner);
                upsert.setString(3, source);
                if (policyText == null) {
                    upsert.setNull(4, java.sql.Types.VARCHAR);
                } else {
                    upsert.setString(4, policyText);
                }
                upsert.setLong(5, now);
                upsert.executeUpdate();
            }
            execute("COMMIT");
            startedTx = false;
        } catch (SQLException err) {
            if (startedTx) {
                rollbackQuietly();
            }
            throw new IOException("CONNECTION_CATALOG_WRITE_FAILED", err);
        }
    }

    synchronized void delete(String id) throws IOException {
        Objects.requireNonNull(id, "id");
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM repository_connections WHERE setup_id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException err) {
            throw new IOException("CONNECTION_CATALOG_DELETE_FAILED", err);
        }
    }

    synchronized List<Selection> load() throws IOException {
        var result = new ArrayList<Selection>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT setup_id, owner_user_id, source, policy_text FROM repository_connections "
                        + "ORDER BY created_at_ms ASC, setup_id ASC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String setupId = rs.getString("setup_id");
                String ownerUserId = normalizeOwner(rs.getString("owner_user_id"));
                String source = rs.getString("source");
                String policyText = rs.getString("policy_text");
                result.add(new Selection(SCHEMA_V3, setupId, ownerUserId, source,
                        Optional.ofNullable(policyText)));
            }
            return List.copyOf(result);
        } catch (SQLException err) {
            throw new IOException("CONNECTION_CATALOG_READ_FAILED", err);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            connection.close();
        } catch (SQLException err) {
            throw new IOException("CONNECTION_CATALOG_CLOSE_FAILED", err);
        }
    }

    private void initSchema() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("PRAGMA synchronous=NORMAL");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS repository_connections (
                        setup_id TEXT PRIMARY KEY,
                        owner_user_id TEXT NOT NULL,
                        source TEXT NOT NULL,
                        policy_text TEXT,
                        created_at_ms INTEGER NOT NULL
                    )
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_repo_conn_owner ON repository_connections(owner_user_id)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS connection_catalog_meta (
                        meta_key TEXT PRIMARY KEY,
                        meta_value TEXT NOT NULL
                    )
                    """);
        }
    }

    private void migrateLegacyCatalogIfNeeded() throws IOException, SQLException {
        if (isMetaSet("legacy_migrated")) {
            return;
        }
        Path legacyMetadata = root.resolve("metadata");
        Path legacyContent = root.resolve("content");
        if (!Files.isDirectory(legacyMetadata, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(legacyContent, LinkOption.NOFOLLOW_LINKS)) {
            setMeta("legacy_migrated", "1");
            return;
        }
        var content = new StreamingContentStore(legacyContent);
        try (var index = new SqliteInventoryStore(legacyMetadata, content)) {
            Optional<String> cursor = Optional.empty();
            long now = System.currentTimeMillis();
            boolean startedTx = false;
            try {
                execute("BEGIN IMMEDIATE");
                startedTx = true;
                while (true) {
                    var page = index.page("connections", 64, cursor);
                    for (InventoryEntry entry : page.entries()) {
                        if (entry.content().isEmpty()) {
                            continue;
                        }
                        var handle = entry.content().orElseThrow();
                        if (handle.size() > 1_048_576 || !content.verify(handle)) {
                            continue;
                        }
                        try (var input = content.open(handle)) {
                            var parsed = CanonicalRecordReader.read(
                                    GraphJson.read(new String(input.readAllBytes(), StandardCharsets.UTF_8),
                                            new GraphJson.Limits(1_048_576, 16, 100)),
                                    LegacySelection.class);
                            if (!CanonicalJson.sha256(parsed).equals(handle.digest())) {
                                continue;
                            }
                            String setupId = entry.path().utf8().orElseGet(() -> entry.path().key());
                            try (PreparedStatement insert = connection.prepareStatement(
                                    "INSERT OR IGNORE INTO repository_connections "
                                            + "(setup_id, owner_user_id, source, policy_text, created_at_ms) "
                                            + "VALUES (?, ?, ?, ?, ?)")) {
                                insert.setString(1, setupId);
                                insert.setString(2, AuthenticatedUser.LOCAL_USER_ID);
                                insert.setString(3, parsed.source());
                                if (parsed.policy().isPresent()) {
                                    insert.setString(4, parsed.policy().orElseThrow());
                                } else {
                                    insert.setNull(4, java.sql.Types.VARCHAR);
                                }
                                insert.setLong(5, now++);
                                insert.executeUpdate();
                            }
                        } catch (IllegalArgumentException | IllegalStateException ignored) {
                            // Ignore malformed legacy entry during migration
                        }
                    }
                    if (page.continuation().isEmpty()) {
                        break;
                    }
                    cursor = page.continuation();
                }
                execute("COMMIT");
                startedTx = false;
            } catch (SQLException | IOException err) {
                if (startedTx) {
                    rollbackQuietly();
                }
                throw err;
            }
        }
        setMeta("legacy_migrated", "1");
    }

    private boolean isMetaSet(String key) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT meta_value FROM connection_catalog_meta WHERE meta_key = ? LIMIT 1")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void setMeta(String key, String value) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR REPLACE INTO connection_catalog_meta (meta_key, meta_value) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute(sql);
        }
    }

    private void rollbackQuietly() {
        try {
            execute("ROLLBACK");
        } catch (SQLException ignored) {
        }
    }

    private static String normalizeOwner(String rawOwnerUserId) {
        if (rawOwnerUserId == null || rawOwnerUserId.isBlank()) {
            return AuthenticatedUser.LOCAL_USER_ID;
        }
        return rawOwnerUserId.strip();
    }
}

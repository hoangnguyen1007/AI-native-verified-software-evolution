package com.evolution.backend.query;

import com.evolution.analysis.contract.assessment.AssessmentStatus;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.graph.KnowledgeGraph;
import com.evolution.analysis.query.ArchitectureQuery.Direction;
import com.evolution.analysis.query.ArchitectureQuery.EntityView;
import com.evolution.analysis.query.ArchitectureQuery.Limits;
import com.evolution.analysis.query.ArchitectureQuery.Page;
import com.evolution.analysis.query.ArchitectureQuery.Population;
import com.evolution.analysis.query.ArchitectureQuery.Projection;
import com.evolution.analysis.query.ArchitectureQuery.Request;
import com.evolution.analysis.query.ArchitectureQuery.Scope;
import com.evolution.analysis.query.ArchitectureQuery.Summary;
import com.evolution.analysis.query.ArchitectureQueryService;
import com.evolution.backend.github.SarifExporter;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Renders a current-project overview from the evidence packet, without model inference. */
final class ArchitectureChatOverview {
    private static final Pattern VI = Pattern.compile(
            "(?:(?:(?:ban (?:co the )?)?(?:cho (?:toi|minh) biet|tom tat|mo ta|giai thich|noi ve|cap nhat) )?"
            + "(?:context|ngu canh|boi canh|tong quan|hien trang|tinh trang|trang thai)(?: hien tai)?"
            + " (?:ve |cua )?(?:(?:du an|repo|repository|he thong)(?: nay)?)(?: hien tai)?"
            + "|(?:tom tat|mo ta|gioi thieu) (?:du an|he thong|repo)(?: nay)?(?: hien tai)?"
            + "|(?:du an|he thong|repo) nay (?:hien tai )?(?:the nao|dang o dau|co nhung gi))(?: (?:nhe|duoc khong|voi))?");
    private static final Pattern EN = Pattern.compile(
            "(?:(?:please )?(?:what is |what's |tell me (?:about )?|summarize |describe |show me |give me )?"
            + "(?:an? |the )?(?:current )?(?:(?:project|repository|system) (?:context|status|overview)"
            + "|(?:context|status|overview) (?:of|for) (?:this|the) (?:project|repository|system))"
            + "|(?:please )?(?:summarize|describe|give me an overview of) (?:this|the) (?:project|repository|system))");

    static boolean matches(String question) {
        String normalized = normalize(question);
        return VI.matcher(normalized).matches() || EN.matcher(normalized).matches();
    }

    /**
     * Local overview rendering should only short-circuit when no consented LLM provider can answer
     * (or the caller explicitly requested evidenceOnly mode). When a consented LLM is configured,
     * allow the model to synthesize a richer grounded overview instead of forcing a canned template.
     */
    public static boolean shouldShortCircuitLocal(String question, boolean hasConsentedModel, boolean evidenceOnly) {
        return matches(question) && (!hasConsentedModel || evidenceOnly);
    }

    record Answer(String text, String title, List<String> citations) {}

    static Answer render(String question, ArchitectureChat.Context context) {
        boolean vi = VI.matcher(normalize(question)).matches();
        String title = vi ? "Bối cảnh hiện tại của dự án" : "Current project context";
        var text = new StringBuilder("## ").append(title);
        var citations = new ArrayList<String>();
        for (var row : context.evidence()) {
            var data = row.data();
            switch (row.label()) {
                case "Captured architecture summary", "Captured analysis context" -> {
                    String value = code(data.get("status"));
                    if (data.get("counts") instanceof List<?> counts && !counts.isEmpty() && counts.getFirst() instanceof Summary summary) {
                        long modules = summary.nodeCounts().getOrDefault("MODULE",0L);
                        long types = summary.nodeCounts().getOrDefault("TYPE",0L);
                        long edges = summary.edgeCounts().values().stream().mapToLong(Long::longValue).sum();
                        value += (vi ? " · %s module · %s kiểu · %s lượt quan hệ theo loại" : " · %s modules · %s types · %s edge-kind counts")
                                .formatted(modules,types,edges);
                    }
                    String label = data.containsKey("context") ? vi ? "Ngữ cảnh phân tích cùng snapshot" : "Analysis context in this snapshot"
                            : vi ? "Phạm vi graph đang mở" : "Selected graph scope";
                    line(text,label,value,row,citations);
                }
                case "Published analysis job" -> line(text,vi ? "Job phân tích" : "Published analysis job",
                        "`%s` · `%s` · %s %s · %s %s".formatted(data.get("mode"),data.get("completion"),
                                data.get("contexts"),vi ? "ngữ cảnh" : "contexts",data.get("totalGaps"),vi ? "gap toàn job" : "total job gaps"),row,citations);
                case "Repository readiness overview" -> {
                    var readiness = GraphJson.object(data.get("readiness"));
                    line(text,vi ? "Kiểm kê build" : "Build discovery",
                            "`%s` · %s %s · %s %s".formatted(readiness.get("profile"),readiness.get("rootCount"),vi ? "root ứng viên" : "candidate roots",
                                    readiness.get("moduleCount"),vi ? "module ứng viên" : "candidate modules"),row,citations);
                    var coverage = GraphJson.object(readiness.get("coverage"));
                    text.append(vi ? "\n- Mục cần xác minh trong kế hoạch: " : "\n- Pending readiness requirements: ").append(coverage.get("pending"));
                    text.append(vi ? " · mục đầu vào dependency: " : " · dependency input entries: ").append(coverage.get("dependencyInputs"));
                    text.append(vi ? " · module trong thư mục dependency đã cài: " : " · modules under installed dependency directories: ")
                            .append(readiness.get("installedDependencyModules"));
                    var modules = GraphJson.array(readiness.get("modules")).stream().map(GraphJson::object)
                            .map(ArchitectureChatOverview::module)
                            .distinct().limit(10).toList();
                    if (!modules.isEmpty()) {
                        text.append(vi ? "\n\n### Mẫu module phát hiện" : "\n\n### Discovered module sample");
                        modules.forEach(module -> text.append("\n- ").append(module));
                    }
                }
                case "Analysis capability gaps" -> {
                    var reasons = GraphJson.array(data.get("topReasons")).stream().map(GraphJson::object).limit(4)
                            .map(reason -> code(reason.get("reason")) + " (" + reason.get("count") + ")").toList();
                    if (!reasons.isEmpty()) line(text,vi ? "Lý do gap thường gặp" : "Most frequent gap reasons",
                            String.join(", ",reasons) + " · " + data.get("counted") + "/" + data.get("total")
                                    + (vi ? " bản ghi trong sổ gap của job" : " job-ledger records tallied"),row,citations);
                }
                case "Captured modules", "Captured types" -> {
                    var names = GraphJson.array(data.get(row.kind() == ArchitectureChat.Kind.STRUCTURE ? "modules" : "matches"))
                            .stream().map(GraphJson::object).limit(8).map(record -> code(record.get("name"))).toList();
                    if (!names.isEmpty()) line(text,row.kind() == ArchitectureChat.Kind.STRUCTURE
                                    ? vi ? "Mẫu module trong graph" : "Graph module sample"
                                    : vi ? "Mẫu kiểu trong graph" : "Graph type sample",String.join(", ",names),row,citations);
                }
                default -> { }
            }
        }
        if (context.evidence().stream().noneMatch(row -> row.label().equals("Repository readiness overview")))
            text.append(vi ? "\n\nẢnh chụp hiện tại chưa có bản kiểm kê build đi kèm câu trả lời."
                    : "\n\nBuild discovery metadata is unavailable for this answer.");
        if (context.limitations().contains("Only four analysis contexts from this snapshot are included."))
            text.append(vi ? "\n\nBản tổng quan hiển thị mẫu bốn ngữ cảnh phân tích." : "\n\nThe overview shows a sample of four analysis contexts.");
        if (context.evidence().getFirst().data().get("status") != AssessmentStatus.COMPLETE)
            text.append(vi ? "\n\nĐộ bao phủ của phạm vi graph đang mở còn giới hạn. Các quan hệ chưa xác lập vẫn chưa rõ."
                    : "\n\nCoverage of the selected graph scope is limited. Unresolved relationships remain unknown.");
        return new Answer(text.toString(),title,List.copyOf(citations));
    }

    private static final Pattern VI_ACCENTS = Pattern.compile("[ăđơưẠ-ỹ]",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern VI_TOKENS = Pattern.compile(
            "\\b(?:kien truc|he thong|du an|van de|rui ro|tai sao|the nao|cho toi|minh|phan tich|kiem tra|lo hong|phu thuoc|vong lap|cau hinh|vi pham|diem nong|thanh phan|tong quan|danh gia|nhung gi|co gi|sua|khac phuc|cong nghe|ngon ngu|chay|hoat dong|giai thich|cai thien|ban|khong|nao|giup|xem|tim|them)\\b");
    private static final Pattern SPRING_INTENT = Pattern.compile(
            "\\b(?:spring|bean|beans|truth|profile|profiles|conditional|autoconfig|proxy|transactional|async|actuator|cau hinh|annotation)\\b");
    private static final Pattern HOTSPOT_INTENT = Pattern.compile(
            "\\b(?:hotspot|hotspots|cycle|cycles|tangle|tangles|leiden|community|communities|boundary|boundaries|hub|hubs|coupling|bottleneck|fan.in|fan.out"
            + "|diem nong|vong lap|phan cum|nut that|lien ket cheo)\\b");
    private static final Pattern RISK_INTENT = Pattern.compile(
            "\\b(?:risk|risks|smell|health|audit|review|sarif|finding|findings|null|jspecify|misplaced"
            + "|rui ro|vi pham|lo hong|danh gia kien truc|van de kien truc)\\b");
    private static final Pattern PROJECT_INFO_INTENT = Pattern.compile(
            "\\b(?:what does (?:this|the) (?:project|repo|app|system) do|tech stack|stack|framework|frameworks|language|languages"
            + "|summarize|introduce|explain (?:this|the) (?:repo|project)|structure|architecture overview"
            + "|du an nay lam gi|repo nay|ung dung nay|he thong nay lam gi|cong nghe|ngon ngu|framework|tom tat|gioi thieu|cau truc|chay nhu the nao|hoat dong nhu the nao)\\b");
    private static final Pattern MODULE_INTENT = Pattern.compile(
            "\\b(?:module|modules|package|packages|file|files|hub|hubs|ppr|struct|structure|layer|component|components|dependency|dependencies|thanh phan|thu muc|phu thuoc|kien truc)\\b");
    private static final Pattern GAP_INTENT = Pattern.compile(
            "\\b(?:gap|gaps|partial|missing|unknown|unresolved|readiness|build|thieu|chua ro|tin cay|bao phu)\\b|^what was analyzed$");
    private static final Pattern CHANGE_INTENT = Pattern.compile(
            "\\b(?:refactor|redesign|decouple|repair|patch|restructure|fix|improve|trade.offs|sua|tai cau truc|tach|cai thien|khac phuc)\\b");
    private static final Set<String> SEARCH_STOPWORDS = Set.copyOf(List.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "code", "codebase", "do", "does", "explain",
            "find", "for", "from", "have", "help", "how", "i", "in", "info", "is", "it", "its", "know", "like", "list",
            "look", "me", "more", "my", "of", "on", "or", "part", "project", "repo", "repository", "see", "show",
            "some", "tell", "that", "the", "their", "them", "there", "these", "they", "this", "to", "use", "used",
            "uses", "using", "what", "where", "which", "who", "why", "with", "work", "works", "would", "you", "your",
            "answer", "bot", "chat", "claude", "codex", "english", "gemini", "gpt", "language", "llm", "model",
            "no", "ok", "oke", "please", "prompt", "reply", "speak", "system", "thanks", "vietnamese", "yes",
            "anh", "ban", "biet", "binh", "cai", "chi", "chiu", "cho", "chua", "chut", "chuyen", "co", "coi", "con",
            "cua", "da", "dang", "dau", "dc", "de", "di", "duoc", "du", "em", "gi", "giong", "giup", "hay", "he",
            "het", "hien", "hieu", "hoi", "hoat", "kh", "kho", "khong", "kia", "ko", "la", "lam", "len", "loi",
            "luc", "luon", "may", "minh", "muon", "nao", "nay", "nguoi", "nha", "nhe", "nhieu", "nhu", "nhung",
            "noi", "nua", "o", "phan", "qua", "ra", "roi", "sao", "tai", "tao", "the", "them", "thong", "thu",
            "thuc", "thuong", "tieng", "tim", "toi", "tong", "tra", "trong", "tu", "va", "ve", "viet", "voi",
            "vua", "xem", "xu", "ly", "dung", "cach"));
    private static final Set<String> SHORT_TECH_KEYWORDS = Set.of(
            "api", "app", "css", "dao", "dto", "jpa", "jwt", "mvc", "orm", "sql", "ui", "url", "web", "xml", "yml");
    private static final List<String> EXTERNAL_TYPE_PREFIXES = List.of(
            "java.", "javax.", "jakarta.", "org.springframework.", "org.hibernate.", "com.fasterxml.",
            "org.apache.", "org.slf4j.", "org.junit.", "io.swagger.", "lombok.", "reactor.", "io.netty.");
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Map<String, List<String>> CONCEPT_EXPANSIONS = Map.ofEntries(
            Map.entry("auth", List.of("auth", "login", "security", "jwt", "token", "oauth")),
            Map.entry("authentication", List.of("auth", "login", "security", "jwt", "token")),
            Map.entry("login", List.of("login", "auth", "security", "session")),
            Map.entry("dang", List.of("login", "auth")),
            Map.entry("nhap", List.of("login", "auth")),
            Map.entry("xac", List.of("auth", "security")),
            Map.entry("bao", List.of("security", "auth")),
            Map.entry("mat", List.of("security", "auth", "password")),
            Map.entry("quyen", List.of("role", "permission", "security", "auth")),
            Map.entry("endpoint", List.of("controller", "rest", "api", "route", "mapping")),
            Map.entry("api", List.of("controller", "rest", "api", "endpoint")),
            Map.entry("route", List.of("controller", "route", "mapping", "router")),
            Map.entry("routes", List.of("controller", "route", "mapping", "router")),
            Map.entry("database", List.of("repository", "entity", "dao", "jpa", "sql", "db")),
            Map.entry("db", List.of("repository", "entity", "dao", "jpa", "sql")),
            Map.entry("du", List.of("entity", "model", "dto", "repository")),
            Map.entry("cau", List.of("config", "properties", "yml")),
            Map.entry("giao", List.of("view", "template", "ui", "frontend", "web")),
            Map.entry("kiem", List.of("test", "spec")),
            Map.entry("tests", List.of("test", "spec")),
            Map.entry("test", List.of("test", "spec")));

    static boolean isVietnamese(String question) {
        return VI_ACCENTS.matcher(question).find() || VI_TOKENS.matcher(normalize(question)).find();
    }

    static boolean requestsChange(String question) {
        return CHANGE_INTENT.matcher(normalize(question)).find();
    }

    static boolean needsStructuralInsights(String question, ArchitectureChat.Mode mode) {
        String norm = normalize(question);
        return HOTSPOT_INTENT.matcher(norm).find() || RISK_INTENT.matcher(norm).find();
    }

    /**
     * Synthesizes a direct, deterministic natural-language architectural answer grounded strictly in
     * captured graph evidence, Spring truth regions, and SARIF findings when no external LLM is used.
     */
    static Answer synthesize(
            String question,
            String retrievalQuestion,
            ArchitectureChat.Mode mode,
            ArchitectureChat.Context context,
            ArchitectureQueryService queries,
            KnowledgeGraph.Context partition) {
        String norm = normalize(question);
        String retrievalNorm = normalize(retrievalQuestion);
        boolean vi = isVietnamese(question);
        boolean asksSpring = SPRING_INTENT.matcher(norm).find();
        boolean asksHotspots = HOTSPOT_INTENT.matcher(norm).find();
        boolean asksRisk = asksHotspots || RISK_INTENT.matcher(norm).find();
        boolean asksProjectInfo = PROJECT_INFO_INTENT.matcher(norm).find();
        boolean asksModules = MODULE_INTENT.matcher(norm).find();
        boolean asksGaps = GAP_INTENT.matcher(norm).find();
        boolean asksChange = CHANGE_INTENT.matcher(norm).find();

        // Collect structured facts deterministically from context.evidence()
        String rootStatus = "UNKNOWN";
        long totalGaps = 0;
        var moduleNames = new LinkedHashSet<String>();
        var typeNames = new LinkedHashSet<String>();
        var mentions = new ArrayList<ArchitectureChat.Evidence>();
        var focuses = new ArrayList<ArchitectureChat.Evidence>();
        ArchitectureChat.Evidence insightsRow = null;
        ArchitectureChat.Evidence hubsRow = null;
        ArchitectureChat.Evidence jobRow = null;
        ArchitectureChat.Evidence gapsRow = null;
        ArchitectureChat.Evidence readinessRow = null;
        ArchitectureChat.Evidence findingRow = null;
        ArchitectureChat.Evidence advisoryRow = null;

        for (var row : context.evidence()) {
            var data = row.data();
            switch (row.label()) {
                case "Captured architecture summary" -> {
                    rootStatus = str(data, "status", "UNKNOWN");
                    totalGaps = numberLong(data.get("gapCount"));
                }
                case "Captured analysis context" -> {
                    totalGaps += numberLong(data.get("gapCount"));
                    addSymbolNames(data.get("modules"), moduleNames, 12);
                }
                case "Captured modules" -> addSymbolNames(data.get("modules"), moduleNames, 12);
                case "Captured types" -> addSymbolNames(data.get("matches"), typeNames, 12);
                case "Structural hotspots, cycles & Leiden communities" -> insightsRow = row;
                case "Top PPR repository hubs" -> hubsRow = row;
                case "Published analysis job" -> jobRow = row;
                case "Analysis capability gaps" -> gapsRow = row;
                case "Repository readiness overview" -> readinessRow = row;
                default -> {
                    if (row.kind() == ArchitectureChat.Kind.FINDING) {
                        findingRow = row;
                    } else if (row.label().startsWith("Ego-graph of mentioned symbol ")) {
                        mentions.add(row);
                    } else if (row.label().startsWith("Outgoing dependencies of ")) {
                        focuses.add(row);
                    } else if (row.label().startsWith("Advisory non-code links")) {
                        advisoryRow = row;
                    }
                }
            }
        }

        var text = new StringBuilder();
        var citations = new ArrayList<String>();
        String title = vi ? "Trợ lý codebase" : "Codebase assistant";

        if (!mentions.isEmpty()) {
            var sym = safeObject(mentions.getFirst().data().get("symbol"));
            title = (vi ? "Chi tiết thành phần: " : "Component breakdown: ") + str(sym, "name", mentions.getFirst().identity());
        } else if (findingRow != null) {
            title = (vi ? "Chẩn đoán vi phạm: " : "Finding diagnosis: ") + findingRow.label();
        } else if (asksSpring && !asksRisk) {
            title = vi ? "Cấu hình Spring & bean" : "Spring configuration & beans";
        } else if (asksHotspots || asksRisk) {
            title = vi ? "Điểm nóng & đánh giá rủi ro" : "Hotspots & architecture risks";
        } else if (asksGaps && !asksModules && !asksProjectInfo) {
            title = vi ? "Độ bao phủ & khoảng trống phân tích" : "Analysis coverage & capability gaps";
        } else if (asksProjectInfo) {
            title = vi ? "Tổng quan dự án & công nghệ" : "Project & stack overview";
        }

        // 1. Direct answer on attached finding (REPAIR / FINDING flow)
        if (findingRow != null) {
            citations.add(findingRow.id());
            var fd = findingRow.data();
            text.append(vi ? "### Vi phạm đang xem xét\n" : "### Attached finding\n");
            text.append(vi ? "- **Quy tắc:** " : "- **Rule:** ").append(code(findingRow.label()))
                    .append(" · `").append(str(fd, "classification", "UNKNOWN")).append("`")
                    .append(" · ").append(vi ? "Trạng thái " : "Status ").append("`").append(str(fd, "status", "UNKNOWN")).append("`");
            if (fd.get("region") != null) {
                text.append(" · ").append(vi ? "Vùng chân lý " : "Truth region ").append("`").append(fd.get("region")).append("`");
            }
            text.append("\n");
            if (fd.get("path") instanceof List<?> path && !path.isEmpty()) {
                var hops = path.stream().limit(6).map(ArchitectureChatOverview::code).toList();
                text.append(vi ? "- **Đường dẫn liên quan:** " : "- **Related path:** ")
                        .append(String.join(" -> ", hops)).append("\n");
            }
        }

        // 2. Mentioned symbol / focused symbol ego-graph
        if (!mentions.isEmpty() || !focuses.isEmpty()) {
            if (!text.isEmpty()) text.append("\n");
            text.append(vi ? "### Thành phần liên quan\n" : "### Referenced component(s)\n");
            for (var m : mentions) {
                citations.add(m.id());
                var data = m.data();
                var sym = safeObject(data.get("symbol"));
                String name = str(sym, "name", m.identity());
                String kind = str(sym, "kind", "ENTITY");
                var outEdges = safeArray(data.get("outgoingEdges"));
                var inEdges = safeArray(data.get("incomingEdges"));
                text.append("- **").append(code(name)).append("** (`").append(kind).append("`)");
                if (inEdges.isEmpty() && outEdges.isEmpty()) {
                    text.append(vi ? ": chưa ghi nhận cạnh phụ thuộc trực tiếp trong mẫu.\n"
                            : ": no direct dependency edges recorded in this sample.\n");
                } else {
                    text.append(": ")
                            .append(inEdges.size()).append(vi ? " nơi gọi vào, " : " incoming, ")
                            .append(outEdges.size()).append(vi ? " phụ thuộc đi ra.\n" : " outgoing.\n");
                }
                if (!outEdges.isEmpty()) {
                    var targets = outEdges.stream().map(ArchitectureChatOverview::safeObject).limit(6)
                            .map(e -> code(str(e, "label", str(e, "target", "?")))).toList();
                    text.append(vi ? "  - **Phụ thuộc ra:** " : "  - **Depends on:** ")
                            .append(String.join(", ", targets)).append("\n");
                }
                if (!inEdges.isEmpty()) {
                    var sources = inEdges.stream().map(ArchitectureChatOverview::safeObject).limit(6)
                            .map(e -> code(str(e, "sourceLabel", str(e, "source", "?")))).toList();
                    text.append(vi ? "  - **Được dùng bởi:** " : "  - **Used by:** ")
                            .append(String.join(", ", sources)).append("\n");
                }
            }
            for (var f : focuses) {
                citations.add(f.id());
                var data = f.data();
                var outEdges = safeArray(data.get("edges"));
                var inEdges = safeArray(data.get("incomingEdges"));
                text.append("- **").append(f.label()).append("**: ")
                        .append(outEdges.size()).append(vi ? " phụ thuộc đi ra" : " outgoing")
                        .append(", ").append(inEdges.size()).append(vi ? " phụ thuộc đi vào.\n" : " incoming.\n");
            }
        }

        var explicitTargets = ArchitectureChat.extractMentionCandidates(retrievalQuestion);
        boolean focused = !explicitTargets.isEmpty() || !focuses.isEmpty() || findingRow != null;
        if (!explicitTargets.isEmpty() && mentions.isEmpty() && focuses.isEmpty() && findingRow == null) {
            text.append(vi ? "Trong phạm vi đang mở chưa thấy thành phần nào khớp rõ với "
                    : "Nothing in the current scope matched ");
            text.append(String.join(", ", explicitTargets.stream().limit(3).map(ArchitectureChatOverview::code).toList()))
                    .append(vi ? ". Bạn thử ghi thêm package hoặc tên tệp đầy đủ hơn nhé.\n"
                            : ". Try a qualified name or file path if it lives in another module.\n");
        }

        CapturedFileIndex fileIndex = null;
        try {
            fileIndex = queries.graph() != null ? CapturedFileIndex.forGraph(queries.graph()) : null;
        } catch (RuntimeException ignored) {
            fileIndex = null;
        }

        // 3. Project overview / tech stack / structure when asked naturally
        if (!focused && (asksProjectInfo || asksModules)) {
            appendProjectOverviewSection(text, fileIndex, moduleNames, typeNames, readinessRow, asksGaps, vi);
            if (readinessRow != null && asksGaps) citations.add(readinessRow.id());
        }

        // 4. Keyword / topic lookup across graph entities and captured files
        if (!focused) {
            var keywords = extractSearchKeywords(retrievalNorm);
            if (!keywords.isEmpty()) {
                appendTopicMatchesSection(text, queries, partition, fileIndex, keywords, retrievalNorm, vi);
            }
        }

        // 5. Structural insights ONLY when explicitly asked about hotspots, cycles, or risks
        if (insightsRow != null && !focused && (asksHotspots || asksRisk)) {
            var ins = insightsRow.data();
            var tangles = safeArray(ins.get("tangles"));
            var hotspots = safeArray(ins.get("hotspots"));
            var communities = safeArray(ins.get("communities"));
            var misplaced = safeArray(ins.get("misplacedTypes"));
            boolean hasNotableFindings = !hotspots.isEmpty() || !tangles.isEmpty();
            if (asksHotspots ? (hasNotableFindings || !communities.isEmpty()) : hasNotableFindings) {
                citations.add(insightsRow.id());
                text.append(vi ? "\n### Điểm nóng, vòng lặp & phân cụm kiến trúc\n" : "\n### Hotspots, cycles & communities\n");
                if (asksHotspots && !communities.isEmpty()) {
                    double mod = ins.get("communityModularity") instanceof Number n ? n.doubleValue() : 0.0;
                    text.append(vi
                            ? "- Phát hiện **%d cụm kiến trúc (Leiden)** (modularity `%.2f`)".formatted(communities.size(), mod)
                            : "- Detected **%d Leiden communities** (modularity `%.2f`)".formatted(communities.size(), mod));
                    if (!tangles.isEmpty()) {
                        text.append(vi
                                ? " và **%d vòng phụ thuộc (cycle/tangle)** cần chú ý.\n".formatted(tangles.size())
                                : " and **%d dependency tangle(s)/cycle(s)**.\n".formatted(tangles.size()));
                    } else {
                        text.append(vi ? ", không có vòng phụ thuộc nghiêm trọng.\n" : ", with no structural cycles detected.\n");
                    }
                }
                int hotspotLimit = asksHotspots ? 4 : 3;
                for (var hObj : hotspots.stream().limit(hotspotLimit).toList()) {
                    var h = safeObject(hObj);
                    String lbl = str(h, "label", "?");
                    String arch = str(h, "archetype", "HUB");
                    long dep = numberLong(h.get("transitiveDependents"));
                    boolean inCycle = Boolean.TRUE.equals(h.get("inCycle"));
                    text.append(vi
                            ? "- %s (`%s`) — %d thành phần phụ thuộc bắc cầu%s.\n".formatted(
                                    code(lbl), arch, dep, inCycle ? " · nằm trong vòng lặp" : "")
                            : "- %s (`%s`) — %d transitive dependents%s.\n".formatted(
                                    code(lbl), arch, dep, inCycle ? " · in cycle" : ""));
                }
                for (var tObj : tangles.stream().limit(asksHotspots ? 3 : 2).toList()) {
                    var t = safeObject(tObj);
                    var members = safeArray(t.get("members")).stream().limit(5).map(ArchitectureChatOverview::code).toList();
                    text.append(vi
                            ? "- **Vòng lặp (`%s`)**: %s".formatted(str(t, "severity", "MEDIUM"), String.join(" <-> ", members))
                            : "- **Cycle (`%s`)**: %s".formatted(str(t, "severity", "MEDIUM"), String.join(" <-> ", members)));
                    var breaks = safeArray(t.get("breakCandidates"));
                    if (!breaks.isEmpty()) {
                        var bc = safeObject(breaks.getFirst());
                        text.append(vi
                                ? " — có thể tách cạnh %s -> %s (%s).".formatted(
                                        code(bc.get("source")), code(bc.get("target")), str(bc, "strategy", "refactor"))
                                : " — suggested break: %s -> %s (%s).".formatted(
                                        code(bc.get("source")), code(bc.get("target")), str(bc, "strategy", "refactor")));
                    }
                    text.append("\n");
                }
                if (!misplaced.isEmpty() && asksHotspots) {
                    var m = safeObject(misplaced.getFirst());
                    text.append(vi
                            ? "- **Kiểu lệch package:** %s (package `%s` nhưng gắn chặt với cụm `%s`).\n".formatted(
                                    code(m.get("label")), str(m, "declaredPackage", "?"), str(m, "communityLabel", "?"))
                            : "- **Boundary drift:** %s (declared in `%s` but coupled to community `%s`).\n".formatted(
                                    code(m.get("label")), str(m, "declaredPackage", "?"), str(m, "communityLabel", "?")));
                }
            }
        }

        // 6. Spring Truth Regions & SARIF/JSpecify/Proxy findings from the KnowledgeGraph
        if (asksSpring || (asksRisk && !focused)) {
            String targetCtx = !partition.identity().equals(partition.snapshot().value())
                    ? partition.identity()
                    : null;
            appendSpringAndSarifSection(text, queries.graph(), targetCtx, vi, asksSpring, asksRisk && targetCtx == null);
        }

        // 7. Top PPR repository hubs (only when explicitly exploring modules/hubs/files)
        if (hubsRow != null && asksModules && !focused && !asksProjectInfo) {
            var hubs = safeArray(hubsRow.data().get("hubs"));
            if (!hubs.isEmpty()) {
                citations.add(hubsRow.id());
                text.append(vi ? "\n### Các tệp trung tâm (RepoMap)\n" : "\n### Key repository files (RepoMap)\n");
                for (var hObj : hubs.stream().limit(5).toList()) {
                    var h = safeObject(hObj);
                    text.append("- ").append(code(str(h, "path", "?")))
                            .append(" (`").append(str(h, "language", "unknown")).append("`, in=")
                            .append(numberLong(h.get("inDegree"))).append(", out=")
                            .append(numberLong(h.get("outDegree"))).append(")\n");
                }
            }
        }

        // 8. Advisory non-code links only if relevant and non-zero
        if (advisoryRow != null && !focused && (asksModules || asksRisk)) {
            long linkCount = numberLong(advisoryRow.data().get("totalLinks"));
            if (linkCount > 0) {
                citations.add(advisoryRow.id());
                text.append(vi
                        ? "\n- Có %d liên kết phi mã nguồn (SQL/tài liệu/IaC) mang tính tham khảo (`ADVISORY_UNVERIFIED`).\n".formatted(linkCount)
                        : "\n- %d heuristic non-code link(s) (SQL/docs/IaC) recorded (`ADVISORY_UNVERIFIED`).\n".formatted(linkCount));
            }
        }

        // 9. Job & Gap transparency ONLY when user specifically asks about coverage/gaps/readiness
        if (asksGaps) {
            text.append(vi ? "\n### Độ bao phủ & khoảng trống dữ liệu\n" : "\n### Coverage & capability gaps\n");
            if (gapsRow != null) {
                citations.add(gapsRow.id());
                var reasons = safeArray(gapsRow.data().get("topReasons")).stream().map(ArchitectureChatOverview::safeObject).limit(3)
                        .map(r -> code(r.get("reason")) + " (" + r.get("count") + ")").toList();
                long tallied = numberLong(gapsRow.data().get("total"));
                text.append(vi
                        ? "- Trạng thái `%s` với **%d gap** đã ghi nhận%s.\n".formatted(
                                rootStatus, tallied, reasons.isEmpty() ? "" : ": " + String.join(", ", reasons))
                        : "- Snapshot status is `%s` with **%d recorded gap(s)**%s.\n".formatted(
                                rootStatus, tallied, reasons.isEmpty() ? "" : ": " + String.join(", ", reasons)));
            } else if (totalGaps > 0 || !"COMPLETE".equals(rootStatus)) {
                text.append(vi
                        ? "- Trạng thái hiện tại là `%s` (%d gap trên các ngữ cảnh đã quét); một số quan hệ có thể chưa giải quyết hết.\n".formatted(rootStatus, totalGaps)
                        : "- Current status is `%s` (%d gap(s) across scanned contexts); unresolved edges may remain.\n".formatted(rootStatus, totalGaps));
            } else {
                text.append(vi ? "- Không có khoảng trống phân tích nào được ghi nhận ở phạm vi hiện tại.\n"
                        : "- No capability gaps were recorded in the selected scope.\n");
            }
            if (jobRow != null) {
                citations.add(jobRow.id());
                var jd = jobRow.data();
                text.append(vi ? "- Job phân tích gần nhất: mode `" : "- Published job: mode `")
                        .append(str(jd, "mode", "UNKNOWN")).append("`, completion `")
                        .append(str(jd, "completion", "UNKNOWN")).append("`.\n");
            }
        }

        // 10. Natural, flexible conversational fallback when nothing matched specifically
        if (text.isEmpty()) {
            appendFlexibleFallback(text, fileIndex, moduleNames, typeNames, asksChange, vi);
        }
        return new Answer(text.toString().strip(), title, List.copyOf(citations));
    }

    private static void appendProjectOverviewSection(
            StringBuilder text,
            CapturedFileIndex fileIndex,
            LinkedHashSet<String> moduleNames,
            LinkedHashSet<String> typeNames,
            ArchitectureChat.Evidence readinessRow,
            boolean asksGaps,
            boolean vi) {
        if (fileIndex != null) {
            var page = fileIndex.list("", "", 0, 200);
            if (page.totalFiles() > 0) {
                var langs = new ArrayList<String>();
                page.languages().entrySet().stream()
                        .filter(e -> !"unknown".equalsIgnoreCase(e.getKey()))
                        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                        .limit(5)
                        .forEach(e -> langs.add(e.getKey() + " (" + e.getValue() + ")"));
                text.append(vi
                        ? "- Codebase hiện có **%d tệp**".formatted(page.totalFiles())
                        : "- The codebase has **%d captured files**".formatted(page.totalFiles()));
                if (!langs.isEmpty()) {
                    text.append(vi ? ", chủ yếu gồm: " : ", primarily: ").append(String.join(", ", langs));
                }
                text.append(".\n");

                var buildMarkers = page.files().stream()
                        .map(CapturedFileIndex.Entry::path)
                        .filter(p -> p.equals("pom.xml") || p.endsWith("/pom.xml")
                                || p.equals("build.gradle") || p.endsWith("/build.gradle")
                                || p.equals("build.gradle.kts") || p.endsWith("/build.gradle.kts")
                                || p.equals("package.json") || p.endsWith("/package.json")
                                || p.equals("Dockerfile") || p.endsWith("/Dockerfile"))
                        .limit(5)
                        .map(ArchitectureChatOverview::code)
                        .toList();
                if (!buildMarkers.isEmpty()) {
                    text.append(vi ? "- **Cấu hình build / triển khai:** " : "- **Build / setup files:** ")
                            .append(String.join(", ", buildMarkers)).append("\n");
                }

                var topDirs = new LinkedHashSet<String>();
                for (var f : page.files()) {
                    String p = f.path();
                    int slash = p.indexOf('/');
                    if (slash > 0) topDirs.add(p.substring(0, slash) + "/");
                    if (topDirs.size() >= 6) break;
                }
                if (!topDirs.isEmpty()) {
                    text.append(vi ? "- **Thư mục chính:** " : "- **Top-level folders:** ")
                            .append(String.join(", ", topDirs.stream().map(ArchitectureChatOverview::code).toList())).append("\n");
                }
            }
        }
        if (readinessRow != null && asksGaps) {
            var readiness = safeObject(readinessRow.data().get("readiness"));
            var modules = safeArray(readiness.get("modules"));
            text.append(vi ? "- **Build profile:** `" : "- **Build profile:** `")
                    .append(str(readiness, "profile", "unknown")).append("` · ")
                    .append(numberLong(readiness.get("rootCount"))).append(" roots · ")
                    .append(readiness.get("moduleCount") instanceof Number n ? n.longValue() : modules.size())
                    .append(" modules.\n");
        }
        if (!moduleNames.isEmpty()) {
            text.append(vi ? "- **Module:** " : "- **Modules:** ")
                    .append(String.join(", ", moduleNames.stream().limit(8).map(ArchitectureChatOverview::code).toList())).append("\n");
        }
        if (!typeNames.isEmpty()) {
            text.append(vi ? "- **Một số lớp/kiểu tiêu biểu:** " : "- **Representative classes/types:** ")
                    .append(String.join(", ", typeNames.stream().limit(8).map(ArchitectureChatOverview::code).toList())).append("\n");
        }
    }

    private static List<String> extractSearchKeywords(String norm) {
        if (norm == null || norm.isBlank()) return List.of();
        var out = new LinkedHashSet<String>();
        for (String raw : norm.split("[^a-z0-9_.-]+")) {
            if (raw.length() < 2) continue;
            var mapped = CONCEPT_EXPANSIONS.get(raw);
            if (mapped != null) {
                for (String m : mapped) {
                    if (out.size() < 8) out.add(m);
                }
                continue;
            }
            if (SEARCH_STOPWORDS.contains(raw)) continue;
            if (raw.length() < 4 && !SHORT_TECH_KEYWORDS.contains(raw)) continue;
            if (out.size() < 8) out.add(raw);
        }
        return List.copyOf(out);
    }

    private static void appendTopicMatchesSection(
            StringBuilder text,
            ArchitectureQueryService queries,
            KnowledgeGraph.Context partition,
            CapturedFileIndex fileIndex,
            List<String> keywords,
            String questionNorm,
            boolean vi) {
        if (queries == null || queries.graph() == null || keywords.isEmpty()) return;
        boolean allowExternal = allowsExternalPackages(questionNorm);
        var contexts = new ArrayList<String>();
        if (partition != null && !partition.identity().equals(partition.snapshot().value())) {
            contexts.add(partition.identity());
        } else if (partition != null) {
            queries.graph().contexts().stream()
                    .filter(c -> c.snapshot().equals(partition.snapshot()) && c.analysis().isPresent())
                    .limit(6)
                    .map(KnowledgeGraph.Context::identity)
                    .forEach(contexts::add);
            if (contexts.isEmpty()) contexts.add(partition.identity());
        }

        var matchedSymbols = new LinkedHashMap<String, EntityView>();
        var baseLimits = Limits.defaults();
        for (String ctx : contexts) {
            for (String kw : keywords) {
                if (matchedSymbols.size() >= 10) break;
                try {
                    var req = new Request(queries.graph().identity(), ctx, Scope.ENTITY, Projection.BOUNDED_UNION,
                            Direction.OUTGOING, Set.of("graph.depends-on"), Population.all(), false,
                            Optional.empty(), baseLimits);
                    var found = queries.entities(req, kw, new Page(16, Optional.empty()));
                    for (var item : found.items()) {
                        String label = entityLabel(item);
                        if (!allowExternal && isExternalTypeLabel(label)) continue;
                        if (!matchesTokenBoundary(label, List.of(kw))) continue;
                        matchedSymbols.putIfAbsent(item.identity(), item);
                        if (matchedSymbols.size() >= 10) break;
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort topic search must never fail chat synthesis.
                }
            }
        }

        var matchedFiles = new LinkedHashSet<String>();
        if (fileIndex != null) {
            for (String kw : keywords) {
                if (matchedFiles.size() >= 8) break;
                var list = fileIndex.list(kw, "", 0, 16);
                for (var entry : list.files()) {
                    if (!matchesTokenBoundary(entry.path(), List.of(kw))) continue;
                    matchedFiles.add(entry.path());
                    if (matchedFiles.size() >= 8) break;
                }
            }
        }

        if (matchedSymbols.isEmpty() && matchedFiles.isEmpty()) return;

        if (!text.isEmpty()) text.append("\n");
        if (!matchedSymbols.isEmpty()) {
            text.append(vi ? "### Thành phần phù hợp\n" : "### Matching components\n");
            matchedSymbols.values().stream().limit(8).forEach(entity -> {
                String label = entityLabel(entity);
                text.append("- ").append(code(label)).append(" (`").append(entity.kind()).append("`)\n");
            });
        }
        if (!matchedFiles.isEmpty()) {
            text.append(vi ? "\n### Tệp liên quan\n" : "\n### Matching files\n");
            matchedFiles.stream().limit(8).forEach(path -> text.append("- ").append(code(path)).append("\n"));
        }
    }

    private static String entityLabel(EntityView entity) {
        return entity.qualifiedName().or(entity::canonicalName).or(entity::spelling).orElse(entity.identity());
    }

    private static boolean allowsExternalPackages(String questionNorm) {
        if (questionNorm == null || questionNorm.isBlank()) return false;
        return questionNorm.contains("jakarta") || questionNorm.contains("javax")
                || questionNorm.contains("springframework") || questionNorm.contains("hibernate")
                || questionNorm.contains("jackson") || questionNorm.contains("apache")
                || questionNorm.contains("slf4j") || questionNorm.contains("junit")
                || questionNorm.contains("swagger") || questionNorm.contains("lombok")
                || questionNorm.contains("reactor") || questionNorm.contains("netty");
    }

    private static boolean isExternalTypeLabel(String label) {
        if (label == null || label.isBlank()) return false;
        String lower = label.toLowerCase(Locale.ROOT);
        for (String prefix : EXTERNAL_TYPE_PREFIXES) {
            if (lower.startsWith(prefix)) return true;
        }
        return false;
    }

    private static boolean matchesTokenBoundary(String text, List<String> keywords) {
        if (text == null || text.isBlank() || keywords == null || keywords.isEmpty()) return false;
        var tokens = new ArrayList<String>();
        for (String segment : text.split("[^A-Za-z0-9]+")) {
            if (segment.isEmpty()) continue;
            for (String camel : CAMEL_BOUNDARY.split(segment)) {
                if (!camel.isEmpty()) tokens.add(camel.toLowerCase(Locale.ROOT));
            }
        }
        for (String kw : keywords) {
            for (String tok : tokens) {
                if (tok.equals(kw) || (kw.length() >= 5 && tok.startsWith(kw))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void appendFlexibleFallback(
            StringBuilder text,
            CapturedFileIndex fileIndex,
            LinkedHashSet<String> moduleNames,
            LinkedHashSet<String> typeNames,
            boolean asksChange,
            boolean vi) {
        var sampleTypes = typeNames.stream().limit(5).map(ArchitectureChatOverview::code).toList();
        var sampleModules = moduleNames.stream().limit(5).map(ArchitectureChatOverview::code).toList();
        int totalFiles = fileIndex == null ? 0 : fileIndex.list("", "", 0, 1).totalFiles();
        if (asksChange) {
            text.append(vi
                    ? "Mình có thể hỗ trợ lên phương án chỉnh sửa hoặc tách gọn code hơn — bạn đang muốn đụng tới file hay lớp cụ thể nào?"
                    : "I can help plan a focused change or refactor — which file, class, or flow are you looking to adjust?");
            if (!sampleTypes.isEmpty()) {
                text.append(vi ? "\n\nMột vài thành phần có trong bản chụp: " : "\n\nA few components in this snapshot: ")
                        .append(String.join(", ", sampleTypes)).append(".");
            }
            return;
        }
        if (totalFiles > 0 || !sampleTypes.isEmpty() || !sampleModules.isEmpty()) {
            text.append(vi
                    ? "Mình chưa tìm thấy từ khóa cụ thể trong câu hỏi này để tra sâu hơn, nhưng hiện snapshot đã nắm được "
                    : "I didn't spot a specific symbol or topic keyword in that message, though this snapshot covers ");
            var bits = new ArrayList<String>();
            if (totalFiles > 0) bits.add(totalFiles + (vi ? " tệp nguồn" : " captured files"));
            if (!sampleModules.isEmpty()) bits.add((vi ? "module " : "modules ") + String.join(", ", sampleModules));
            if (!sampleTypes.isEmpty()) bits.add((vi ? "các lớp như " : "types such as ") + String.join(", ", sampleTypes));
            text.append(String.join(vi ? ", cùng với " : ", including ", bits)).append(".\n\n");
            text.append(vi
                    ? "Bạn cứ hỏi tự nhiên kiểu *“dự án này dùng công nghệ gì”*, *“có controller nào”*, *“giải thích `TênLớp`”* hoặc gõ tên file/tính năng cần xem nhé."
                    : "Feel free to ask something like *\"what stack does this repo use\"*, *\"list controllers\"*, *\"explain `ClassName`\"*, or mention a file or feature.");
        } else {
            text.append(vi
                    ? "Bạn đang muốn tìm hiểu phần nào của dự án? Cứ nêu tên tính năng, file hoặc lớp bạn quan tâm nhé."
                    : "What part of the codebase would you like to look into? Mention any feature, file, or class.");
        }
    }

    private static void appendSpringAndSarifSection(
            StringBuilder text,
            KnowledgeGraph graph,
            String targetCtx,
            boolean vi,
            boolean asksSpring,
            boolean includeFindings) {
        try {
            var truthView = Wave3QueryHelpers.buildSpringTruthRegionsView(graph, targetCtx, null, 12);
            var summary = safeObject(truthView.get("summary"));
            long totalRegions = numberLong(summary.get("totalRegions"));
            long must = numberLong(summary.get("mustCount"));
            long may = numberLong(summary.get("mayCount"));
            long never = numberLong(summary.get("neverCount"));
            long unknown = numberLong(summary.get("unknownCount"));
            if (totalRegions > 0 && (asksSpring || includeFindings)) {
                text.append(vi ? "\n### Spring Truth Regions & cấu hình có điều kiện\n" : "\n### Spring Truth Regions & conditional configuration\n");
                text.append(vi
                        ? "- Tổng **%d bean/điều kiện**: `%d MUST` · `%d MAY` · `%d NEVER` · `%d UNKNOWN`.\n"
                                .formatted(totalRegions, must, may, never, unknown)
                        : "- Evaluated **%d bean truth region(s)**: `%d MUST` · `%d MAY` · `%d NEVER` · `%d UNKNOWN`.\n"
                                .formatted(totalRegions, must, may, never, unknown));
                var regions = safeArray(truthView.get("regions")).stream().map(ArchitectureChatOverview::safeObject)
                        .filter(r -> !"MUST".equals(str(r, "truth", "")))
                        .sorted(Comparator.comparing((Map<String, Object> r) -> str(r, "truth", ""))
                                .thenComparing(r -> str(r, "beanName", "")))
                        .limit(5).toList();
                for (var r : regions) {
                    String bean = str(r, "beanName", str(r, "beanType", "?"));
                    String truth = str(r, "truth", "UNKNOWN");
                    String pred = str(r, "predicate", "");
                    text.append("- `").append(truth).append("` ").append(code(bean));
                    if (!pred.isBlank() && !"null".equals(pred)) {
                        text.append(" — ").append(pred);
                    }
                    text.append("\n");
                }
            } else if (asksSpring) {
                text.append(vi
                        ? "\n### Spring Truth Regions\n- Không ghi nhận bean có điều kiện (`@Conditional`) nào trong snapshot hiện tại.\n"
                        : "\n### Spring Truth Regions\n- No `@Conditional` bean truth regions were recorded in this snapshot.\n");
            }
        } catch (RuntimeException ignored) {
            // Spring truth inspection is opportunistic and must never fail local chat synthesis.
        }

        if (!includeFindings) return;
        try {
            var exported = SarifExporter.exportComprehensive(graph, List.of());
            if (exported.resultCount() <= 0) return;
            var root = safeObject(GraphJson.read(exported.json(),
                    new GraphJson.Limits(16 * 1024 * 1024, 32, 250_000)));
            var runs = safeArray(root.get("runs"));
            if (runs.isEmpty()) return;
            var rawResults = safeArray(safeObject(runs.getFirst()).get("results"));
            if (rawResults.isEmpty()) return;
            record SarifRow(String level, String ruleId, String uri, int line, String msg) {}
            var rows = new ArrayList<SarifRow>();
            for (var item : rawResults) {
                var r = safeObject(item);
                String ruleId = str(r, "ruleId", "rule");
                String level = str(r, "level", "warning");
                String msg = str(safeObject(r.get("message")), "text", "");
                String uri = "";
                int line = 0;
                var locs = safeArray(r.get("locations"));
                if (!locs.isEmpty()) {
                    var phys = safeObject(safeObject(locs.getFirst()).get("physicalLocation"));
                    uri = str(safeObject(phys.get("artifactLocation")), "uri", "");
                    var region = safeObject(phys.get("region"));
                    if (region.get("startLine") instanceof Number n) line = n.intValue();
                }
                rows.add(new SarifRow(level, ruleId, uri, line, msg));
            }
            rows.sort(Comparator.comparing((SarifRow s) -> "error".equalsIgnoreCase(s.level()) ? 0 : 1)
                    .thenComparing(SarifRow::ruleId)
                    .thenComparing(SarifRow::uri)
                    .thenComparingInt(SarifRow::line)
                    .thenComparing(SarifRow::msg));
            text.append(vi ? "\n### Phát hiện tĩnh & bẫy Spring / Nullability\n" : "\n### Static findings, Spring traps & nullability\n");
            for (var row : rows.stream().limit(6).toList()) {
                text.append("- **").append(code(row.ruleId())).append("** (`").append(row.level()).append("`): ");
                if (!row.uri().isBlank()) {
                    text.append(code(row.uri() + (row.line() > 0 ? ":" + row.line() : ""))).append(" — ");
                }
                text.append(row.msg()).append("\n");
            }
            if (rows.size() > 6) {
                text.append(vi ? "- ... và %d phát hiện khác trong báo cáo SARIF.\n".formatted(rows.size() - 6)
                        : "- ... and %d additional findings in the SARIF export.\n".formatted(rows.size() - 6));
            }
        } catch (RuntimeException ignored) {
            // SARIF enrichment is opportunistic and must never fail local chat synthesis.
        }
    }

    private static void addSymbolNames(Object rawList, LinkedHashSet<String> out, int max) {
        if (!(rawList instanceof List<?> list)) return;
        for (var item : list) {
            if (out.size() >= max) break;
            var obj = GraphJson.object(item);
            Object name = obj.get("name");
            if (name != null && !name.toString().isBlank()) {
                out.add(name.toString());
            }
        }
    }

    private static Map<String, Object> safeObject(Object value) {
        return value instanceof Map<?, ?> ? GraphJson.object(value) : Map.of();
    }

    private static List<?> safeArray(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String str(Map<?, ?> map, String key, String fallback) {
        if (map == null) return fallback;
        Object val = map.get(key);
        if (val == null) return fallback;
        String text = val.toString();
        return text.isBlank() ? fallback : text;
    }

    private static long numberLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static String module(Map<String,Object> module) {
        var languages = GraphJson.array(module.get("languages")).stream().map(GraphJson::string).toList();
        return code(module.get("directory")) + " · " + module.get("family")
                + (languages.isEmpty() ? "" : " · " + String.join(", ",languages));
    }

    private static void line(StringBuilder text, String label, String value, ArchitectureChat.Evidence row, List<String> citations) {
        text.append(citations.isEmpty() ? "\n\n- " : "\n- ").append("**").append(label).append("** ")
                .append(value).append(" [").append(row.id()).append("]");
        citations.add(row.id());
    }

    private static String code(Object value) { return "`" + value.toString().replace('`','ˋ').replaceAll("\\p{Cntrl}"," ") + "`"; }

    static String normalize(String question) {
        return Normalizer.normalize(question.toLowerCase(Locale.ROOT),Normalizer.Form.NFD).replaceAll("\\p{M}","")
                .replace('đ','d').replace('’','\'').strip().replaceAll("[.!?]+$","").replaceAll("\\s+"," ");
    }

    private ArchitectureChatOverview() {}
}

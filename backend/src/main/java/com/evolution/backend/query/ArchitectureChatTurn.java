package com.evolution.backend.query;

import com.evolution.analysis.contract.semantic.TrustTier;
import com.evolution.analysis.graph.KnowledgeGraph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Resolves the current turn against user history. Earlier assistant claims are never retrieval anchors. */
final class ArchitectureChatTurn {
    private static final Pattern FOLLOW_UP = Pattern.compile(
            "\\b(?:it|its|they|them|that|those|the same|more|details?|why|how does it work|what else"
            + "|no|chung|cai do|phan tren|cai tren|luc nay|vua roi|giai thich them|noi ro hon|chi tiet hon|con gi nua|tai sao|lam sao|hoat dong the nao)\\b"
            + "|^(?:and|what about|tell me more|explain more|con|the con|va) ");
    private static final Pattern GREETING = Pattern.compile(
            "(?:(?:hi|hello|hey)(?: there| evo| buddy| friend)?|(?:xin )?chao(?: ban| cau| anh| chi| em| moi nguoi| evo)?(?: oi| nhe| nha)?|alo(?: alo)?)");
    private static final Pattern THANKS = Pattern.compile(
            "(?:thanks(?: a lot| so much)?|thank you(?: very much)?|got it|cool|nice|great|sounds good"
            + "|cam on(?: ban| nha| nhe| nhieu)?|ok(?:ay|e)?(?: ban| nhe| nha)?|da hieu|tuyet|hay qua)");
    private static final Pattern RECALL = Pattern.compile(
            "(?:(?:what did i (?:just |previously )?(?:ask|say))(?: (?:you|earlier|before))?"
            + "|(?:toi|minh|em|anh|chi) (?:vua |da |hoi nay )?(?:hoi|noi) (?:ban )?(?:gi|cau gi)(?: (?:luc nay|vua roi|nhi))?)");
    private static final Pattern HELP = Pattern.compile(
            "(?:help(?: me)?|what can you do|ban (?:lam duoc|co the lam|giup duoc) gi(?: cho toi| cho minh)?|huong dan(?: su dung)?)");
    private static final Pattern LANGUAGE_META = Pattern.compile(
            "(?:(?:ban |minh |cau |evo )?(?:co )?(?:tra loi|noi|chat|giao tiep|hieu)?(?: bang)? tieng viet(?: duoc| dc| duoc khong| dc khong| khong| ko| kh| di| nhe| nha)?"
            + "|(?:(?:ban )?(?:tra loi|noi|giao tiep) (?:binh thuong|tu nhien|giong .+?)(?: di| nhe| nha)?)"
            + "|(?:can you |do you )?(?:speak|reply|answer|write|chat)(?: in)? (?:vietnamese|english)(?: please)?)");
    private static final Pattern FILE = Pattern.compile(
            "(?<![\\w:/\\\\.-])((?:[\\w.@-]+[/\\\\])*[\\w@-][\\w.@-]*\\.(?:java|kt|kts|scala|py|js|jsx|mjs|cjs|ts|tsx|go|rs|cs|php|rb|c|cpp|h|proto|md|mdx|ya?ml|json|xml|toml|gradle|properties|sql|sh|ps1)|(?:[\\w.@-]+[/\\\\])*(?:Dockerfile|Makefile))"
                    + "(?::(\\d{1,7})(?:-(\\d{1,7}))?)?(?![\\w/\\\\-]|\\.\\w)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_LIST = Pattern.compile(
            "(?:\\b(?:list|find|show|browse)\\b.*\\bfiles\\b|\\b(?:liet ke|tim|hien thi)\\b.*\\b(?:tep|file)\\b|\\b(?:files|tep|file) (?:in|trong) (?:this |the )?repo\\b|\\b(?:tep|file) nao\\b)");

    record SourceTarget(String path, int start, int end) {}

    static boolean isVietnamese(String question) {
        return ArchitectureChatOverview.isVietnamese(question);
    }

    static Optional<ArchitectureChatOverview.Answer> conversation(ArchitectureChat.Input input) {
        String normalized = ArchitectureChatOverview.normalize(input.question());
        boolean vi = isVietnamese(input.question()) || normalized.startsWith("chao") || normalized.equals("alo")
                || normalized.startsWith("cam on");
        if (GREETING.matcher(normalized).matches()) {
            return Optional.of(reply(vi ? "Chào bạn! Bạn đang muốn tìm hiểu gì về codebase này? Cứ hỏi tự nhiên nhé."
                    : "Hi! What would you like to check in this codebase? Feel free to ask naturally.", vi));
        }
        if (THANKS.matcher(normalized).matches()) {
            return Optional.of(reply(vi ? "Không có gì! Cần xem thêm phần nào cứ nhắn mình nhé."
                    : "Anytime! Let me know what else you'd like to explore.", vi));
        }
        if (RECALL.matcher(normalized).matches()) {
            String text = previousUserQuestion(input)
                    .map(previous -> (vi ? "Câu trước của bạn là\n\n> " : "Your previous message was\n\n> ")
                            + previous.replace("\n", "\n> "))
                    .orElse(vi ? "Đây là câu đầu tiên trong đoạn chat này." : "This is the first message in this chat.");
            return Optional.of(reply(text, vi));
        }
        if (HELP.matcher(normalized).matches()) {
            return Optional.of(reply(vi
                    ? "Mình có thể giúp bạn tóm tắt dự án, tìm controller/service/entity, tra cứu quan hệ phụ thuộc giữa các lớp, mở nhanh file nguồn theo đường dẫn (vd `OrderController.java:10-40`), hoặc kiểm tra điểm nóng và cấu hình Spring."
                    : "I can summarize what the repo does, find controllers/services/entities, trace class dependencies, open captured source files (e.g. `OrderController.java:10-40`), or inspect hotspots and Spring wiring.", vi));
        }
        if (LANGUAGE_META.matcher(normalized).matches()) {
            boolean asksVietnamese = normalized.contains("tieng viet") || normalized.contains("vietnamese");
            boolean asksEnglish = normalized.contains("english");
            if (asksEnglish && !asksVietnamese) {
                return Optional.of(reply("Sure! I can reply in English. What would you like to ask about this repository?", false));
            }
            return Optional.of(reply("Được chứ! Mình trả lời tiếng Việt bình thường. Bạn muốn hỏi gì về dự án này cứ nhắn nhé.", true));
        }
        return Optional.empty();
    }

    static String retrievalQuestion(ArchitectureChat.Input input) {
        String latest = input.question();
        if (!FOLLOW_UP.matcher(ArchitectureChatOverview.normalize(latest)).find()
                || !ArchitectureChat.extractMentionCandidates(latest).isEmpty() || sourceTarget(latest).isPresent()) {
            return latest;
        }
        for (int i = input.messages().size() - 3; i >= 0; i -= 2) {
            String earlier = input.messages().get(i).content();
            if (sourceTarget(earlier).isPresent() || !ArchitectureChat.extractMentionCandidates(earlier).isEmpty()) {
                return latest + "\n" + earlier;
            }
            String normEarlier = ArchitectureChatOverview.normalize(earlier);
            if (!FOLLOW_UP.matcher(normEarlier).find()) {
                if (!GREETING.matcher(normEarlier).matches() && !THANKS.matcher(normEarlier).matches()
                        && !RECALL.matcher(normEarlier).matches() && !HELP.matcher(normEarlier).matches()) {
                    return latest + "\n" + earlier;
                }
                break;
            }
        }
        return latest;
    }

    static boolean requestsFiles(String question) {
        return FILE_LIST.matcher(ArchitectureChatOverview.normalize(question)).find();
    }

    static Optional<SourceTarget> sourceTarget(String question) {
        var match = FILE.matcher(question);
        if (!match.find()) return Optional.empty();
        int start = match.group(2) == null ? 1 : Math.max(1, Integer.parseInt(match.group(2)));
        int end = match.group(3) != null ? Math.max(start, Integer.parseInt(match.group(3)))
                : match.group(2) == null ? 24 : start;
        return Optional.of(new SourceTarget(match.group(1), start, Math.min(end, start + 23)));
    }

    static ArchitectureChat.Result files(ArchitectureChat.Input input, String retrievalQuestion,
            ArchitectureChat.Context context, KnowledgeGraph graph) {
        boolean vi = isVietnamese(input.question());
        var index = CapturedFileIndex.forGraph(graph);
        var target = sourceTarget(retrievalQuestion);
        if (target.isEmpty()) {
            var page = index.list("", "", 0, 12);
            String text = page.files().isEmpty()
                    ? (vi ? "Snapshot này chưa có danh mục tệp." : "This snapshot has no captured file inventory.")
                    : (vi ? "Hiển thị %d/%d tệp trong bản chụp.\n\n" : "Showing %d of %d captured files.\n\n")
                            .formatted(page.files().size(), page.totalFiles())
                            + String.join("\n", page.files().stream().map(file -> "- " + code(file.path())).toList());
            return ArchitectureChat.Result.overview(context, new ArchitectureChatOverview.Answer(text,
                    vi ? "Tệp trong repo" : "Captured files", List.of()));
        }
        var range = target.orElseThrow();
        var read = index.read(graph, range.path(), range.start(), range.end());
        if (read.ambiguous()) {
            return ArchitectureChat.Result.overview(context, reply(
                    (vi ? "Có nhiều tệp khớp. Bạn muốn mở tệp nào?\n\n" : "Which matching file did you mean?\n\n")
                    + String.join("\n", read.candidates().stream().map(path -> "- " + code(path)).toList()), vi));
        }
        if (!read.found() || range.start() > read.totalLines() || read.evidenceId().isEmpty()) {
            String text = read.found() && range.start() > read.totalLines()
                    ? (vi ? "Tệp %s có %d dòng." : "%s has %d lines.").formatted(code(read.path()), read.totalLines())
                    : (vi ? "Không có nội dung đọc được cho %s trong snapshot này."
                          : "This snapshot has no readable contents for %s.").formatted(code(range.path()));
            return ArchitectureChat.Result.overview(context, reply(text, vi));
        }
        var evidence = new ArrayList<>(context.evidence());
        String citation = ArchitectureChat.addEvidence(evidence, ArchitectureChat.Kind.SOURCE, read.path(),
                read.evidenceId().orElseThrow().value(), Map.of("path", read.path(), "startLine", read.startLine(),
                        "endLine", read.endLine(), "trustTier", TrustTier.SOURCE_SYNTAX.name()));
        var extended = new ArchitectureChat.Context(context.pin(), List.copyOf(evidence), context.limitations(), context.sources());
        // Keep source out of the transcript. The citation opens the same captured lines on demand.
        String text = (vi ? "Đã tìm thấy %s trong snapshot. Mở nguồn để xem dòng %d–%d/%d."
                : "Found %s in this snapshot. Open the source to see lines %d–%d of %d.")
                .formatted(code(read.path()), read.startLine(), read.endLine(), read.totalLines());
        return ArchitectureChat.Result.overview(extended,
                new ArchitectureChatOverview.Answer(text, read.path(), List.of(citation)));
    }

    private static Optional<String> previousUserQuestion(ArchitectureChat.Input input) {
        return input.messages().size() < 3 ? Optional.empty()
                : Optional.of(input.messages().get(input.messages().size() - 3).content());
    }

    private static ArchitectureChatOverview.Answer reply(String text, boolean vi) {
        return new ArchitectureChatOverview.Answer(text, vi ? "Trợ lý kiến trúc" : "Architecture Assistant", List.of());
    }

    private static String code(String value) {
        return "`" + value.replace('`', 'ˋ').replaceAll("\\p{Cntrl}", " ") + "`";
    }

    private ArchitectureChatTurn() {}
}

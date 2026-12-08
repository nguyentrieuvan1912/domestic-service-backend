package com.domesticservice.ai.service;

import com.domesticservice.ai.repository.AiConversationSqlRepository;
import com.domesticservice.common.web.ServiceHttpClient;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminAssistant {
    private static final Pattern FILLER = Pattern.compile(
        "\\b(?:cho (?:minh|toi|em|anh|chi) hoi|ban oi|vui long|lam on|giup (?:minh|toi|em)|"
        + "chi (?:minh|toi|em)|lam the nao|nhu the nao|nhu nao|cach nao|o dau|muc nao|the nao|"
        + "how to|please|could you)\\b");
    private static final Set<String> COMMON = Set.of("a", "oi", "minh", "toi", "ban", "em", "anh", "chi", "hoi",
        "voi", "giup", "nhe", "nha", "nhi", "vay", "roi", "ha", "thi", "la", "co", "duoc", "muon", "can",
        "biet", "mot", "cac", "nhung", "cua", "cho", "tren", "trong", "o", "vao", "tu", "de", "va", "hoac",
        "gi", "nao", "the", "sao", "di", "lam", "nhu", "ne", "day", "do", "admin", "quan", "tri",
        "trang", "muc", "cach", "huong", "dan", "he", "thong", "khong", "ko", "dc");

    private final AiConversationSqlRepository conversations;
    private final JdbcTemplate db;
    private final ServiceHttpClient identity;
    private final AdminLiveData liveData;
    private final TransactionTemplate transactions;

    AdminAssistant(AiConversationSqlRepository conversations, JdbcTemplate db, AdminLiveData liveData,
                   PlatformTransactionManager manager,
                   @Value("${clients.identity.base-url}") String identityUrl) {
        this.conversations = conversations;
        this.db = db;
        this.identity = new ServiceHttpClient(identityUrl);
        this.liveData = liveData;
        this.transactions = new TransactionTemplate(manager);
    }

    public List<Map<String, Object>> list(String token) {
        return conversations.adminConversations(actor(token));
    }

    @Transactional
    public Map<String, Object> create(String token) {
        return Map.of("id", conversations.createAdminConversation(actor(token)));
    }

    public List<Map<String, Object>> messages(String token, long id) {
        requireOwner(id, actor(token), false);
        return conversations.messagesFindAiMessages(id);
    }

    @Transactional
    public void clear(String token, long id) {
        long admin = actor(token);
        requireOwner(id, admin, true);
        conversations.clearConversationData(id, admin);
    }

    public Map<String, Object> send(String token, long id, Question question) {
        long admin = actor(token);
        String text = Objects.toString(question.content(), "").strip();
        String key = Objects.toString(question.clientKey(), "");
        if (text.isEmpty() || text.length() > 2000 || key.isBlank() || key.length() > 160) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nội dung hoặc mã yêu cầu không hợp lệ.");
        }
        requireOwner(id, admin, false);
        String hash = KnowledgeDocuments.hash(text);
        var previous = previousResponse(id, key, hash);
        if (previous != null) return previous;
        var live = liveData.read(token, text);
        var matches = live == null ? rank(text, guides()) : List.<Guide>of();
        String answer = live != null ? live.text() : matches.isEmpty()
            ? "Mình chưa xác định được mục bạn cần. Bạn cho mình tên màn hình, mã bản ghi hoặc thao tác muốn làm nhé."
            : matches.stream().map(guide -> "**" + guide.title() + "**\n" + guide.content()).collect(Collectors.joining("\n\n"));
        var links = live == null ? matches.stream().map(guide -> link(guide.title(), guide.path())).distinct().toList()
            : List.of(link(live.label(), live.path()));

        return transactions.execute(status -> {
            requireOwner(id, admin, true);
            var replay = previousResponse(id, key, hash);
            if (replay != null) return replay;
            conversations.startTurn(id, key, hash, key);
            conversations.sendFindAiMessages3(Long.class, id, text, key);
            long reply = conversations.sendFindAiMessages4(Long.class, id, answer);
            if (!links.isEmpty()) conversations.saveSuggestions(reply, links);
            conversations.completeTurn(id, key, key, reply);
            return response(id, key, reply);
        });
    }

    private Map<String, Object> previousResponse(long id, String key, String hash) {
        var previous = conversations.findTurn(id, key);
        if (!previous.isEmpty()) {
            var turn = previous.getFirst();
            if (!hash.equals(turn.get("request_hash"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã yêu cầu đã dùng cho câu hỏi khác.");
            }
            return response(id, key, ((Number) turn.get("response_id")).longValue());
        }
        return null;
    }

    private List<Guide> guides() {
        return db.query("""
            SELECT d.title,d.content,g.path,g.aliases
            FROM admin_assistant_guides g JOIN knowledge_documents d ON d.id=g.document_id
            WHERE d.audience='ADMIN' AND d.status='ACTIVE' AND d.approval_status='APPROVED'
            ORDER BY d.id
            """, (row, index) -> new Guide(row.getString("title"), row.getString("content"),
                row.getString("path"), List.of(row.getString("aliases").split("[|]"))));
    }

    private static Map<String, Object> link(String label, String path) { return Map.of("label", label, "path", path); }

    private Map<String, Object> response(long id, String key, long reply) {
        return Map.of("id", id, "messages", conversations.turnMessages(id, key, reply));
    }

    private long actor(String token) {
        return ServiceHttpClient.userId(identity.authenticate(token, "ADMIN"));
    }

    private void requireOwner(long id, long admin, boolean lock) {
        if (!conversations.ownsAdminConversation(id, admin, lock)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hội thoại của tài khoản này.");
        }
    }

    static List<Guide> rank(String text, List<Guide> guides) {
        String normalized = AiCustomerKnowledge.normalize(text);
        String query = String.join(" ", terms(FILLER.matcher(normalized).replaceAll(" ")));
        if (query.isEmpty()) return List.of();
        Set<String> words = new HashSet<>(Arrays.asList(query.split(" ")));
        var ranked = guides.stream().map(guide -> score(query, words, guide))
            .filter(match -> match.score() >= 6)
            .sorted(Comparator.comparingInt(Match::score).reversed()).toList();
        if (ranked.isEmpty()) return List.of();
        Match first = ranked.getFirst();
        if (!(" " + normalized + " ").contains(" va ")) return List.of(first.guide());
        // Chỉ đưa thêm mục khi câu hỏi có một cụm nghiệp vụ độc lập.
        return ranked.stream().filter(match -> match == first || (match.phrase().size() >= 2
            && match.score() >= 13 && match.phrase().stream().noneMatch(first.phrase()::contains)
            && !match.guide().path().equals(first.guide().path())))
            .limit(2).map(Match::guide).toList();
    }

    private static Match score(String query, Set<String> words, Guide guide) {
        int best = 0;
        Set<String> bestPhrase = Set.of();
        var matchedWords = new HashSet<String>();
        for (String alias : guide.aliases()) {
            List<String> phrase = terms(AiCustomerKnowledge.normalize(alias));
            if (phrase.isEmpty()) continue;
            phrase.stream().filter(words::contains).forEach(matchedWords::add);
            String joined = String.join(" ", phrase);
            boolean exact = (" " + query + " ").contains(" " + joined + " ");
            int weight = exact ? 6 + (phrase.size() - 1) * 7
                : phrase.size() >= 3 && words.containsAll(phrase) ? 9 : 0;
            if (weight > best) {
                best = weight;
                bestPhrase = new HashSet<>(phrase);
            }
        }
        int score = best > 0 ? best + Math.min(5, matchedWords.size()) : matchedWords.size() >= 3 ? matchedWords.size() + 3 : 0;
        return new Match(guide, score, bestPhrase);
    }

    private static List<String> terms(String normalized) {
        return Arrays.stream(normalized.split(" +")).filter(word -> word.length() > 1 && !COMMON.contains(word)).toList();
    }

    public record Question(String content, String clientKey) {}
    record Guide(String title, String content, String path, List<String> aliases) {}
    private record Match(Guide guide, int score, Set<String> phrase) {}
}

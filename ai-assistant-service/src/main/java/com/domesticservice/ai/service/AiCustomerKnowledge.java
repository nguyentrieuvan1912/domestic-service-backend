package com.domesticservice.ai.service;

import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
public class AiCustomerKnowledge {
    private static final Set<String> COMMON_WORDS = Set.of("cleanmaster", "toi", "ban", "minh", "nao",
        "gi", "khong", "nhu", "the", "co", "cho", "cua", "duoc", "nen", "can", "nhieu", "lam",
        "ung", "dung", "mot", "khi", "trong", "qua", "nhung", "cac", "voi", "bao", "xem", "va", "hay", "vay", "nhi");
    private final JdbcTemplate db;
    private final OllamaEmbeddings embeddings;
    private final ObjectMapper json;
    private volatile CachedIndex cache;

    @Autowired
    AiCustomerKnowledge(JdbcTemplate db, OllamaEmbeddings embeddings, ObjectMapper json) {
        this.db = db;
        this.embeddings = embeddings;
        this.json = json;
    }

    List<Article> find(String question) {
        var terms = extractTerms(question);
        if (terms.isEmpty()) return List.of();
        var rows = loadCandidates();
        if (rows.isEmpty()) return List.of();
        // Fast lexical path for strong title/keyword matches to avoid unnecessary embedding round-trips in chat.
        var lexicalMatches = new ArrayList<Article>();
        int bestLexical = 0;
        for (var row : rows) {
            int lexical = score(terms, row.titleWords(), row.contentWords());
            if (lexical > bestLexical) bestLexical = lexical;
            if (lexical >= 6) {
                lexicalMatches.add(new Article(row.id(), row.version(), row.title(), row.content(), row.source(), lexical, 0));
            }
        }
        if (bestLexical >= 6) {
            return topDocuments(lexicalMatches);
        }
        return search(question, terms, rows).articles();
    }

    public Search search(String question) {
        var terms = extractTerms(question);
        if (terms.isEmpty()) return new Search("KEYWORD", embeddings.model, List.of());
        return search(question, terms, loadCandidates());
    }

    private Search search(String question, Set<String> terms, List<Candidate> rows) {
        List<Double> query = List.of();
        String mode = "KEYWORD";
        if (rows.stream().anyMatch(Candidate::indexed)) {
            try { query = embeddings.query(question); mode = "HYBRID"; }
            catch (RuntimeException unavailable) { mode = "KEYWORD_FALLBACK"; }
        }
        var matches = new ArrayList<Article>();
        for (var row : rows) {
            int lexical = score(terms, row.titleWords(), row.contentWords());
            double similarity = row.indexed() && !query.isEmpty() ? cosine(query, row.vector()) : 0;
            if (query.isEmpty() ? lexical < 2 : similarity < 0.45 && lexical < 3) continue;
            double rank = query.isEmpty() ? lexical : 0.75 * similarity + 0.25 * Math.min(1, lexical / 10.0);
            matches.add(new Article(row.id(), row.version(), row.title(), row.content(), row.source(), rank, similarity));
        }
        return new Search(mode, embeddings.model, topDocuments(matches));
    }

    private static List<Article> topDocuments(List<Article> matches) {
        matches.sort(Comparator.comparingDouble(Article::score).reversed().thenComparingLong(Article::documentId));
        var documents = new LinkedHashMap<Long, Article>();
        for (var match : matches) documents.putIfAbsent(match.documentId(), match);
        return documents.values().stream().limit(3).toList();
    }

    private static Set<String> extractTerms(String question) {
        var terms = new HashSet<>(Arrays.asList(normalize(question).split(" ")));
        terms.removeIf(term -> term.length() < 2 || COMMON_WORDS.contains(term));
        return terms;
    }

    private List<Candidate> loadCandidates() {
        String stamp = db.queryForObject("""
            SELECT count(*)::text || '|' || coalesce(sum(d.version)::text,'0') || '|'
                || coalesce(max(d.updated_at)::text,'') || '|' || coalesce(max(d.indexed_at)::text,'')
            FROM knowledge_documents d
            WHERE d.audience='CUSTOMER' AND d.status='ACTIVE' AND d.approval_status='APPROVED'
            """, String.class);
        String key = embeddings.model + "|" + Objects.toString(stamp, "");
        var existing = cache;
        if (existing != null && key.equals(existing.key())) {
            return existing.candidates();
        }
        var rows = db.query("""
            SELECT d.id,d.version,d.title,d.source_uri,c.content,c.embedding::text,c.embedding_model,d.index_status
            FROM knowledge_documents d
            JOIN knowledge_chunks c ON c.document_id=d.id
            WHERE d.audience='CUSTOMER' AND d.status='ACTIVE' AND d.approval_status='APPROVED' AND c.document_version=d.version
            ORDER BY d.id,c.chunk_index
            """, (row, index) -> {
            String title = row.getString("title");
            String content = row.getString("content");
            boolean indexed = embeddings.model.equals(row.getString("embedding_model"))
                && "READY".equals(row.getString("index_status"));
            double[] vector = indexed ? parseVector(row.getString("embedding")) : null;
            return new Candidate(row.getLong("id"), row.getLong("version"), title, row.getString("source_uri"),
                content, vector, indexed && vector != null,
                Set.copyOf(Arrays.asList(normalize(title).split(" "))),
                Set.copyOf(Arrays.asList(normalize(content).split(" "))));
        });
        var immutable = List.copyOf(rows);
        cache = new CachedIndex(key, immutable);
        return immutable;
    }

    Instant latestUpdatedAt() {
        Timestamp latest = db.queryForObject("""
            SELECT GREATEST(MAX(updated_at), MAX(indexed_at))
            FROM knowledge_documents
            WHERE audience='CUSTOMER'
            """, Timestamp.class);
        return latest == null ? null : latest.toInstant();
    }

    boolean areCurrent(List<Article> articles) {
        return articles.stream().allMatch(article -> Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM knowledge_documents
            WHERE id=? AND version=? AND audience='CUSTOMER' AND status='ACTIVE' AND approval_status='APPROVED')
            """, Boolean.class, article.documentId(), article.version())));
    }

    private double[] parseVector(String raw) {
        if (raw == null) return null;
        try {
            List<Double> values = json.readValue(raw, new TypeReference<>() {});
            if (values.isEmpty()) return null;
            double[] vector = new double[values.size()];
            double norm = 0;
            for (int index = 0; index < values.size(); index++) {
                double value = values.get(index);
                if (!Double.isFinite(value)) return null;
                vector[index] = value;
                norm += value * value;
            }
            if (norm <= 0) return null;
            double magnitude = Math.sqrt(norm);
            for (int index = 0; index < vector.length; index++) vector[index] /= magnitude;
            return vector;
        } catch (RuntimeException invalid) { return null; }
    }

    private static double cosine(List<Double> query, double[] vector) {
        if (vector == null || vector.length != query.size()) return 0;
        double dot = 0;
        for (int index = 0; index < vector.length; index++) {
            dot += query.get(index) * vector[index];
        }
        return dot;
    }

    private static int score(Set<String> terms, Set<String> title, Set<String> content) {
        return terms.stream().mapToInt(term -> title.contains(term) ? 3 : content.contains(term) ? 1 : 0).sum();
    }

    static String normalize(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT).replace('đ', 'd'), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9]+", " ").strip();
    }

    public record Article(long documentId, long version, String title, String content, String sourceUri,
                          double score, double similarity) {}
    public record Search(String mode, String embeddingModel, List<Article> articles) {}
    private record CachedIndex(String key, List<Candidate> candidates) {}
    private record Candidate(long id, long version, String title, String source, String content,
                             double[] vector, boolean indexed, Set<String> titleWords, Set<String> contentWords) {}
}

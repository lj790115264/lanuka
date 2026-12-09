package com.lanuka.devhelper.es.query;

import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Query DSL subset for the embedded ES: bool/term/terms/match/match_phrase/
 * range/prefix/wildcard/exists/missing/ids/multi_match plus a minimal
 * query_string. Scoring is simplified (hit = 1.0, bool sums children, should
 * adds) - enough for deterministic debugging, not for relevance tuning.
 *
 * Text matching tokenizes both sides into ASCII word runs and single CJK
 * characters (lowercased), which gives match an OR-over-tokens semantics and
 * match_phrase exact adjacency, including for Chinese text.
 */
public final class QueryEngine {

    private QueryEngine() {
    }

    /** A document to score together with the index it lives in. */
    public static class Candidate {
        public final EsIndex index;
        public final EsDoc doc;

        public Candidate(EsIndex index, EsDoc doc) {
            this.index = index;
            this.doc = doc;
        }
    }

    public static class ScoredHit {
        public final EsIndex index;
        public final EsDoc doc;
        public final double score;
        /** Populated when a sort is applied; mirrors the response "sort" array. */
        public List<Object> sortValues;

        public ScoredHit(EsIndex index, EsDoc doc, double score) {
            this.index = index;
            this.doc = doc;
            this.score = score;
        }
    }

    /** Scores every candidate; zero scores are dropped; result sorted by score desc, then id. */
    public static List<ScoredHit> execute(List<Candidate> candidates, Map<String, Object> query) {
        List<ScoredHit> hits = new ArrayList<>();
        if (query == null || query.isEmpty()) {
            for (Candidate c : candidates) {
                hits.add(new ScoredHit(c.index, c.doc, 1.0));
            }
        } else {
            for (Candidate c : candidates) {
                double score = score(c, query);
                if (score > 0) {
                    hits.add(new ScoredHit(c.index, c.doc, score));
                }
            }
        }
        hits.sort((a, b) -> {
            int byScore = Double.compare(b.score, a.score);
            if (byScore != 0) {
                return byScore;
            }
            return a.doc.id.compareTo(b.doc.id);
        });
        return hits;
    }

    /** Returns the clause score (>0 means matched) or 0 for no match. */
    public static double score(Candidate c, Map<String, Object> clause) {
        if (clause == null || clause.isEmpty()) {
            return 1.0;
        }
        Map.Entry<String, Object> entry = clause.entrySet().iterator().next();
        String type = entry.getKey();
        Object def = entry.getValue();
        switch (type) {
            case "match_all":
                return boost(def, 1.0);
            case "bool":
                return boolScore(c, asMap(def));
            case "term":
                return termScore(c, def);
            case "terms":
                return termsScore(c, def);
            case "match":
                return matchScore(c, def, false);
            case "match_phrase":
                return matchScore(c, def, true);
            case "multi_match":
                return multiMatchScore(c, asMap(def));
            case "range":
                return rangeScore(c, asMap(def));
            case "prefix":
                return prefixScore(c, def);
            case "wildcard":
                return wildcardScore(c, def);
            case "exists":
                return existsScore(c, def, false);
            case "missing":
                return existsScore(c, def, true);
            case "ids":
                return idsScore(c, asMap(def));
            case "query_string":
            case "simple_query_string":
                return queryStringScore(c, asMap(def));
            default:
                throw new EsException(400, "parsing_exception",
                        "unsupported query type [" + type + "] (devhelper-es implements a DSL subset)");
        }
    }

    // ------------------------------------------------------------ bool

    private static double boolScore(Candidate c, Map<String, Object> bool) {
        double total = 0;
        boolean matched = true;

        List<Map<String, Object>> must = clauses(bool.get("must"));
        List<Map<String, Object>> filter = clauses(bool.get("filter"));
        List<Map<String, Object>> should = clauses(bool.get("should"));
        List<Map<String, Object>> mustNot = clauses(bool.get("must_not"));

        for (Map<String, Object> clause : must) {
            double s = score(c, clause);
            if (s <= 0) {
                matched = false;
            } else {
                total += s;
            }
        }
        for (Map<String, Object> clause : filter) {
            if (score(c, clause) <= 0) {
                matched = false;
            }
        }
        int shouldMatches = 0;
        double shouldScore = 0;
        for (Map<String, Object> clause : should) {
            double s = score(c, clause);
            if (s > 0) {
                shouldMatches++;
                shouldScore += s;
            }
        }
        for (Map<String, Object> clause : mustNot) {
            if (score(c, clause) > 0) {
                matched = false;
            }
        }

        int minimumShouldMatch;
        if (bool.containsKey("minimum_should_match")) {
            minimumShouldMatch = Integer.parseInt(String.valueOf(bool.get("minimum_should_match")));
        } else {
            minimumShouldMatch = (must.isEmpty() && filter.isEmpty()) ? 1 : 0;
        }
        if (minimumShouldMatch > 0 && shouldMatches < minimumShouldMatch) {
            matched = false;
        }
        if (!matched) {
            return 0;
        }
        // A pure filter/must_not bool matches with score 0 in real ES, but "score > 0"
        // is this engine's match signal - floor at 1.0 so filter-only queries keep their hits.
        double result = total + shouldScore;
        if (result <= 0) {
            result = 1.0;
        }
        return boost(bool, result);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> clauses(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof List) {
            for (Object item : (List<Object>) raw) {
                Map<String, Object> map = asMap(item);
                if (map != null) {
                    out.add(map);
                }
            }
        } else {
            Map<String, Object> map = asMap(raw);
            if (map != null) {
                out.add(map);
            }
        }
        return out;
    }

    // ------------------------------------------------------------ leaf queries

    private static double termScore(Candidate c, Object def) {
        Map<String, Object> spec = asMap(def);
        if (spec == null) {
            throw new EsException(400, "parsing_exception", "[term] query requires a field object");
        }
        Map.Entry<String, Object> entry = spec.entrySet().iterator().next();
        Object expected = entry.getValue();
        double boost = 1.0;
        if (expected instanceof Map) {
            Map<String, Object> wrapper = (Map<String, Object>) expected;
            Object value = wrapper.containsKey("value") ? wrapper.get("value") : null;
            if (value == null) {
                throw new EsException(400, "parsing_exception", "[term] query missing value for field " + entry.getKey());
            }
            expected = value;
            boost = boost(wrapper, 1.0);
        }
        return matchesAny(docValues(c, entry.getKey()), expected) ? boost : 0;
    }

    @SuppressWarnings("unchecked")
    private static double termsScore(Candidate c, Object def) {
        Map<String, Object> spec = asMap(def);
        if (spec == null || spec.size() < 1) {
            throw new EsException(400, "parsing_exception", "[terms] query requires a field object");
        }
        Map.Entry<String, Object> entry = spec.entrySet().iterator().next();
        if (!(entry.getValue() instanceof List)) {
            throw new EsException(400, "parsing_exception", "[terms] query values must be an array");
        }
        List<Object> allowed = (List<Object>) entry.getValue();
        for (Object docValue : docValues(c, entry.getKey())) {
            for (Object allowedValue : allowed) {
                if (FieldAccessor.equalValues(docValue, allowedValue)) {
                    return 1.0;
                }
            }
        }
        return 0;
    }

    private static double matchScore(Candidate c, Object def, boolean phrase) {
        Map<String, Object> spec = asMap(def);
        if (spec == null) {
            throw new EsException(400, "parsing_exception", "[" + (phrase ? "match_phrase" : "match")
                    + "] query requires a field object");
        }
        Map.Entry<String, Object> entry = spec.entrySet().iterator().next();
        String queryText;
        double boost = 1.0;
        String operator = "or";
        if (entry.getValue() instanceof Map) {
            Map<String, Object> wrapper = (Map<String, Object>) entry.getValue();
            Object inner = wrapper.containsKey("query") ? wrapper.get("query") : wrapper.get("value");
            if (inner == null) {
                throw new EsException(400, "parsing_exception",
                        "[" + (phrase ? "match_phrase" : "match") + "] query missing query text for field " + entry.getKey());
            }
            queryText = FieldAccessor.stringify(inner);
            if (wrapper.containsKey("operator")) {
                operator = FieldAccessor.stringify(wrapper.get("operator")).toLowerCase(Locale.ROOT);
            }
            boost = boost(wrapper, 1.0);
        } else {
            queryText = FieldAccessor.stringify(entry.getValue());
        }

        List<String> queryTokens = tokenize(queryText);
        if (queryTokens.isEmpty()) {
            return 0;
        }
        List<String> docTokens = new ArrayList<>();
        for (Object value : docValues(c, entry.getKey())) {
            docTokens.addAll(tokenize(FieldAccessor.stringify(value)));
        }
        if (phrase) {
            return matchesPhrase(docTokens, queryTokens) ? boost : 0;
        }
        if ("and".equals(operator)) {
            for (String token : queryTokens) {
                if (!docTokens.contains(token)) {
                    return 0;
                }
            }
            return boost;
        }
        for (String token : queryTokens) {
            if (docTokens.contains(token)) {
                return boost;
            }
        }
        return 0;
    }

    private static double multiMatchScore(Candidate c, Map<String, Object> def) {
        Object query = def.get("query");
        if (query == null) {
            throw new EsException(400, "parsing_exception", "[multi_match] query requires a query text");
        }
        List<String> queryTokens = tokenize(FieldAccessor.stringify(query));
        if (queryTokens.isEmpty()) {
            return 0;
        }
        List<String> docTokens = new ArrayList<>();
        for (Object fieldObj : asList(def.get("fields"))) {
            String field = FieldAccessor.stringify(fieldObj);
            int star = field.indexOf('*');
            if (star >= 0) {
                String prefix = field.substring(0, star);
                for (String key : c.doc.source.keySet()) {
                    if (key.startsWith(prefix)) {
                        for (Object value : docValues(c, key)) {
                            docTokens.addAll(tokenize(FieldAccessor.stringify(value)));
                        }
                    }
                }
            } else {
                for (Object value : docValues(c, field)) {
                    docTokens.addAll(tokenize(FieldAccessor.stringify(value)));
                }
            }
        }
        for (String token : queryTokens) {
            if (docTokens.contains(token)) {
                return boost(def, 1.0);
            }
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static double rangeScore(Candidate c, Map<String, Object> def) {
        Map.Entry<String, Object> entry = def.entrySet().iterator().next();
        Map<String, Object> bounds = asMap(entry.getValue());
        if (bounds == null) {
            throw new EsException(400, "parsing_exception", "[range] query requires bounds object");
        }
        for (Object value : docValues(c, entry.getKey())) {
            if (inRange(value, bounds)) {
                return boost(def, 1.0);
            }
        }
        return 0;
    }

    private static boolean inRange(Object value, Map<String, Object> bounds) {
        // both the modern {gte/gt/lte/lt} and the 5.6 legacy {from/to/include_lower/include_upper} shapes
        Object from = bounds.containsKey("gte") ? bounds.get("gte") : bounds.get("from");
        Boolean includeLower = bounds.containsKey("gte") ? Boolean.TRUE
                : bounds.containsKey("gt") ? Boolean.FALSE : boolOrNull(bounds.get("include_lower"), true);
        if (bounds.containsKey("gt")) {
            from = bounds.get("gt");
            includeLower = Boolean.FALSE;
        }
        Object to = bounds.containsKey("lte") ? bounds.get("lte") : bounds.get("to");
        Boolean includeUpper = bounds.containsKey("lte") ? Boolean.TRUE
                : bounds.containsKey("lt") ? Boolean.FALSE : boolOrNull(bounds.get("include_upper"), true);
        if (bounds.containsKey("lt")) {
            to = bounds.get("lt");
            includeUpper = Boolean.FALSE;
        }
        if (from != null) {
            int cmp = FieldAccessor.compare(value, from);
            if (includeLower ? cmp < 0 : cmp <= 0) {
                return false;
            }
        }
        if (to != null) {
            int cmp = FieldAccessor.compare(value, to);
            if (includeUpper ? cmp > 0 : cmp >= 0) {
                return false;
            }
        }
        return true;
    }

    private static Boolean boolOrNull(Object value, boolean fallback) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof String) {
            return Boolean.parseBoolean((String) value);
        }
        return fallback;
    }

    private static double prefixScore(Candidate c, Object def) {
        Map<String, Object> spec = asMap(def);
        Map.Entry<String, Object> entry = spec.entrySet().iterator().next();
        String prefix;
        double boost = 1.0;
        if (entry.getValue() instanceof Map) {
            Map<String, Object> wrapper = (Map<String, Object>) entry.getValue();
            prefix = FieldAccessor.stringify(wrapper.get("value"));
            boost = boost(wrapper, 1.0);
        } else {
            prefix = FieldAccessor.stringify(entry.getValue());
        }
        for (Object value : docValues(c, entry.getKey())) {
            if (FieldAccessor.stringify(value).startsWith(prefix)) {
                return boost;
            }
        }
        return 0;
    }

    private static double wildcardScore(Candidate c, Object def) {
        Map<String, Object> spec = asMap(def);
        Map.Entry<String, Object> entry = spec.entrySet().iterator().next();
        String pattern;
        double boost = 1.0;
        if (entry.getValue() instanceof Map) {
            Map<String, Object> wrapper = (Map<String, Object>) entry.getValue();
            pattern = FieldAccessor.stringify(wrapper.get("value"));
            boost = boost(wrapper, 1.0);
        } else {
            pattern = FieldAccessor.stringify(entry.getValue());
        }
        java.util.regex.Pattern regex = wildcardToRegex(pattern);
        for (Object value : docValues(c, entry.getKey())) {
            if (regex.matcher(FieldAccessor.stringify(value)).matches()) {
                return boost;
            }
        }
        return 0;
    }

    private static double existsScore(Candidate c, Object def, boolean negate) {
        Map<String, Object> spec = asMap(def);
        String field = FieldAccessor.stringify(spec.get("field"));
        boolean exists = !docValues(c, field).isEmpty();
        return (negate != exists) ? boost(def, 1.0) : 0;
    }

    private static double idsScore(Candidate c, Map<String, Object> def) {
        Object values = def.containsKey("values") ? def.get("values") : def.get("ids");
        for (Object value : asList(values)) {
            if (FieldAccessor.stringify(value).equals(c.doc.id)) {
                return boost(def, 1.0);
            }
        }
        return 0;
    }

    /**
     * Minimal query_string: plain token match (OR) against the default field or
     * all top-level fields; "*" acts as a match-all. Anything with structured
     * syntax (AND/OR/NOT, parens, quotes, ranges, field:value) is rejected with
     * a clear unsupported error instead of silently misinterpreting it.
     */
    private static double queryStringScore(Candidate c, Map<String, Object> def) {
        Object query = def.get("query");
        if (query == null) {
            return 0;
        }
        String text = FieldAccessor.stringify(query).trim();
        if (text.isEmpty() || text.equals("*")) {
            return boost(def, 1.0);
        }
        String upper = text.toUpperCase(Locale.ROOT);
        for (String reserved : new String[]{" AND ", " OR ", " NOT ", "(", ")", "\"", "~", "[", "]", "{", "}",
                "^", ":", "+", "-"}) {
            if (upper.contains(reserved)) {
                throw new EsException(400, "parsing_exception",
                        "unsupported query_string syntax (devhelper-es supports plain tokens and '*' only)");
            }
        }
        List<String> queryTokens = tokenize(text);
        List<String> fields = new ArrayList<>();
        Object defaultField = def.get("default_field");
        if (defaultField != null) {
            fields.add(FieldAccessor.stringify(defaultField));
        } else {
            fields.addAll(c.doc.source.keySet());
        }
        List<String> docTokens = new ArrayList<>();
        for (String field : fields) {
            for (Object value : docValues(c, field)) {
                docTokens.addAll(tokenize(FieldAccessor.stringify(value)));
            }
        }
        for (String token : queryTokens) {
            if (docTokens.contains(token)) {
                return boost(def, 1.0);
            }
        }
        return 0;
    }

    // ------------------------------------------------------------ doc field resolution (incl. pseudo fields)

    private static List<Object> docValues(Candidate c, String field) {
        if (field.equals("_id")) {
            return Arrays.asList((Object) c.doc.id);
        }
        if (field.equals("_index")) {
            return Arrays.asList((Object) c.index.name);
        }
        if (field.equals("_type")) {
            return Arrays.asList((Object) c.doc.type);
        }
        return FieldAccessor.resolve(c.doc.source, field);
    }

    private static boolean matchesAny(List<Object> docValues, Object expected) {
        for (Object docValue : docValues) {
            if (FieldAccessor.equalValues(docValue, expected)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static double boost(Object spec, double base) {
        if (spec instanceof Map) {
            Object boost = ((Map<String, Object>) spec).get("boost");
            if (boost instanceof Number) {
                return base * ((Number) boost).doubleValue();
            }
        }
        return base;
    }

    // ------------------------------------------------------------ sorting

    /**
     * Sort spec: field name, or {field: {order, missing}}, or a list of those.
     * Without a sort the input order (score desc) is kept; a sort makes
     * max_score null, mirroring ES.
     */
    public static void applySort(List<ScoredHit> hits, Object sortSpec) {
        if (sortSpec == null) {
            return;
        }
        List<Map.Entry<String, Map<String, Object>>> specs = new ArrayList<>();
        for (Object item : asList(sortSpec)) {
            if (item instanceof String) {
                specs.add(new java.util.AbstractMap.SimpleEntry<>((String) item, null));
            } else {
                Map<String, Object> map = asMap(item);
                if (map == null || map.isEmpty()) {
                    throw new EsException(400, "search_phase_execution_exception", "invalid sort entry");
                }
                Map.Entry<String, Object> entry = map.entrySet().iterator().next();
                Map<String, Object> opts = asMap(entry.getValue());
                specs.add(new java.util.AbstractMap.SimpleEntry<>(entry.getKey(), opts));
            }
        }
        for (ScoredHit hit : hits) {
            List<Object> sortValues = new ArrayList<>();
            for (Map.Entry<String, Map<String, Object>> spec : specs) {
                sortValues.add(firstValue(hit, spec.getKey()));
            }
            hit.sortValues = sortValues;
        }
        final boolean scoreSecondary = specs.stream().noneMatch(s -> s.getKey().equals("_score"));
        hits.sort((a, b) -> {
            for (int i = 0; i < specs.size(); i++) {
                String field = specs.get(i).getKey();
                Map<String, Object> opts = specs.get(i).getValue();
                boolean desc = opts != null && "desc".equalsIgnoreCase(
                        FieldAccessor.stringify(opts.getOrDefault("order", field.equals("_score") ? "desc" : "asc")));
                boolean missingFirst = opts != null && "_first".equals(opts.get("missing"));
                Object va = a.sortValues.get(i);
                Object vb = b.sortValues.get(i);
                int cmp;
                if (va == null && vb == null) {
                    cmp = 0;
                } else if (va == null) {
                    cmp = missingFirst ? -1 : 1;
                } else if (vb == null) {
                    cmp = missingFirst ? 1 : -1;
                } else {
                    cmp = FieldAccessor.compare(va, vb);
                }
                if (cmp != 0) {
                    return desc ? -cmp : cmp;
                }
            }
            if (scoreSecondary) {
                int byScore = Double.compare(b.score, a.score);
                if (byScore != 0) {
                    return byScore;
                }
            }
            return a.doc.id.compareTo(b.doc.id);
        });
    }

    private static Object firstValue(ScoredHit hit, String field) {
        if (field.equals("_id")) {
            return hit.doc.id;
        }
        if (field.equals("_index")) {
            return hit.index.name;
        }
        if (field.equals("_doc")) {
            return 0; // insertion order: stable sort keeps it
        }
        if (field.equals("_score")) {
            return hit.score;
        }
        List<Object> values = FieldAccessor.resolve(hit.doc.source, field);
        return values.isEmpty() ? null : values.get(0);
    }

    // ------------------------------------------------------------ tokenization

    /**
     * ASCII word runs stay whole; CJK text becomes single-character tokens so
     * match (OR) and match_phrase (adjacency) behave like the standard analyzer
     * does for Chinese.
     */
    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null) {
            return tokens;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < lower.length(); ) {
            int cp = lower.codePointAt(i);
            if (isAsciiWord(cp)) {
                word.appendCodePoint(cp);
            } else if (isCjk(cp)) {
                flushWord(word, tokens);
                tokens.add(new String(Character.toChars(cp)));
            } else {
                flushWord(word, tokens);
            }
            i += Character.charCount(cp);
        }
        flushWord(word, tokens);
        return tokens;
    }

    private static void flushWord(StringBuilder word, List<String> tokens) {
        if (word.length() > 0) {
            tokens.add(word.toString());
            word.setLength(0);
        }
    }

    private static boolean isAsciiWord(int cp) {
        return (cp >= 'a' && cp <= 'z') || (cp >= '0' && cp <= '9');
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0xF900 && cp <= 0xFAFF);
    }

    private static boolean matchesPhrase(List<String> docTokens, List<String> queryTokens) {
        for (int start = 0; start + queryTokens.size() <= docTokens.size(); start++) {
            boolean ok = true;
            for (int i = 0; i < queryTokens.size(); i++) {
                if (!docTokens.get(start + i).equals(queryTokens.get(i))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return true;
            }
        }
        return false;
    }

    private static java.util.regex.Pattern wildcardToRegex(String pattern) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char ch = pattern.charAt(i);
            if (ch == '*') {
                regex.append(".*");
            } else if (ch == '?') {
                regex.append('.');
            } else {
                regex.append(java.util.regex.Pattern.quote(String.valueOf(ch)));
            }
        }
        return java.util.regex.Pattern.compile(regex.toString());
    }

    // ------------------------------------------------------------ small json helpers

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    public static List<Object> asList(Object value) {
        if (value == null) {
            return java.util.Collections.emptyList();
        }
        if (value instanceof List) {
            return (List<Object>) value;
        }
        return Arrays.asList(value);
    }
}

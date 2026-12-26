package com.wajeeh.swifttts;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * "Word Voice Rules": the user says which voice language must read a word. Tier 1 of the Urdu/Arabic routing
 * (it beats every automatic rule).
 *
 * Lookups are O(1) in memory (two ConcurrentHashMaps) and are never blocked by file work: the file
 * (word_voice_rules.json, UTF-8) is read once and written by a background thread.
 *   1. exact map      : the word as saved (diacritics kept)
 *   2. normalized map : the word without diacritics, so a rule for an undiacritized word also catches its
 *                       vowelled forms
 */
final class WordRules {
    private WordRules() { }

    static final String FILE_NAME = "word_voice_rules.json";
    static final String APP_NAME = "Swift TTS";
    static final int SCHEMA_VERSION = 1;
    static final int MAX_WORD_LENGTH = 100;
    static final int MAX_RULES = 20000;
    static final long MAX_IMPORT_BYTES = 4L * 1024 * 1024;

    /** word (cleaned, as saved) -> language code */
    private static final ConcurrentHashMap<String, String> EXACT = new ConcurrentHashMap<>();
    /** word without diacritics -> language code */
    private static final ConcurrentHashMap<String, String> NORM = new ConcurrentHashMap<>();
    private static final Object FILE_LOCK = new Object();
    private static volatile boolean loaded;
    private static volatile File storeFile;

    /** Language codes that have an engine chosen right now. A rule for another language is ignored (so no text is lost). */
    private static volatile Set<String> usable = Collections.emptySet();

    static final class Rule {
        final String word;
        final String lang;
        Rule(String word, String lang) { this.word = word; this.lang = lang; }
    }

    /** Result of an import. */
    static final class ImportResult {
        int added, updated, skipped;
        boolean valid;
    }

    // ---------------- loading / saving ----------------

    /** Reads the rule file once. Safe to call many times. */
    static void load(File dir) {
        if (loaded && storeFile != null) return;
        synchronized (FILE_LOCK) {
            if (loaded) return;
            File f = new File(dir, FILE_NAME);
            storeFile = f;
            try {
                if (f.exists()) {
                    byte[] data = readAll(new FileInputStream(f), MAX_IMPORT_BYTES);
                    if (data != null) {
                        List<Rule> list = parseRules(new String(data, StandardCharsets.UTF_8), null);
                        if (list != null) for (Rule r : list) putInMemory(r.word, r.lang);
                    }
                }
            } catch (Throwable ignored) {
                // a damaged file never stops the app: it starts with no rules
            }
            rebuildNormalized();
            loaded = true;
        }
    }

    static boolean isLoaded() { return loaded; }

    /** Writes the file (UTF-8). Call from a background thread. False if it could not be written. */
    static boolean save() {
        File f = storeFile;
        if (f == null) return false;
        synchronized (FILE_LOCK) {
            try {
                File tmp = new File(f.getParentFile(), FILE_NAME + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(toJson().getBytes(StandardCharsets.UTF_8));
                    out.getFD().sync();
                }
                if (!tmp.renameTo(f)) {
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        out.write(toJson().getBytes(StandardCharsets.UTF_8));
                    }
                    tmp.delete();
                }
                return true;
            } catch (Throwable t) {
                DebugLog.add("word voice rules: could not save the file (" + t + ")");
                return false;
            }
        }
    }

    static void setUsable(Set<String> codes) {
        usable = codes == null ? Collections.<String>emptySet() : codes;
    }

    // ---------------- cleaning and normalizing ----------------

    private static boolean isWordChar(char c) {
        if (Character.isLetterOrDigit(c) || c == '\u0640') return true;
        int t = Character.getType(c);
        return t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK;
    }

    /** Removes punctuation, brackets, spaces and invisible marks around a word. */
    static String clean(String s) {
        if (s == null) return "";
        int a = 0, b = s.length();
        while (a < b && !isWordChar(s.charAt(a))) a++;
        while (b > a && !isWordChar(s.charAt(b - 1))) b--;
        String w = s.substring(a, b);
        if (w.indexOf('\u200C') >= 0 || w.indexOf('\u200D') >= 0 || w.indexOf('\u200E') >= 0
                || w.indexOf('\u200F') >= 0 || w.indexOf('\uFEFF') >= 0) {
            w = w.replace("\u200C", "").replace("\u200D", "").replace("\u200E", "")
                    .replace("\u200F", "").replace("\uFEFF", "");
        }
        return Normalizer.normalize(w, Normalizer.Form.NFC);
    }

    /** The word without diacritics, tatweel and the alef-wasla form. Urdu and Arabic letter forms are NOT merged. */
    static String normalize(String w) {
        StringBuilder b = new StringBuilder(w.length());
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (ScriptRouter.isMark(c) || c == '\u0640') continue;
            if (c == '\u0671') c = '\u0627';
            b.append(c);
        }
        return b.toString();
    }

    private static boolean hasMark(String w) {
        for (int i = 0; i < w.length(); i++) if (ScriptRouter.isMark(w.charAt(i))) return true;
        return false;
    }

    // ---------------- lookup (Tier 1) ----------------

    /** The language code a rule gives to this token, or null. Exact match first, then without diacritics. */
    static String lookup(String token) {
        if (EXACT.isEmpty()) return null;
        String w = clean(token);
        if (w.isEmpty()) return null;
        String code = EXACT.get(w);
        if (code == null) {
            String n = normalize(w);
            if (!n.isEmpty()) code = NORM.get(n);
        }
        if (code == null) return null;
        return usable.contains(code) ? code : null;
    }

    static int size() { return EXACT.size(); }

    // ---------------- editing ----------------

    /** Valid language code for a saved rule ("ur", "ar", "en" ...), or null. Accepts names like "Arabic" too. */
    static String langCode(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        Lang l = Lang.byCodeAny(t.toLowerCase(java.util.Locale.ROOT));
        if (l != null) return l.code;
        for (Lang x : Lang.EVERY) if (x.name.equalsIgnoreCase(t)) return x.code;
        return null;
    }

    /** Adds or changes one rule in memory. Returns 1 added, 2 updated, 0 refused. Call save() afterwards. */
    static int put(String rawWord, String lang) {
        String w = clean(rawWord);
        String code = langCode(lang);
        if (w.isEmpty() || code == null || w.length() > MAX_WORD_LENGTH) return 0;
        boolean existed = EXACT.containsKey(w);
        if (!existed && EXACT.size() >= MAX_RULES) return 0;
        putInMemory(w, code);
        rebuildNormalized();
        return existed ? 2 : 1;
    }

    static boolean remove(String word) {
        boolean r = EXACT.remove(word) != null;
        if (r) rebuildNormalized();
        return r;
    }

    /** Replaces every rule (used by Restore) and writes the file. load() must have been called. */
    static boolean replaceAll(List<Rule> rules) {
        synchronized (FILE_LOCK) {
            EXACT.clear();
            for (Rule r : rules) {
                // not put(): that rebuilds the lookup table after every word, far too slow for a big list
                String w = clean(r.word);
                if (!w.isEmpty() && w.length() <= MAX_WORD_LENGTH && EXACT.size() < MAX_RULES) putInMemory(w, r.lang);
            }
            rebuildNormalized();
            return save();
        }
    }

    private static void putInMemory(String w, String code) {
        EXACT.put(w, code);
    }

    /**
     * The normalized map is rebuilt from the exact map. When two rules have the same word without diacritics,
     * the rule that was saved without diacritics wins (it was meant for every form of the word).
     */
    private static void rebuildNormalized() {
        Map<String, String> fresh = new LinkedHashMap<>();
        Set<String> fromPlain = new HashSet<>();
        for (Map.Entry<String, String> e : EXACT.entrySet()) {
            String w = e.getKey();
            String n = normalize(w);
            if (n.isEmpty()) continue;
            boolean plain = !hasMark(w);
            if (plain) {
                fresh.put(n, e.getValue());
                fromPlain.add(n);
            } else if (!fromPlain.contains(n)) {
                fresh.put(n, e.getValue());
            }
        }
        NORM.clear();
        NORM.putAll(fresh);
    }

    /** All rules, sorted by word. */
    static List<Rule> all() {
        List<Rule> out = new ArrayList<>();
        for (Map.Entry<String, String> e : EXACT.entrySet()) out.add(new Rule(e.getKey(), e.getValue()));
        Collections.sort(out, new Comparator<Rule>() {
            @Override public int compare(Rule a, Rule b) { return a.word.compareTo(b.word); }
        });
        return out;
    }

    // ---------------- JSON (written and read by hand, always UTF-8) ----------------

    static String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"app\":\"").append(APP_NAME).append("\",\"version\":").append(SCHEMA_VERSION).append(",\"rules\":[");
        boolean first = true;
        for (Rule r : all()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("\n  {\"word\":");
            quote(sb, r.word);
            sb.append(",\"language\":");
            quote(sb, r.lang);
            sb.append('}');
        }
        sb.append(first ? "]}" : "\n]}");
        return sb.toString();
    }

    static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    /** Merges rules from a JSON text into the live rules. Never throws; an invalid file gives valid == false. */
    static ImportResult importJson(String json) {
        ImportResult res = new ImportResult();
        try {
            List<Rule> list = parseRules(json, res);
            if (list == null) return res;
            res.valid = true;
            for (Rule r : list) {
                int p = put(r.word, r.lang);
                if (p == 1) res.added++;
                else if (p == 2) res.updated++;
                else res.skipped++;
            }
        } catch (Throwable t) {
            res.valid = false;
        }
        return res;
    }

    /** Reads a stream fully, at most `limit` bytes (null if it is bigger). Closes the stream. */
    static byte[] readAll(InputStream in, long limit) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) return null;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * Parses {"rules":[{"word":..,"language":..}]} (also a bare array). Returns null if the text is not a valid rules file.
     * Entries that are not usable are counted in res.skipped (when res is not null).
     */
    private static List<Rule> parseRules(String json, ImportResult res) {
        if (json == null) return null;
        if (json.length() > 0 && json.charAt(0) == '\uFEFF') json = json.substring(1);
        Object root;
        try {
            root = new Json(json).parse();
        } catch (RuntimeException e) {
            return null;
        }
        Object arr = null;
        if (root instanceof Map) arr = ((Map<?, ?>) root).get("rules");
        else if (root instanceof List) arr = root;
        if (!(arr instanceof List)) return null;
        List<Rule> out = new ArrayList<>();
        for (Object o : (List<?>) arr) {
            if (!(o instanceof Map)) { if (res != null) res.skipped++; continue; }
            Map<?, ?> m = (Map<?, ?>) o;
            Object w = m.get("word");
            Object l = m.get("language");
            if (l == null) l = m.get("lang");
            String code = l instanceof String ? langCode((String) l) : null;
            if (!(w instanceof String) || code == null || clean((String) w).isEmpty()) {
                if (res != null) res.skipped++;
                continue;
            }
            out.add(new Rule(clean((String) w), code));
        }
        return out;
    }

    /** A small strict JSON reader (objects, arrays, strings, numbers, true/false/null). Throws RuntimeException if invalid. */
    static final class Json {
        private final String s;
        private int p;
        private int depth;
        Json(String s) { this.s = s; }

        Object parse() {
            ws();
            Object v = value();
            ws();
            if (p != s.length()) throw new IllegalArgumentException("extra text");
            return v;
        }

        private void ws() {
            while (p < s.length()) {
                char c = s.charAt(p);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') p++; else break;
            }
        }

        private Object value() {
            if (p >= s.length()) throw new IllegalArgumentException("end");
            if (++depth > 40) throw new IllegalArgumentException("too deep");
            try {
                char c = s.charAt(p);
                if (c == '{') return object();
                if (c == '[') return array();
                if (c == '"') return string();
                if (s.startsWith("true", p)) { p += 4; return Boolean.TRUE; }
                if (s.startsWith("false", p)) { p += 5; return Boolean.FALSE; }
                if (s.startsWith("null", p)) { p += 4; return null; }
                int st = p;
                while (p < s.length() && "+-0123456789.eE".indexOf(s.charAt(p)) >= 0) p++;
                if (st == p) throw new IllegalArgumentException("bad value");
                return Double.valueOf(s.substring(st, p));
            } finally {
                depth--;
            }
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            p++;
            ws();
            if (p < s.length() && s.charAt(p) == '}') { p++; return m; }
            while (true) {
                ws();
                if (p >= s.length() || s.charAt(p) != '"') throw new IllegalArgumentException("key");
                String k = string();
                ws();
                if (p >= s.length() || s.charAt(p) != ':') throw new IllegalArgumentException("colon");
                p++;
                ws();
                m.put(k, value());
                ws();
                if (p >= s.length()) throw new IllegalArgumentException("end");
                char c = s.charAt(p++);
                if (c == '}') return m;
                if (c != ',') throw new IllegalArgumentException("comma");
            }
        }

        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            p++;
            ws();
            if (p < s.length() && s.charAt(p) == ']') { p++; return l; }
            while (true) {
                ws();
                l.add(value());
                ws();
                if (p >= s.length()) throw new IllegalArgumentException("end");
                char c = s.charAt(p++);
                if (c == ']') return l;
                if (c != ',') throw new IllegalArgumentException("comma");
            }
        }

        private String string() {
            StringBuilder b = new StringBuilder();
            p++;
            while (true) {
                if (p >= s.length()) throw new IllegalArgumentException("string");
                char c = s.charAt(p++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (p >= s.length()) throw new IllegalArgumentException("escape");
                    char e = s.charAt(p++);
                    switch (e) {
                        case '"': b.append('"'); break;
                        case '\\': b.append('\\'); break;
                        case '/': b.append('/'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'n': b.append('\n'); break;
                        case 'r': b.append('\r'); break;
                        case 't': b.append('\t'); break;
                        case 'u':
                            if (p + 4 > s.length()) throw new IllegalArgumentException("unicode");
                            b.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                            p += 4;
                            break;
                        default: throw new IllegalArgumentException("escape");
                    }
                } else {
                    b.append(c);
                }
            }
        }
    }
}

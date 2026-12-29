package com.wajeeh.swifttts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The text format of a settings backup (UTF-8 JSON). Plain Java, no Android classes.
 *
 * Every saved preference is written with its type, so a setting added in a later version is backed up without any change here.
 * The Word Voice Rules are kept under "wordRules" (not "rules", so the rules import never takes a backup for a rules file).
 */
final class BackupCodec {
    private BackupCodec() { }

    static final String FORMAT = "swifttts-settings-backup";
    static final int FORMAT_VERSION = 1;

    /** Keys that describe the state of THIS phone right now, not a choice of the user. */
    static boolean isDeviceState(String key) {
        return "callvolume.saved".equals(key);
    }

    static final class Snapshot {
        final Map<String, Object> settings;
        final List<WordRules.Rule> rules;
        final String created;
        final String appVersion;

        Snapshot(Map<String, Object> settings, List<WordRules.Rule> rules, String created, String appVersion) {
            this.settings = settings;
            this.rules = rules;
            this.created = created;
            this.appVersion = appVersion;
        }

        /** Same settings and same rules (the date and app version do not count). */
        boolean sameContent(Snapshot o) {
            if (!settings.equals(o.settings) || rules.size() != o.rules.size()) return false;
            Map<String, String> a = new TreeMap<>(), b = new TreeMap<>();
            for (WordRules.Rule r : rules) a.put(r.word, r.lang);
            for (WordRules.Rule r : o.rules) b.put(r.word, r.lang);
            return a.equals(b);
        }
    }

    static String encode(Snapshot s) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n\"format\":");
        WordRules.quote(sb, FORMAT);
        sb.append(",\n\"formatVersion\":").append(FORMAT_VERSION);
        sb.append(",\n\"created\":");
        WordRules.quote(sb, s.created);
        sb.append(",\n\"appVersion\":");
        WordRules.quote(sb, s.appVersion);
        sb.append(",\n\"settings\":{");
        boolean first = true;
        for (Map.Entry<String, Object> e : new TreeMap<>(s.settings).entrySet()) {
            Object v = e.getValue();
            if (isDeviceState(e.getKey()) || v == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append("\n  ");
            WordRules.quote(sb, e.getKey());
            sb.append(":{\"type\":");
            if (v instanceof Boolean) {
                sb.append("\"boolean\",\"value\":").append(v);
            } else if (v instanceof Integer) {
                sb.append("\"int\",\"value\":").append(v);
            } else if (v instanceof Long) {
                sb.append("\"long\",\"value\":\"").append(v).append('"');
            } else if (v instanceof Float) {
                sb.append("\"float\",\"value\":\"").append(v).append('"');
            } else if (v instanceof String) {
                sb.append("\"string\",\"value\":");
                WordRules.quote(sb, (String) v);
            } else if (v instanceof Set) {
                sb.append("\"stringSet\",\"value\":[");
                boolean f = true;
                for (Object o : (Set<?>) v) {
                    if (!f) sb.append(',');
                    f = false;
                    WordRules.quote(sb, String.valueOf(o));
                }
                sb.append(']');
            } else {
                throw new IllegalStateException("unknown setting type for " + e.getKey());
            }
            sb.append('}');
        }
        sb.append("\n},\n\"wordRules\":[");
        first = true;
        for (WordRules.Rule r : s.rules) {
            if (!first) sb.append(',');
            first = false;
            sb.append("\n  {\"word\":");
            WordRules.quote(sb, r.word);
            sb.append(",\"language\":");
            WordRules.quote(sb, r.lang);
            sb.append('}');
        }
        sb.append("\n]\n}\n");
        return sb.toString();
    }

    /** True if the text looks like a settings backup (used to give a clear message when it is opened in the wrong place). */
    static boolean looksLikeBackup(String text) {
        return text != null && text.contains("\"" + FORMAT + "\"");
    }

    /**
     * Reads a backup. The whole file is checked before anything is returned: a damaged or foreign file throws
     * IllegalArgumentException and so never changes a part of the settings.
     */
    static Snapshot decode(String text) {
        if (text == null) throw new IllegalArgumentException("empty");
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        Object root = new WordRules.Json(text).parse();
        Map<?, ?> m = map(root);
        if (!FORMAT.equals(m.get("format"))) throw new IllegalArgumentException("not a Swift TTS backup");
        int version = integer(m.get("formatVersion"));
        if (version < 1 || version > FORMAT_VERSION) throw new IllegalArgumentException("newer backup format");

        Map<String, Object> settings = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map(m.get("settings")).entrySet()) {
            String key = (String) e.getKey();
            Map<?, ?> item = map(e.getValue());
            Object type = item.get("type");
            Object v = item.get("value");
            Object out;
            if ("boolean".equals(type) && v instanceof Boolean) out = v;
            else if ("int".equals(type)) out = integer(v);
            else if ("long".equals(type)) out = Long.valueOf(string(v));
            else if ("float".equals(type)) out = Float.valueOf(string(v));
            else if ("string".equals(type)) out = string(v);
            else if ("stringSet".equals(type) && v instanceof List) {
                Set<String> set = new LinkedHashSet<>();
                for (Object o : (List<?>) v) set.add(string(o));
                out = set;
            } else throw new IllegalArgumentException("bad setting " + key);
            if (!isDeviceState(key)) settings.put(key, out);
        }
        if (settings.isEmpty()) throw new IllegalArgumentException("no settings");

        Object list = m.get("wordRules");
        if (!(list instanceof List)) throw new IllegalArgumentException("no word rules");
        List<WordRules.Rule> rules = new ArrayList<>();
        for (Object o : (List<?>) list) {
            Map<?, ?> r = map(o);
            String word = string(r.get("word"));
            String lang = WordRules.langCode(string(r.get("language")));
            if (word.isEmpty() || lang == null) throw new IllegalArgumentException("bad word rule");
            rules.add(new WordRules.Rule(word, lang));
        }
        Object created = m.get("created");
        Object app = m.get("appVersion");
        return new Snapshot(settings, rules, created instanceof String ? (String) created : "",
                app instanceof String ? (String) app : "");
    }

    private static Map<?, ?> map(Object o) {
        if (!(o instanceof Map)) throw new IllegalArgumentException("object expected");
        return (Map<?, ?>) o;
    }

    private static String string(Object o) {
        if (!(o instanceof String)) throw new IllegalArgumentException("text expected");
        return (String) o;
    }

    private static int integer(Object o) {
        if (!(o instanceof Double)) throw new IllegalArgumentException("number expected");
        double d = (Double) o;
        if (d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("whole number expected");
        }
        return (int) d;
    }
}

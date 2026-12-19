package dev.ryan.autobuilder;

import net.minecraft.nbt.*;

/** Version-tolerant NBT helpers (1.21.5 changed the typed getters). */
final class Nbt {
    static NbtCompound comp(NbtCompound c, String k) {
        return c != null && c.get(k) instanceof NbtCompound n ? n : null;
    }
    static NbtList list(NbtCompound c, String k) {
        return c != null && c.get(k) instanceof NbtList n ? n : null;
    }
    static int i(NbtCompound c, String k) {
        return c != null && c.get(k) instanceof AbstractNbtNumber n ? n.intValue() : 0;
    }
    static int[] ints(NbtCompound c, String k) {
        return c != null && c.get(k) instanceof NbtIntArray a ? a.getIntArray() : null;
    }
    static String str(NbtElement e) {
        if (!(e instanceof NbtString)) return null;
        String s = e.toString();                       // SNBT, quoted
        if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'')) s = s.substring(1, s.length() - 1);
        return s.replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\");
    }
    static String str(NbtCompound c, String k) { return c == null ? null : str(c.get(k)); }

    /** Pulls plain text out of a sign line stored as JSON, plain string or text compound. */
    static String plainText(NbtElement e) {
        if (e instanceof NbtCompound c) {
            StringBuilder sb = new StringBuilder();
            String t = str(c, "text");
            if (t != null) sb.append(t);
            NbtList extra = list(c, "extra");
            if (extra != null) for (int i = 0; i < extra.size(); i++) sb.append(plainText(extra.get(i)));
            return sb.toString();
        }
        String s = str(e);
        if (s == null) return "";
        s = s.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) return s.substring(1, s.length() - 1);
        if (s.startsWith("{")) {
            StringBuilder sb = new StringBuilder();
            var m = java.util.regex.Pattern.compile("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(s);
            while (m.find()) sb.append(m.group(1).replace("\\\"", "\""));
            return sb.toString();
        }
        return s;
    }
}

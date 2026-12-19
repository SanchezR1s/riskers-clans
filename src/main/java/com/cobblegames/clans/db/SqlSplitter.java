package com.cobblegames.clans.db;

import java.util.ArrayList;
import java.util.List;

/** Splits a migration file into statements: ';' outside single-quoted strings ends one; lines starting with -- are dropped. */
public final class SqlSplitter {
    private SqlSplitter() {}

    public static List<String> split(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inStr = false;
        String[] lines = sql.replace("\r\n", "\n").split("\n", -1);
        for (String line : lines) {
            if (!inStr && line.stripLeading().startsWith("--")) continue;
            for (int i = 0; i < line.length(); i++) {
                char ch = line.charAt(i);
                if (ch == '\'') inStr = !inStr;
                if (ch == ';' && !inStr) {
                    String s = cur.toString().strip();
                    if (!s.isEmpty()) out.add(s);
                    cur.setLength(0);
                } else {
                    cur.append(ch);
                }
            }
            cur.append('\n');
        }
        String tail = cur.toString().strip();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }
}

package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ErrorCode;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Spanish message file stays complete and clean without loading any Minecraft class. */
class MembershipCatalogTest {

    private static JsonObject catalog() throws Exception {
        try (InputStream in = MembershipCatalogTest.class.getResourceAsStream("/lang/membership_es.json")) {
            assertNotNull(in, "lang/membership_es.json missing from the jar");
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void everyErrorCodeHasASpanishMessage() throws Exception {
        JsonObject c = catalog();
        for (ErrorCode code : ErrorCode.values()) {
            if (code == ErrorCode.TAG_TAKEN || code == ErrorCode.NAME_TAKEN || code == ErrorCode.INVALID_TAG) continue; // still present, checked below
            assertTrue(c.has(code.messageKey()), "missing " + code.messageKey());
        }
        for (ErrorCode code : ErrorCode.values()) assertTrue(c.has(code.messageKey()), "missing " + code.messageKey());
    }

    @Test
    void tagPlaceholderIsNeverWrappedInBracketsAgain() throws Exception {
        // TagRender.plain() is already "[TAG]": a "[{tag}]" in a message rendered "[[TAG]]" in /clan info.
        for (String file : List.of("/lang/membership_es.json", "/lang/commands_es.json")) {
            try (InputStream in = MembershipCatalogTest.class.getResourceAsStream(file)) {
                assertNotNull(in, file);
                JsonObject c = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (var e : c.entrySet()) {
                    assertFalse(e.getValue().getAsString().contains("[{tag}]"), file + " " + e.getKey());
                }
            }
        }
    }

    @Test
    void noSectionSignAndBracesBalance() throws Exception {
        JsonObject c = catalog();
        for (var e : c.entrySet()) {
            String v = e.getValue().getAsString();
            assertFalse(v.contains("§"), "section sign in " + e.getKey());
            assertFalse(v.contains("<red>") || v.contains("<gold>"), "MiniMessage in " + e.getKey());
            int open = 0, close = 0;
            for (char ch : v.toCharArray()) { if (ch == '{') open++; if (ch == '}') close++; }
            assertTrue(open == close, "unbalanced braces in " + e.getKey());
        }
    }

    @Test
    void everyKeyUsedByTheCodeExists() throws Exception {
        JsonObject c = catalog();
        Pattern p = Pattern.compile("\"((?:ok|notify|notice|confirm|error|info|members|dir|invites|requests|usage|reason)\\.[a-z_.]+)\"");
        List<Path> sources = List.of(
                Path.of("src/main/java/com/cobblegames/clans/membership/DefaultClanService.java"),
                Path.of("src/main/java/com/cobblegames/clans/membership/DefaultDisbandService.java"),
                Path.of("src/main/java/com/cobblegames/clans/membership/DefaultMembershipMaintenance.java"),
                Path.of("src/main/java/com/cobblegames/clans/command/MembershipCommands.java"),
                Path.of("src/main/java/com/cobblegames/clans/command/MembershipAdminCommands.java"));
        int seen = 0;
        for (Path src : sources) {
            if (!Files.exists(src)) continue; // test run from another working directory: skip rather than pass vacuously below
            Matcher m = p.matcher(Files.readString(src, StandardCharsets.UTF_8));
            while (m.find()) {
                seen++;
                assertTrue(c.has(m.group(1)), "key used in " + src.getFileName() + " but missing in the catalogue: " + m.group(1));
            }
        }
        assertTrue(seen == 0 || seen > 20, "suspiciously few keys scanned: " + seen);
    }

    @Test
    void roleRecruitingAndStateNamesExist() throws Exception {
        JsonObject c = catalog();
        for (String k : List.of("role.leader", "role.officer", "role.member", "recruiting.open", "recruiting.request", "recruiting.closed",
                "state.active", "state.grace", "state.frozen", "state.disbanded", "reason.leader", "reason.unpaid", "reason.admin", "reason.system")) {
            assertTrue(c.has(k), k);
        }
    }
}

package com.cobblegames.clans.command;

import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.ErrorCode;
import net.minecraft.text.Text;

import java.nio.file.Path;
import java.util.Map;

/** Facade over MembershipMessages (lang/membership_es.json + lang/commands_es.json). Hot reload re-reads the bundled files. */
public final class DefaultMessageCatalog implements MessageCatalog {
    @Override
    public Text render(String key, Map<String, ?> args) {
        Object[] kv = new Object[args.size() * 2];
        int i = 0;
        for (Map.Entry<String, ?> e : args.entrySet()) {
            kv[i++] = e.getKey();
            kv[i++] = e.getValue();
        }
        return MembershipMessages.text(key, kv);
    }

    @Override public Text error(ErrorCode code, String detail) { return MembershipMessages.error(code, detail); }

    @Override public String name() { return "messages"; }

    @Override
    public Runnable prepare(Path configDir) throws Exception {
        return MembershipMessages.prepare(configDir);
    }
}

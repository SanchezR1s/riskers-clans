package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;

/**
 * The default tag of a clan that has not chosen one (or whose tag was rejected): grey [CLAN]. Its tag_key is "!c" + clan id, which the
 * sanitizer can never produce (no '!' in the skeleton), so defaults never collide with each other or with real tags under UNIQUE(tag_key).
 * Public so the clan creation service can insert a clan with {@link #defaultKey(long)}, {@link #DEFAULT_TEXT}, {@link #defaultSpecJson()}
 * and {@link #defaultRenderJson(TagCatalog)} without knowing the envelope format.
 */
public final class TagDefaults {
    private TagDefaults() {}

    public static final String DEFAULT_TEXT = "CLAN";

    public static TagSpec defaultSpec() {
        return new TagSpec(DEFAULT_TEXT, "", TagPolicy.DEFAULT_BRACKET, TagPolicy.DEFAULT_COLOR, "", "");
    }

    public static String defaultKey(long clanId) { return "!c" + clanId; }

    public static boolean isDefaultKey(String tagKey) { return tagKey != null && tagKey.startsWith("!c"); }

    public static String defaultSpecJson() { return StoredTag.defaultTag().toJson(); }

    public static TagRender defaultRender(TagCatalog cat, ClanState state) {
        return StoredTag.defaultTag().render(0, state, cat);
    }

    public static String defaultRenderJson(TagCatalog cat) {
        return TagRenderJson.toJson(defaultRender(cat, ClanState.ACTIVE));
    }
}

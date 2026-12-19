package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;

import java.util.function.Function;

/** One tag-editor edit, pure: what {@code /clan tag <campo> <valor>} does to the draft (0.1.2). */
public final class TagEdits {
    private TagEdits() {}

    /** next = the new draft when accepted; error = why it was refused (the draft is then left as it was). */
    public record Outcome(TagSpec next, Result.Err<TagRender> error) {
        public boolean accepted() { return error == null; }
    }

    /**
     * @param current the player's draft, or the clan's stored spec when there is none (null = blank defaults)
     * @param preview the tag service's snapshot-only check
     */
    public static Outcome apply(TagSpec current, String field, String value, Function<TagSpec, Result<TagRender>> preview) {
        TagSpec cur = TagPolicy.normalize(current);
        TagSpec next = TagPolicy.normalize(switch (field) {
            case "texto" -> new TagSpec(value, cur.emoji(), cur.bracket(), cur.color(), cur.effect(), cur.nameColor());
            case "color" -> new TagSpec(cur.text(), cur.emoji(), cur.bracket(), value, cur.effect(), cur.nameColor());
            case "emoji" -> new TagSpec(cur.text(), value, cur.bracket(), cur.color(), cur.effect(), cur.nameColor());
            case "borde" -> new TagSpec(cur.text(), cur.emoji(), value, cur.color(), cur.effect(), cur.nameColor());
            case "efecto" -> new TagSpec(cur.text(), cur.emoji(), cur.bracket(), cur.color(), value, cur.nameColor());
            default -> new TagSpec(cur.text(), cur.emoji(), cur.bracket(), cur.color(), cur.effect(), value);
        });
        // refuse an edit that breaks a valid draft; when the draft was already broken (a catalogue item was disabled since),
        // accept other fields so the player can still fix it, but never accept bad letters
        if (preview.apply(next) instanceof Result.Err<TagRender> err
                && (field.equals("texto") || !(preview.apply(cur) instanceof Result.Err<TagRender>))) {
            return new Outcome(cur, err);
        }
        return new Outcome(next, null);
    }
}

/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.extension.tiktok.feedfilter;

import app.morphe.extension.tiktok.blockauthor.Reflect;
import app.morphe.extension.tiktok.settings.Settings;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client-side For You batch prioritizer for preferred hashtags.
 *
 * <p>TikTok generates recommendations server-side, so this keeps videos matching the user's
 * chosen hashtags as the majority (roughly 80–90% by default) of each incoming batch while
 * letting a controlled share of other videos through. If a batch contains no matching videos,
 * it is returned untouched so the feed never empties.
 */
public final class PreferredHashtagsFilter {
    static final String REASON = "PreferredHashtagsFilter";
    static final int DEFAULT_SHARE_PERCENT = 85;
    static final int MIN_SHARE_PERCENT = 50;
    static final int MAX_SHARE_PERCENT = 100;

    private static final Pattern SPLIT_PATTERN = Pattern.compile("[,;\\s]+");
    private static final Pattern HASHTAG_PATTERN = Pattern.compile("#([\\p{L}\\p{N}_]+)");

    private static final Object CACHE_LOCK = new Object();
    private static volatile CachedTags cachedTags;

    private static final class CachedTags {
        final String raw;
        final Set<String> tags;

        CachedTags(String raw, Set<String> tags) {
            this.raw = raw;
            this.tags = tags;
        }
    }

    private PreferredHashtagsFilter() {}

    static boolean isActive() {
        return Settings.PREFERRED_HASHTAGS_ENABLED.get() && !cachedTags().isEmpty();
    }

    /** Cache key fragment so changing hashtags or target share invalidates processed-list skip. */
    static String maskToken() {
        if (!Settings.PREFERRED_HASHTAGS_ENABLED.get()) return "";
        String raw = Settings.PREFERRED_HASHTAGS.get();
        if (raw == null || raw.trim().isEmpty()) return "";
        return "PreferredHashtags:" + clampPercent(Settings.PREFERRED_HASHTAGS_SHARE.get())
                + ":" + raw.trim().toLowerCase(Locale.ROOT);
    }

    static int clampPercent(int value) {
        return Math.max(MIN_SHARE_PERCENT, Math.min(MAX_SHARE_PERCENT, value));
    }

    /** Parses comma/semicolon/whitespace separated hashtags into lowercase names without '#'. */
    public static Set<String> parseTags(String raw) {
        if (raw == null) return Collections.emptySet();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Collections.emptySet();
        Set<String> result = new LinkedHashSet<>();
        for (String token : SPLIT_PATTERN.split(trimmed)) {
            String normalized = normalizeTag(token);
            if (!normalized.isEmpty()) result.add(normalized);
        }
        return result.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(result);
    }

    private static String normalizeTag(String token) {
        if (token == null) return "";
        String value = token.trim();
        while (value.startsWith("#")) value = value.substring(1);
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static Set<String> cachedTags() {
        String raw = Settings.PREFERRED_HASHTAGS.get();
        CachedTags current = cachedTags;
        if (current != null && Objects.equals(current.raw, raw)) return current.tags;
        synchronized (CACHE_LOCK) {
            current = cachedTags;
            if (current == null || !Objects.equals(current.raw, raw)) {
                current = new CachedTags(raw, parseTags(raw));
                cachedTags = current;
            }
            return current.tags;
        }
    }

    /** Validation message for the settings text dialog, or null when valid. */
    public static String problem(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        if (parseTags(raw).isEmpty()) {
            return app.morphe.extension.tiktok.settings.L10n.t(
                    "Enter at least one hashtag, separated by commas or spaces.");
        }
        return null;
    }

    /** Checks textExtra, challenge list, and caption #tags for any preferred hashtag. */
    public static boolean matchesAny(Object aweme, Set<String> preferred) {
        if (aweme == null || preferred == null || preferred.isEmpty()) return false;
        Object textExtra = Reflect.property(aweme, "getTextExtra", "textExtra");
        if (textExtra instanceof List<?>) {
            for (Object entry : (List<?>) textExtra) {
                if (entry == null) continue;
                String name = normalizeTag(Reflect.string(entry, "getHashtagName", "hashtagName"));
                if (!name.isEmpty() && preferred.contains(name)) return true;
            }
        }
        Object chaList = Reflect.property(aweme, "getChaList", "chaList");
        if (chaList instanceof List<?>) {
            for (Object challenge : (List<?>) chaList) {
                if (challenge == null) continue;
                String name = normalizeTag(Reflect.string(challenge, "getChaName", "chaName"));
                if (!name.isEmpty() && preferred.contains(name)) return true;
            }
        }
        String desc = Reflect.string(aweme, "getDesc", "desc");
        if (desc != null && desc.indexOf('#') >= 0) {
            Matcher matcher = HASHTAG_PATTERN.matcher(desc);
            while (matcher.find()) {
                String tag = matcher.group(1).toLowerCase(Locale.ROOT);
                if (preferred.contains(tag)) return true;
            }
        }
        return false;
    }

    /**
     * Applies the active preferred hashtag settings to a For You batch. Returns {@code items}
     * itself when inactive or unchanged.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static List prioritizeBatch(
            List items,
            FeedItemsFilter.AwemeExtractor extractor,
            FeedCapture.Batch capture
    ) {
        if (items == null || items.isEmpty() || !Settings.PREFERRED_HASHTAGS_ENABLED.get()) {
            return items;
        }
        Set<String> tags = cachedTags();
        if (tags.isEmpty()) return items;
        int percent = clampPercent(Settings.PREFERRED_HASHTAGS_SHARE.get());
        return prioritize(items, extractor, tags, percent, capture);
    }

    /**
     * Keeps all matching items and enough non-matching items so matching items make up roughly
     * {@code targetPercent}% of the returned batch, evenly interleaved. If no item matches,
     * returns {@code items} unchanged so the feed never stalls.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static List prioritize(
            List items,
            FeedItemsFilter.AwemeExtractor extractor,
            Set<String> tags,
            int targetPercent,
            FeedCapture.Batch capture
    ) {
        if (items == null || items.isEmpty() || tags == null || tags.isEmpty()) return items;
        int percent = clampPercent(targetPercent);
        List matching = new ArrayList(items.size());
        List others = new ArrayList();
        List nonVideos = new ArrayList();
        for (Object container : items) {
            Aweme item = extractor.extract(container);
            if (item == null) {
                nonVideos.add(container);
                continue;
            }
            if (matchesAny(item, tags)) matching.add(container);
            else others.add(container);
        }
        if (matching.isEmpty()) return items;
        int maxOthers = percent >= 100
                ? 0
                : (int) Math.floor(matching.size() * (100.0 - percent) / percent);
        int keepOthers = Math.min(others.size(), Math.max(0, maxOthers));
        if (capture != null && keepOthers < others.size()) {
            for (int i = keepOthers; i < others.size(); i++) {
                Aweme dropped = extractor.extract(others.get(i));
                if (dropped != null) capture.hidden(dropped, REASON);
            }
        }
        List result = new ArrayList(matching.size() + keepOthers + nonVideos.size());
        // Interleave allowed non-matching items evenly among preferred hashtag videos.
        if (keepOthers == 0) {
            result.addAll(matching);
        } else {
            double step = (double) matching.size() / keepOthers;
            int otherIndex = 0;
            for (int i = 0; i < matching.size(); i++) {
                result.add(matching.get(i));
                if (otherIndex < keepOthers && (i + 1) >= Math.round((otherIndex + 1) * step)) {
                    result.add(others.get(otherIndex++));
                }
            }
            while (otherIndex < keepOthers) result.add(others.get(otherIndex++));
        }
        result.addAll(nonVideos);
        if (result.equals(items)) return items;
        return result;
    }
}

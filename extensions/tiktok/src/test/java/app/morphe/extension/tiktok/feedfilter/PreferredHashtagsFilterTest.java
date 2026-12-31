/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.extension.tiktok.feedfilter;

import static org.junit.Assert.*;

import com.ss.android.ugc.aweme.feed.model.Aweme;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class PreferredHashtagsFilterTest {
    private static final class TagEntry {
        final String hashtagName;
        TagEntry(String hashtagName) { this.hashtagName = hashtagName; }
    }

    private static final class ChallengeEntry {
        final String chaName;
        ChallengeEntry(String chaName) { this.chaName = chaName; }
    }

    private static final class FakeAweme extends Aweme {
        final String desc;
        final List<TagEntry> textExtra;
        final List<ChallengeEntry> chaList;

        FakeAweme(String desc, List<TagEntry> textExtra, List<ChallengeEntry> chaList) {
            this.desc = desc;
            this.textExtra = textExtra;
            this.chaList = chaList;
        }

        public String getDesc() { return desc; }
        public List<TagEntry> getTextExtra() { return textExtra; }
        public List<ChallengeEntry> getChaList() { return chaList; }
    }

    @Test public void parsesMixedSeparatorsAndUnicodeTags() {
        Set<String> tags = PreferredHashtagsFilter.parseTags(" #Cars, ##эдиты;  MUSIC\n#cars ");
        assertEquals(Set.of("cars", "эдиты", "music"), tags);
        assertTrue(PreferredHashtagsFilter.parseTags(" , # ").isEmpty());
        assertNotNull(PreferredHashtagsFilter.problem(" , # "));
        assertNull(PreferredHashtagsFilter.problem(""));
        assertNull(PreferredHashtagsFilter.problem("#edits, #cars"));
    }

    @Test public void matchesCaptionTextExtraAndChallenges() {
        Set<String> tags = PreferredHashtagsFilter.parseTags("#эдит, #drift");
        assertTrue(PreferredHashtagsFilter.matchesAny(new FakeAweme("ночной #Эдит дня", null, null), tags));
        assertTrue(PreferredHashtagsFilter.matchesAny(
                new FakeAweme("plain", List.of(new TagEntry("Drift")), null), tags));
        assertTrue(PreferredHashtagsFilter.matchesAny(
                new FakeAweme("plain", null, List.of(new ChallengeEntry("#эдит"))), tags));
        assertFalse(PreferredHashtagsFilter.matchesAny(new FakeAweme("cooking video #food", null, null), tags));
    }

    @Test public void prioritizesMatchingVideosAroundConfiguredShare() {
        Set<String> tags = PreferredHashtagsFilter.parseTags("#cars");
        List<Object> batch = new ArrayList<>();
        for (int i = 0; i < 10; i++) batch.add(new FakeAweme("car #" + i + " #cars", null, null));
        for (int i = 0; i < 10; i++) batch.add(new FakeAweme("other #" + i + " #cats", null, null));

        List<?> result85 = PreferredHashtagsFilter.prioritize(
                batch, item -> item instanceof Aweme ? (Aweme) item : null, tags, 85, null);
        // 10 matching at 85% allows floor(10 * 15 / 85) = 1 non-matching -> 10/11 (~90.9%).
        assertEquals(11, result85.size());

        List<?> result80 = PreferredHashtagsFilter.prioritize(
                batch, item -> item instanceof Aweme ? (Aweme) item : null, tags, 80, null);
        // 10 matching at 80% allows floor(10 * 20 / 80) = 2 non-matching -> 10/12 (~83.3%).
        assertEquals(12, result80.size());

        List<?> result100 = PreferredHashtagsFilter.prioritize(
                batch, item -> item instanceof Aweme ? (Aweme) item : null, tags, 100, null);
        assertEquals(10, result100.size());
    }

    @Test public void leavesBatchUntouchedWhenNothingMatches() {
        Set<String> tags = PreferredHashtagsFilter.parseTags("#cars");
        List<Object> batch = Arrays.asList(
                new FakeAweme("video 1 #food", null, null),
                new FakeAweme("video 2 #travel", null, null));
        List<?> result = PreferredHashtagsFilter.prioritize(
                batch, item -> item instanceof Aweme ? (Aweme) item : null, tags, 85, null);
        assertSame(batch, result);
    }

    @Test public void preservesNonVideoEntries() {
        Set<String> tags = PreferredHashtagsFilter.parseTags("#cars");
        Object card = new Object();
        List<Object> batch = Arrays.asList(
                new FakeAweme("car #cars", null, null),
                new FakeAweme("other #food", null, null),
                card);
        List<?> result = PreferredHashtagsFilter.prioritize(
                batch, item -> item instanceof Aweme ? (Aweme) item : null, tags, 100, null);
        assertEquals(2, result.size());
        assertTrue(result.contains(card));
        assertSame(Collections.emptySet(), PreferredHashtagsFilter.parseTags(null));
    }
}

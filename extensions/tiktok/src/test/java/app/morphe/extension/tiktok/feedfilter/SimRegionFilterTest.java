package app.morphe.extension.tiktok.feedfilter;

import static org.junit.Assert.*;
import app.morphe.extension.tiktok.SettingsContextRule;
import app.morphe.extension.tiktok.settings.Settings;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.aweme.feed.model.FeedItemList;
import java.util.ArrayList;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SimRegionFilterTest {
    @Rule public final SettingsContextRule context = new SettingsContextRule();
    public static class Video extends Aweme {
        private final String country;
        Video(String country) { this.country = country; }
        public String getRegion() { return country; }
        public String getAid() { return "test-" + System.identityHashCode(this); }
        public boolean isAd() { return false; }
        public boolean isSoftAd() { return false; }
        public com.ss.android.ugc.aweme.feed.model.AwemeRawAd getAwemeRawAd() { return null; }
        public int getAwemeType() { return 0; }
        public java.util.List getBanners() { return null; }
        public void setBanners(java.util.List banners) { }
        public String getShareUrl() { return null; }
        public String getDesc() { return desc; }
        private String desc = "";
        Video withDesc(String text) { this.desc = text; return this; }
    }
    @Before public void setup() {
        Settings.SIM_SPOOF.save(true); Settings.SIM_SPOOF_ISO.save("ua"); Settings.FORCE_SIM_REGION.save(true);
        Settings.PREFERRED_HASHTAGS_ENABLED.save(false); Settings.PREFERRED_HASHTAGS.save("");
    }
    @Test public void matchesTheChosenSimCountryAndRejectsMissingOrDifferentCountries() {
        SimRegionFilter filter = new SimRegionFilter();
        assertTrue(filter.getEnabled());
        assertFalse(filter.getFiltered(new Video("UA")));
        assertFalse(filter.getFiltered(new Video(" ua ")));
        assertTrue(filter.getFiltered(new Video("US")));
        assertTrue(filter.getFiltered(new Video(null)));
        assertTrue(filter.getFiltered(new Video("")));
        Settings.SIM_SPOOF.save(false); assertFalse(filter.getEnabled());
    }
    @Test public void aForYouBatchCannotKeepForeignVideosThroughTheFallback() {
        FeedItemList batch = new FeedItemList();
        batch.items = new ArrayList<>(List.of(new Video("US"), new Video("DE")));
        FeedItemsFilter.filter(batch);
        assertTrue(batch.items.isEmpty());
        Video local = new Video("UA");
        batch = new FeedItemList(); batch.items = new ArrayList<>(List.of(new Video("US"), local));
        FeedItemsFilter.filter(batch);
        assertEquals(List.of(local), batch.items);
    }
    @Test public void preferredHashtagsWorkStrictlyInsideTheForcedRegion() {
        Settings.PREFERRED_HASHTAGS_ENABLED.save(true);
        Settings.PREFERRED_HASHTAGS.save("#cars");
        Settings.PREFERRED_HASHTAGS_SHARE.save(100);
        Video foreignMatch = new Video("US").withDesc("#cars");
        Video localMatch = new Video("UA").withDesc("#cars");
        Video localOther = new Video("UA").withDesc("#food");
        FeedItemList batch = new FeedItemList();
        batch.items = new ArrayList<>(List.of(foreignMatch, localOther, localMatch));
        FeedItemsFilter.filter(batch);
        assertEquals(List.of(localMatch), batch.items);
    }
    @Test public void regionSpoofKeepsSimSpoofedOnLoginAndHonorsForceSimRegion() {
        Settings.REGION_SPOOF.save(true);
        Settings.REGION_REQUEST_SPOOF.save(true);
        Settings.SIM_SPOOF_FEED_REAL.save(true);
        Settings.FORCE_SIM_REGION.save(true);
        app.morphe.extension.tiktok.spoof.region.RegionSpoof.requestPath("/aweme/v1/feed/");
        assertEquals("UA", app.morphe.extension.tiktok.spoof.region.RegionSpoof.country("ZZ").toUpperCase(java.util.Locale.ROOT));
        app.morphe.extension.tiktok.spoof.region.RegionSpoof.requestDone();
        Settings.FORCE_SIM_REGION.save(false);
        app.morphe.extension.tiktok.spoof.region.RegionSpoof.requestPath("/aweme/v1/feed/");
        assertEquals("ZZ", app.morphe.extension.tiktok.spoof.region.RegionSpoof.country("ZZ"));
        app.morphe.extension.tiktok.spoof.region.RegionSpoof.requestDone();
    }
}

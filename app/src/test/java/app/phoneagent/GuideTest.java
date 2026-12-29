package app.phoneagent;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

public class GuideTest {
    private static Set<String> set(String... s) { return new HashSet<String>(Arrays.asList(s)); }

    @Test public void twoSetupPagesWithTheSameButtonsAreDifferentPages() {
        // Only Next, Skip and Back are shared: that's a new page, not a scroll.
        assertFalse(Guide.sameLabels(set("Welcome to Clock", "Next", "Skip", "Back"), set("Choose your alarm sound", "Next", "Skip", "Back")));
    }

    @Test public void aScrolledPageIsTheSamePage() {
        assertTrue(Guide.sameLabels(set("Display", "Brightness", "Dark theme", "Font size", "Screen timeout"),
                set("Brightness", "Dark theme", "Font size", "Screen timeout", "Colors")));
    }
}

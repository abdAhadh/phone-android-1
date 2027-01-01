package app.phoneagent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Acting before the sentence ends, and noticing when it has ended, without cutting a natural pause short. */
public class SpeechRulesTest {
    @Test public void theRunStartsOnTheFirstTwoWords() {
        assertFalse(SpeechRules.startNow(""));
        assertFalse(SpeechRules.startNow("hey"));
        assertTrue(SpeechRules.startNow("hey can"));
        assertTrue(SpeechRules.startNow("open spotify"));
    }

    @Test public void twoMoreWordsAreEnoughToLookAgain() {
        // The Dec 31 case: a lead-in, the AI said wait, then only two more words came. v0.9 waited 20 s.
        assertTrue(SpeechRules.lookAgain("hey can you", "hey can you open spotify", 300, 600));
        // One new word is enough too.
        assertTrue(SpeechRules.lookAgain("can you open", "can you open whatsapp", 260, 260));
    }

    @Test public void wordsStillComingAreBatchedButNotForLong() {
        assertFalse(SpeechRules.lookAgain("can you", "can you open", 60, 60));
        assertTrue(SpeechRules.lookAgain("can you", "can you open the", 60, 470));
    }

    @Test public void nothingNewMeansNoNewLook() {
        assertFalse(SpeechRules.lookAgain("open the camera", "open the camera", 5000, 5000));
        assertFalse(SpeechRules.lookAgain("open the camera", "Open the camera.", 5000, 5000));
        assertFalse(SpeechRules.lookAgain("", "", 5000, 5000));
    }

    @Test public void aNaturalPauseDoesNotEndTheRequest() {
        // "set a timer for ... ten minutes": a pause of 1.5 s after an unfinished phrase.
        assertNull(SpeechRules.ended("set a timer for", true, true, 1500, 1500));
        assertNull(SpeechRules.ended("set a timer for", true, true, 2200, 2200));
        // A one second breath after a finished-sounding phrase doesn't end it either.
        assertNull(SpeechRules.ended("open spotify", false, true, 1000, 1000));
        // Words still changing: never over, however long the loudness says quiet.
        assertNull(SpeechRules.ended("open spotify and play", true, false, 9000, 400));
    }

    @Test public void theEndIsNoticedEvenWhenLoudnessNeverWorks() {
        // A quiet voice that never passed the loudness bar: the words alone end it within 2.5 s.
        assertEquals("words stayed the same", SpeechRules.ended("open spotify and play some lofi", false, false, 0, 1900));
        // Steady room noise: always "loud", but the words stopped changing.
        assertEquals("words stayed the same", SpeechRules.ended("call mom", false, true, 0, 1900));
        // The usual case: quiet after speech.
        assertEquals("quiet after speech", SpeechRules.ended("open the camera", false, true, 1500, 1500));
        // Unfinished words get longer, but not forever.
        assertNotNull(SpeechRules.ended("send a message to", true, false, 0, 3100));
    }

    @Test public void nothingSaidNeverEnds() {
        assertNull(SpeechRules.ended("", false, true, 9000, 9000));
    }

    @Test public void steadyNoiseIsLearntButSpeechHardlyMovesTheFloor() {
        int floor = 300;
        // Ten seconds of a loud fan (peaks of 4000, pieces every 50 ms).
        for (int i = 0; i < 200; i++) floor = SpeechRules.noiseFloor(floor, 4000, Math.max(1800, floor * 3));
        assertTrue("fan learnt: " + floor, floor * 3 >= 4000);
        // Two seconds of speech in a quiet room.
        int quiet = 300;
        for (int i = 0; i < 40; i++) quiet = SpeechRules.noiseFloor(quiet, 6000, Math.max(1800, quiet * 3));
        assertTrue("speech kept the bar: " + quiet, Math.max(1800, quiet * 3) < 6000);
    }

    @Test public void aLongSentenceWithNoPauseStaysLoud() {
        // The Dec 31 clip: speech with no gap, loud syllables and soft ones, for 11 s.
        int floor = 600, loudest = 0; boolean quietSeen = false;
        int[] peaks = {20000, 9000, 4000, 15000, 3000, 12000, 5000, 18000};
        for (int i = 0; i < 110; i++) {
            int p = peaks[i % peaks.length];
            int bar = SpeechRules.bar(floor, loudest);
            if (p > bar && p > loudest) loudest = p;
            floor = SpeechRules.noiseFloor(floor, p, bar);
            if (i > 20 && SpeechRules.bar(floor, loudest) >= 12000) quietSeen = true;
        }
        assertFalse("the bar climbed to the speech: floor " + floor, quietSeen);
    }

    @Test public void quietDoesNotEndItWhileWordsStillCome() {
        assertNull(SpeechRules.ended("set an alarm for tomorrow", false, true, 3000, 300));
        assertEquals("quiet after speech", SpeechRules.ended("set an alarm for tomorrow", false, true, 1500, 800));
    }

    @Test public void aFinishedSentenceEndsSooner() {
        // "...at 7:00." with the voice quiet for 1.1 s and the words still for 0.5 s: over.
        assertEquals("quiet after speech", SpeechRules.ended("set an alarm for tomorrow at 7:00.", false, true, 1100, 500));
        // The same without the full stop waits the usual time.
        assertNull(SpeechRules.ended("set an alarm for tomorrow at 7:00", false, true, 1100, 500));
        // A full stop while the voice is still loud ("tomorrow morning." then "at") doesn't end it.
        assertNull(SpeechRules.ended("set an alarm for tomorrow morning.", false, true, 200, 500));
        // A full stop after words that sound cut off waits the longer time.
        assertNull(SpeechRules.ended("can you open the.", true, true, 1100, 500));
    }
}

package com.anthropic.claudecode.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The {@code spinnerVerbs} object the Claude Terminal is given ({@link SpinnerVerbs#settingsJson}).
 *
 * <p>Some category words are CLI built-ins (the six still-live deprecated verbs and expansion pack
 * three) and some are not (the deprecated verbs the CLI has dropped). Append can only add, so the
 * object appends while every built-in is wanted, and replaces the list once a box takes built-ins
 * away.
 */
class SpinnerVerbsSettingsTest {

    private static final SpinnerVerbs.UserVerbs NO_USER_VERBS = new SpinnerVerbs.UserVerbs("", List.of());

    private final PreferenceStore prefs = new PreferenceStore();

    /** The plugin's defaults: every box on except dank and vibecoder. */
    @BeforeEach
    void defaults() {
        prefs.setValue(Constants.PREF_SPINNER_DEPRECATED, true);
        prefs.setValue(Constants.PREF_SPINNER_PACK_ONE, true);
        prefs.setValue(Constants.PREF_SPINNER_PACK_TWO, true);
        prefs.setValue(Constants.PREF_SPINNER_PACK_THREE, true);
        prefs.setValue(Constants.PREF_SPINNER_DANK, false);
        prefs.setValue(Constants.PREF_SPINNER_VIBECODER, false);
    }

    private JsonObject settings(SpinnerVerbs.UserVerbs user) {
        return SpinnerVerbs.settingsJson(prefs, user);
    }

    private static List<String> verbs(JsonObject o) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("verbs")) out.add(e.getAsString());
        return out;
    }

    @Test
    void defaultsAppendTheWordsTheCliNoLongerHas() {
        JsonObject o = settings(NO_USER_VERBS);
        assertEquals("append", o.get("mode").getAsString());
        List<String> v = verbs(o);
        for (String w : List.of("Canoodling", "Channelling", "Musing", "Philosophising", "Unravelling")) {
            assertTrue(v.contains(w), w + " is no longer a CLI built-in, so it has to be appended");
        }
        List<String> packOne = new ArrayList<>(SpinnerVerbs.PACK_ONE);
        packOne.removeAll(SpinnerVerbs.PACK_ONE_BUILT_INS);
        assertTrue(v.containsAll(packOne));
        assertTrue(v.containsAll(SpinnerVerbs.PACK_TWO));
    }

    @Test
    void appendNeverRepeatsABuiltIn() {
        List<String> v = verbs(settings(NO_USER_VERBS));
        for (String w : List.of("Accomplishing", "Processing", "Kerfuffling", "Onioning", "Philosophizing",
                "Polishing", "Unraveling", "Transmogrifying")) {
            assertFalse(v.contains(w), w + " is already in the CLI's list; appending it would double it");
        }
    }

    @Test
    void packThreeOffReplacesTheList() {
        prefs.setValue(Constants.PREF_SPINNER_PACK_THREE, false);
        JsonObject o = settings(NO_USER_VERBS);
        assertEquals("replace", o.get("mode").getAsString());
        List<String> v = verbs(o);
        assertTrue(v.containsAll(SpinnerVerbs.UNCLAIMED));
        assertTrue(v.containsAll(SpinnerVerbs.DEPRECATED), "deprecated is still ticked");
        for (String w : SpinnerVerbs.PACK_THREE) assertFalse(v.contains(w), w + " is unticked");
    }

    @Test
    void deprecatedOffReplacesTheListWithPackThreeKept() {
        prefs.setValue(Constants.PREF_SPINNER_DEPRECATED, false);
        JsonObject o = settings(NO_USER_VERBS);
        assertEquals("replace", o.get("mode").getAsString());
        List<String> v = verbs(o);
        for (String w : SpinnerVerbs.DEPRECATED) assertFalse(v.contains(w), w + " is unticked");
        assertTrue(v.containsAll(SpinnerVerbs.PACK_THREE));
        assertTrue(v.containsAll(SpinnerVerbs.UNCLAIMED));
    }

    @Test
    void noWordIsListedTwice() {
        prefs.setValue(Constants.PREF_SPINNER_PACK_THREE, false);
        List<String> v = verbs(settings(NO_USER_VERBS));
        assertEquals(v.size(), new java.util.HashSet<>(v).size());
    }

    @Test
    void theUsersOwnReplaceGetsOnlyTheTickedPacks() {
        JsonObject o = settings(new SpinnerVerbs.UserVerbs("replace", List.of("Mine")));
        assertEquals("replace", o.get("mode").getAsString());
        List<String> v = verbs(o);
        assertTrue(v.containsAll(SpinnerVerbs.PACK_THREE));
        assertFalse(v.contains("Mine"), "the user's words reach the CLI through the settings merge");
        assertFalse(v.containsAll(SpinnerVerbs.UNCLAIMED));
    }
}

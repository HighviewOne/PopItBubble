package com.popitbubble

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class SettingsTest {

    @Before
    fun setUp() {
        Prefs.init(InstrumentationRegistry.getInstrumentation().targetContext)
        Prefs.soundEnabled = true
        Prefs.hapticEnabled = true
    }

    /** The label must be the switch's own text, or TalkBack reads only "switch, on". */
    @Test
    fun switches_carry_their_labels_and_toggle_their_settings() {
        ActivityScenario.launch(SettingsActivity::class.java).use {
            onView(withId(R.id.switchSound)).check(matches(withText(containsString("Pop sounds")))).perform(click())
            assertFalse(Prefs.soundEnabled)
            assertTrue(Prefs.hapticEnabled)

            onView(withId(R.id.switchHaptic)).check(matches(withText(containsString("Haptic feedback")))).perform(click())
            assertFalse(Prefs.hapticEnabled)
        }
        Prefs.soundEnabled = true
        Prefs.hapticEnabled = true
    }
}

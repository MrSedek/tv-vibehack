package com.gathin.tvcompanion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupTest {
    @Test fun aNewPhoneStartsWithTheTvList() =
        assertEquals(SetupStep.FIND, Setup.from(paired = false, finished = false, allowed = false))
    @Test fun withoutBothPairingsItStartsThereAgain() =
        assertEquals(SetupStep.FIND, Setup.from(paired = false, finished = true, allowed = true))

    // Paired at the bridge step, then the activity was made again before the background step was through.
    @Test fun pairedButNotThroughTheLastStepComesBackToIt() =
        assertEquals(SetupStep.BACKGROUND, Setup.from(paired = true, finished = false, allowed = false))
    @Test fun throughTheLastStepOpensTheTabsWhateverWasAllowed() =
        assertNull(Setup.from(paired = true, finished = true, allowed = false))
    @Test fun everythingAllowedLeavesNothingToDoThere() =
        assertNull(Setup.from(paired = true, finished = false, allowed = true))
}

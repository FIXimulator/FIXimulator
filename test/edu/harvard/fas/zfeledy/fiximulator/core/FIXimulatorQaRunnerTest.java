package edu.harvard.fas.zfeledy.fiximulator.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class FIXimulatorQaRunnerTest {
    @Test
    public void loadsDseAndCseProfilesWithoutStartingSwingOrBindingPorts() {
        new FIXimulator("config/FIXimulator_DSE_FIX50SP1.cfg");
        assertNotNull(FIXimulator.getApplication());
        assertNotNull(FIXimulator.getApplication().getMatchingEngine());

        new FIXimulator("config/FIXimulator_CSE_FIX50SP2.cfg");
        assertNotNull(FIXimulator.getApplication());
        assertNotNull(FIXimulator.getApplication().getMatchingEngine());
    }

    @Test(expected = IllegalStateException.class)
    public void reportsMissingConfigurationInsteadOfExitingSuccessfully() {
        new FIXimulator("config/not-a-profile.cfg");
    }
}

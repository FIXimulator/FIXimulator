package edu.harvard.fas.zfeledy.fiximulator.core;

public final class FIXimulatorQaRunner {
    private FIXimulatorQaRunner() {
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length > 1) {
            throw new IllegalArgumentException("Expected zero or one session config path");
        }
        String configurationPath = args.length == 0
                ? "config/FIXimulator.cfg" : args[0];
        FIXimulator simulator = new FIXimulator(configurationPath);
        Runtime.getRuntime().addShutdownHook(
                new Thread(simulator::stop, "FIXimulator-QA-shutdown"));
        simulator.start();
        Thread.currentThread().join();
    }
}

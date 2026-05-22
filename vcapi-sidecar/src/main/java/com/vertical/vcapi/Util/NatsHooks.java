package com.vertical.vcapi.Util;

import java.util.logging.Logger;
import java.util.logging.Level;
import io.nats.NatsServerRunner;
import io.nats.NatsServerRunnerOptions;
import io.nats.NatsServerRunnerOptionsImpl;
import io.nats.NatsServerRunner.Builder;
import io.nats.NatsRunnerUtils;
import io.nats.NatsRunnerUtils.*;
import io.nats.DebugLevel;
import io.nats.LoggingOutput;
import io.nats.ConsoleOutput;
import io.nats.Output;

/**
 * NatsHooks - Helper functions for NATS that don't belong elsewhere.
 * 
 * This is where glue logic exists between NATS and the sidecar,
 * primarily for logging and tracing.
 */
public class NatsHooks {

    /**
     * Method to set any defaults for the NatsRunner we will be creating.
     * The intent is to call methods off NatsRunnerUtils which will be
     * automatically incorporated when the instance is started.
     */
    public static void setRunnerDefaults() {
        NatsRunnerUtils.setDefaultOutputLevel(Level.INFO);   // We want good logs
    }

    /**
     * Generate an Output interface based on the NatsServerRunner's logger
     * and return it.
     * @return Output object for logger
     */
    public static Output getLoggingOutput() {
        return new LoggingOutput(Logger.getLogger("io.nats.NatsServerRunner"));
    }

    /**
     * Check the logging adapter bridge(s).
     *
     * Call this if you aren't getting logs from NATS. This checks the JUL-to-Slf4j bridge
     * after the bridge is created in LoggerUtil.Init().
     *
     * This method is located here because this is the only native class
     * that uses java.util.logging, which we need.
     *
     * @param msg Random message to include with the test trace
     */
    public static void checkJulBridge(String msg) {
        java.util.logging.Logger julProbe = java.util.logging.Logger.getLogger("NatsRunner");
        julProbe.finest("JUL Probe: " + msg);
    }

}

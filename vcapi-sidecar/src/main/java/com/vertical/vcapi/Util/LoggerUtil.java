package com.vertical.vcapi.Util;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;

import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

/**
 * Utility Logger Class
 *
 * Important! We use both "parameterized logging" and "fluent logging"
 * to ensure that minimal work is done for disabled logs. Refer to the
 * README.md in the main project folder for details.
 *
 * The sidecar uses Logback due to its speed and simplicity. Log sinks
 * will be one of the following:
 *  - Local file, with rotation and compression (default)
 *  - External trace service, but not rsyslogd
 *
 * We don't use logger hierarchies, so each logger starts with
 * a default level, defined along with its logger in its source
 * file. It can use the String LoggerUtil.DEFAULT_LEVEL if it wants to use
 * the build-time value.
 */
public class LoggerUtil {

    public static final String DEFAULT_LEVEL = "INFO";

    /**
     * Create the java.util.logging bridge, used by NATS and possibly others
     * 
     * Can do other static initialization here, like loading and initializaing
     * logging levels for classes from a file or other import.
     */
    public static void Init() {
        // 1. Remove existing handlers from the root JUL logger
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        
        // 2. Install the SLF4J bridge
        SLF4JBridgeHandler.install();
    }

    /**
     * Get the logger for a class, or create one
     * @param name The name of the class to obtain the Logger
     */
    public static Logger getLogger(String name) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger logger = context.getLogger(name);
        return logger;
    }

    /**
     * Safely set an arbitrary level for any class or package name.
     * @param name The package or class name (e.g., "com.vertical.vcapi")
     * @param levelStr The level (e.g., "DEBUG", "TRACE", "INFO")
     */
    public static void setLevel(String name, String levelStr) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger logger = context.getLogger(name);
        logger.setLevel(Level.toLevel(levelStr.toUpperCase(), Level.INFO));
    }

    /**
     * Set the log level for the Root. This becomes the default
     * logging level for all classes unless overridden.
     *
     * @param levelStr String level to use for ROOT
     */
    public static void setRootLevel(String levelStr) {
        // The Root logger is named "ROOT" in Logback
        setLevel(org.slf4j.Logger.ROOT_LOGGER_NAME, levelStr);
    }

    /**
     * Get the current log level for a class. If the class does not have
     * a specific level assigned, the hierarchy is searched for the
     * effective level being used.
     *
     * @param name The package or class name (e.g., "com.vertical.vcapi")
     * @retval Returns the level as a String
     */
    public static String getLevel(String name) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger logger = context.getLogger(name);
        Level level = logger.getLevel();
        if (level != null)
            return level.toString();
        else
            return logger.getEffectiveLevel().toString();
    }
}

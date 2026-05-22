package com.vertical.vcapi.Util;

import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LoggerMaskLayout - Logback logger custom pattern for masking sensitive information
 *
 * This gets referenced in the logback.xml configuration as the override
 * layout class for the encoder.
 */
public class LoggerMaskLayout extends PatternLayout {
    // What gets logged instead of the sensitive data
    private static final String MASK = "[REDACTED]";
    // Define the regex pattern for sensitive keywords and their data; adjust as necessary
    private static final Pattern SENSITIVE_DATA = Pattern.compile(
        "(auth|password|token)=\\S+", // Regex for specific keywords, adjust as necessary
        Pattern.CASE_INSENSITIVE
    );

    @Override
    public String doLayout(ILoggingEvent event) {
        String message = super.doLayout(event);
        if (message == null) return null;

        Matcher matcher = SENSITIVE_DATA.matcher(message);
        if (matcher.find()) {
            // Replace the sensitive parts while keeping the labels
            return matcher.replaceAll(mr -> {
                String group = mr.group();
                if (group.contains("=")) {
                    return group.substring(0, group.indexOf("=") + 1) + MASK;
                }
                return MASK;
            });
        }
        return message;
    }
}
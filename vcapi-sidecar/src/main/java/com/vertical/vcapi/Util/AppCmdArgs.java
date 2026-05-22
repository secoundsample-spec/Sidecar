package com.vertical.vcapi.Util;

import java.util.HashMap;
import java.util.Map;

/**
 * Helper class to parse and store the generic application arguments and parameters.
 * Parameters are passed as "key=value" command line arguments and 
 * stored as key-value pairs. The last value given for any key wins.
 * 
 * How to use:
 *  - main() calls parseCommandArguments() with the "args" String array. This
 *    initializes the HashMap with any parameters provided
 *  - Any other parameters (environment, etc.) can be added with AppCmdArgs.put().
 *  - Always use AppCmdArgs.getOrDefault() or expect AppCmdArgs.get() exceptions!
 */
public class AppCmdArgs {
    private static final Map<String, String> argsMap = new HashMap<>();

    public static void parseCommandArguments(String[] args) {
        for (String arg : args) {
            // Split only on the first "=" to allow values to contain "=" (like Base64)
            String[] parts = arg.split("=", 2);
            
            if (parts.length == 2) {
                AppCmdArgs.put(parts[0], parts[1]);
            } else {
                // Handle flags without values (e.g., --debug)
                AppCmdArgs.put(parts[0], "true");
            }
        }
    }

    // Store a single key-value pair
    public static void put(String key, String value) {
        argsMap.put(key, value);
    }

    // Lookup a value by key
    public static String get(String key) {
        return argsMap.get(key);
    }

    // Lookup with a default value (prevents NullPointerExceptions)
    public static String getOrDefault(String key, String defaultValue) {
        return argsMap.getOrDefault(key, defaultValue);
    }

    // Check if a flag exists
    public static boolean has(String key) {
        return argsMap.containsKey(key);
    }
}
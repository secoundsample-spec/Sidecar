package com.vertical.vcapi.Util;

import org.slf4j.Logger;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import com.vertical.vcapi.Util.LoggerUtil;
import com.vertical.vcapi.Util.NativeLoader.NatsAssets;
import com.vertical.vcapi.SidecarMain;
/**
 * NativeLoader - Helper to load the Mizutech native codec libraries
 *
 */
public class NativeLoader {
    private static final String thisClassStr = NativeLoader.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    private static final String OS = System.getProperty("os.name").toLowerCase();

    private static Boolean  initialized = false;
    private static final Path outDirectory = Paths.get(System.getProperty("java.io.tmpdir"), "vcapi-sidecar");

    private static void initialize() {
        if (!initialized) {
            LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
            logger.atDebug().log("NativeLoader.initialize()");

            // Set up the target directory
            try {
                if (!Files.exists(outDirectory)) {
                    logger.atInfo().log("Creating sidecar_natives directory '{}'", outDirectory.toString());
                    Files.createDirectories(outDirectory);
                }
                else {
                    logger.atDebug().log("Using existing sidecar natives directory '{}'", outDirectory.toString());
                }
            } catch (IOException e) {
                logger.atError().log("Unable to set up temporary directory, NATS and native codecs are broken!");
            }
            initialized = true;
        }
    }

    /**
     * Load native codec libraries
     */
    // Native codec library files
    private static final List<String> DLLS = Arrays.asList( "mediaench2x64.dll", "mediaenchx64.dll" );

    public static void LoadNativeCodecs() {

        initialize();

        // 1. Only run on Windows
        if (!OS.contains("win")) {
            logger.atDebug().log("LoadNativeCodecs(): Not running on Windows; nothing to load...");
            return;
        }

        logger.atInfo().log("Due to warnings on Windows, native codec loading has been disabled.");

        if (!OS.contains("win")) {
            logger.atDebug().log("LoadNativeCodecs(): Checking DLLs for Windows...");

            try {
                // 2. Do all DLLs in the list
                for (String dll : DLLS) {
                    Path targetPath = outDirectory.resolve(dll);

                    // 3. Always extract in case of update
                    String jarPath = "/natives/win32-x86-64/" + dll;
                    try (InputStream in = NativeLoader.class.getResourceAsStream(jarPath)) {
                        if (in == null) throw new FileNotFoundException("DLL not found in JAR: " + dll);
                        Files.copy(in, targetPath, StandardCopyOption.REPLACE_EXISTING);
                        logger.atInfo().log("Copied: '{}' to '{}'", jarPath, targetPath.toString());
                    } catch (IOException e) { logger.atWarn().log("Exception copying DLL {} to {}, audio may be impacted. {}", jarPath, targetPath.toString(), e.getMessage()); }

                    // 4. Load it up
                    try {
                        System.loadLibrary(dll);
                        logger.atInfo().log("Native library {} loaded.", dll);
                    } catch (Exception e) { logger.atWarn().log("Exception loading DLL {}, audio may be impacted. {}", dll, e.getMessage()); }
                }

            } catch (Exception e) {
                logger.atWarn().log("Unable to load native codec libraries; simple codec support only.");
            }
        }
    }

    /**
     * Helper method to filter the NATS configuration file template stored in the JAR.
     *
     * Currently, only "${WS_PORT}" is replaced, with WebSocketsPort
     *
     * Returns a String to the target path for the filtered config file, null on error.
     */
    private static String NatsConfigurationFilter(int WebSocketsPort, String templatePath, Path outputPath) {
        String outputPathStr = outputPath.toString();
        String templateContent = "";
        final String templatePathStr = templatePath.toString();

        try (InputStream in = NativeLoader.class.getResourceAsStream(templatePathStr)) {
            if (in == null) throw new FileNotFoundException(templatePathStr + " not found in JAR");
            templateContent = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String modifiedContent = templateContent.replace("${WS_PORT}", String.valueOf(WebSocketsPort));
            Files.writeString(outputPath, modifiedContent, StandardCharsets.UTF_8);
            logger.atInfo().log("Filtered '{}' to '{}", templatePathStr, outputPathStr);
        } catch (Exception e) { 
            logger.atError().log(
                "Exception filtering NATS config {} to {}, NATS is broken! {}", 
                templatePathStr, outputPathStr, e.getMessage());
            outputPathStr = null;
        }
        return outputPathStr;
    }

    // Used to pass back information the NATS runner will need
    public record NatsAssets(String imagePath, String configPath) {}

    /**
     * Load the appropriate NATS Server image from our JAR, and return the
     * NatsAssets record pointing to the image and config file.
     * Returns null if the image isn't found or fails to load.
     *
     * The NATS artifact names are pulled from well-known properties included
     * with the build:
     *  nats.version:                   x.y.z for NATS version in use
     *  nats.executable.name.windows:   Typically nats-server-x.y.z.exe
     *  nats.executable.name.linux:     Typically nats-server-x.y.z
     *  nats.config:                    Typically nats.conf
     *
     * @return Record containing path to executable and config files.
     */
    public static NatsAssets LoadNATSServer(int WebSocketsPort) {
        String imagePathStr = "";
        String configPathStr = "";
        String exePropName = "";
        String assetPath = "";
        String assetExe = "";
        Boolean doSetExecutable = false;
        final String configDirStr = "/";

        initialize();

        // Version and executable filenames are properties
        Properties props = new Properties();
        try (InputStream is = NativeLoader.class.getClassLoader()
                    .getResourceAsStream(SidecarMain.PropertiesFilename)) {
            if (null == is) {
                throw new FileNotFoundException("Property file not found in classpath");
            }
            props.load(is);
        } catch (Exception e) { 
            logger.atError().log("Exception loading properties file {} NATS will fail. {}: {}",
                            SidecarMain.PropertiesFilename, e.getCause(), e.getMessage());
            return null;
        }

        // Determine the property name to use
        String OSFam = "";
        if (OS.contains("win")) {
            assetPath = "/bin/windows/";
            assetExe = props.getProperty("nats.executable.name.windows");
            OSFam = "Windows";
        }
        if (OS.contains("linux")) {
            assetPath = "/bin/linux/";
            assetExe = props.getProperty("nats.executable.name.linux");
            OSFam = "Linux";
            doSetExecutable = true;
        }
        if (assetPath.isEmpty()) {
            logger.atError().log("Unrecognized operating system: {}. Cannot run NATS!", OS);
            return null;
        }

        String jarPath = assetPath + assetExe;
        Path imagePath = outDirectory.resolve(assetExe);
        logger.atDebug().log("OS Detected: {}, NATS server: {}", OSFam, jarPath);

        // 3. Extract the proper binary from the JAR and copy to the target destination
        try (InputStream in = NativeLoader.class.getResourceAsStream(jarPath)) {
            if (in == null) throw new FileNotFoundException("NATS exe not found in JAR: " + jarPath);
            imagePathStr = imagePath.toString();
            Files.copy(in, imagePath, StandardCopyOption.REPLACE_EXISTING);
            logger.atInfo().log("Copied: '{}'", imagePathStr);

            // Mark the executable bit if we're on Linux
            if (doSetExecutable) {
                File file = imagePath.toFile();
                if (!file.setExecutable(true, false)) {
                    throw new IOException("Failed to set executable bit on " + imagePath.toString());
                }
            }
        } catch (Exception e) { logger.atError().log("Exception copying NATS exe {} to {}, NATS is broken! {}: {}", jarPath, imagePathStr, e.getCause(), e.getMessage()); }

        // Resolve configuration file information and pass it to a helper filter method.
        // The helper method writes the final config file for NATS.
        final String configName = props.getProperty("nats.config");
        final String templatePath = configDirStr + configName;
        Path targetPath = outDirectory.resolve(configName);

        configPathStr = NatsConfigurationFilter(WebSocketsPort, templatePath, targetPath);

        return new NatsAssets(imagePathStr, configPathStr);
    }
}
    
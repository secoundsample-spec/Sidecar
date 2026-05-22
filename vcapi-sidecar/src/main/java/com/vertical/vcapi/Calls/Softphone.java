package com.vertical.vcapi.Calls;

import java.time.Instant;
import java.time.Duration;

import org.slf4j.Logger;
import com.vertical.vcapi.Util.LoggerUtil;
import com.vertical.vcapi.Util.NetworkAddress;
import com.vertical.vcapi.Calls.SipUserConfig;
import com.vertical.vcapi.Util.NativeLoader;
import com.vertical.vcapi.Util.AppCmdArgs;

import webphone.webphone;

/**
 * Wrapper class for the Mizutech softphone.
 *
 * We don't have a need for an abstract softphone class, yet. This
 * would be the start of that.
 *
 */

public class Softphone {
    private static final String thisClassStr = Softphone.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = "DEBUG";

    private static final String jVoIPName = "JVoIP";
    private static final Logger jVoIPLogger = LoggerUtil.getLogger(jVoIPName);
    private static final String defaultSPLogLevel = "INFO";

    // The following is the license key which must be set as the value for
    // the "ssidcode" parameter for JVoIP
    private static final String ssidcodeValue = "cekn8xbua";

    // Softphone command line options
    private static final String AutoAnswerOptionString = "softphone.autoanswer";
    private static final String SipSignalPortString = "softphone.sip.port";

    private static webphone webphoneobj = null;
    SoftphoneListener sipNotifications = null;
    SipUserConfig sipUserConfig = null;

    private String BLFExtensions = null;

    // If the client keeps messing with registrations, we keep track of
    // the most recent, but don't attempt re-registration unless the 
    // previous session is closed out.
    /// @todo this needs work.
    private SipUserConfig   pendingSipConfig = null;
    private Instant         lastRegisterRequestTime;
    private boolean         reRegistrationRequested = false;

    /**
     * Pre-instance initialization
     */
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);

        // Load native codec libaries (manually done on Windows)
        NativeLoader.LoadNativeCodecs();

        // Any other pre-instance initialization goes here
    }

    public void SetSipRegisterStatus() {

    }

    /**
     * Dump the classes visible to JVoIP - Used for license verification
     *
     * Call this after the SIP stack starts (See handleStart() in CallsManager).
     *
     * We don't have to call this once we have licensed software.
     */
    public static void GetJVoIPClasses() {
        try {
            webphoneobj.API_GetClasses();
        } catch (Exception e) { logger.atWarn().log("Softphone.GetJVoIPClasses exception: {}", e.getMessage()); }
    }

    public Softphone() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        LoggerUtil.setLevel(jVoIPName, defaultSPLogLevel);

        logger.atTrace().log("CTOR entered.");
        try {
            webphoneobj = new webphone();

            // Set the softphone's logging level
            setSoftphoneLogLevel(defaultSPLogLevel);

            // Set the default configuration
            this.setDefaults();

            // Create JVoIP notification framework and start it
            sipNotifications = new SoftphoneListener(webphoneobj);

        } catch(Exception e) { logger.atError().log("Exception at Go: {}: {}", e.getMessage(), e.getStackTrace()); }
        logger.atTrace().log("CTOR exits.");
    }

    /**
     * Interface allowing the CallsManager to change the softphone log level
     *
     * This maps standard levels to the supported Mizutech levels.
     *
     * @param levelStr - One of "TRACE", "DEBUG", "INFO", "WARN", or "ERROR"
     */
    public void setSoftphoneLogLevel(String levelStr) {
        String newLevel = null;
        switch (levelStr) {
            case "TRACE", "DEBUG": newLevel = "5"; break;
            case "INFO", "WARN", "ERROR": newLevel = "1"; break;
            default: break;
        }
        if (null != newLevel) {
            try {
                webphoneobj.API_SetParameter("loglevel", newLevel);
            } catch (Exception e) { logger.atError().log("Exception attempting to change softphone log level: {}", e.getMessage()); }
        }
    }

    /**
     * Return the softphone's logger
     */
    public static Logger getSoftphoneLogger() {
        return jVoIPLogger;
    }

    /**
     * Clear JVoIP of current credentials
     */
    public void clearCredentials() {
        try {
            // Do we need to de-register, or JVoIP takes care of that?
            webphoneobj.API_ClearCredentials();
        } catch (Exception e) { logger.atError().log("clearCredentials() Exception: {}", e.getMessage()); }

    }

    /**
     * The softphone can be configured to autoanswer with the command option:
     *      softphone.autoanswer=yes
     */
    private void ResolveAutoAnswer() {
        String option = AppCmdArgs.getOrDefault(AutoAnswerOptionString, "");
        if (option.equalsIgnoreCase("yes") ||
            option.equalsIgnoreCase("true")) {
            logger.atInfo().log("Enabling auto-answer per user request.");
            webphoneobj.API_SetParameter("enableautoaccept", 3); // Enable auto-answer
            }
    }

    private void ResolveSipSignalPort() {
        String port = AppCmdArgs.getOrDefault(SipSignalPortString, "5060");
        int portNum = Integer.parseInt(port);
        if (1000 > portNum || 65535 <= portNum) {
            logger.atWarn().log("Invalid {} port: {}, using default 5060", SipSignalPortString, port);
            portNum = 5060;
        }
        webphoneobj.API_SetParameter("signalingport", String.valueOf(portNum));
    }

    public void setDefaults() {

        try {
            webphoneobj.API_DelSettings(1); // Delete settings (not "all" or library cache)

            // Logging defaults - we use JVoIP events to log softphone stuff
            webphoneobj.API_SetParameter("logtoconsole", 0); // Never log to the console
            webphoneobj.API_SetParameter("logview", 0); // Never ever open a log view
            webphoneobj.API_SetParameter("logpath", "."); // Log to local directory for now
            webphoneobj.API_SetParameter("canlogtofile", 0); // JVoIP never logs to a file
            webphoneobj.API_SetParameter("events", 3); // Generate all events, including logs

            // Clear prior context
            webphoneobj.API_ClearCredentials();

            // The license key for Vertical's use of JVoIP
            webphoneobj.API_SetParameter("ssidcode", ssidcodeValue);

            // JVoIP Instance, exit, and cleanup parameters
            webphoneobj.API_SetParameter("singleinstance", true); // Don't let other JVoIPs run at the same time
            webphoneobj.API_SetParameter("fastexit", 0); // Slow cleanup, deregister before exiting
            webphoneobj.API_SetParameter("exitmethod", 2); // Finish and cleanup, don't exit
            webphoneobj.API_SetParameter("systemexit", 0); // JVoIP must never call System.exit()

            // Operational parameters that rarely change
            webphoneobj.API_SetParameter("startsipstack", "1"); //auto start the sipstack
            webphoneobj.API_SetParameter("register", "0"); // do not register when we start (won't have credentials)
            webphoneobj.API_SetParameter("rtpport", "4000"); // Starting RTP port - matches PJSUA

            //you might set any other required parameters here for your use-case, for example proxyaddres, transport, others. See the parameter list in the documentation.
            webphoneobj.API_SetParameter("capabilityrequest", false); // Don't send an OPTIONS capability request on startup
            webphoneobj.API_SetParameter("transport", "0"); // UDP

            webphoneobj.API_SetParameter("video_config", "2"); // Never enable video
            webphoneobj.API_SetParameter("dtmfmode", "4"); // Use telephone events, RFC2833, RFC4733
            webphoneobj.API_SetParameter("enableaudiostreams", "3"); // Enable playback, disable recording
            webphoneobj.API_SetParameter("codec", "PCMU,PCMA"); // Only enable what iPECS support
            webphoneobj.API_SetParameter("prefcodec", "PCMU"); // Preferred codec override
            webphoneobj.API_SetParameter("useragent", "Vertical VCAPI Softphone"); // Just to prove we can
            webphoneobj.API_SetParameter("mustconnect", "true"); // Must register before INVITE
            webphoneobj.API_SetParameter("rtcp", "true"); // Enable RTCP
            webphoneobj.API_SetParameter("enableblf", 1); // BLF "auto" mode. This is the default setting

            /// @todo Handle cases where we don't have an audio device - use streaming
            /// Audio change handler has to cover this!
            String audioDevList = webphoneobj.API_GetAudioDeviceList(2);
            if (null != audioDevList && !audioDevList.isEmpty()) {
                logger.atInfo().log("Audio device list: {}", audioDevList);
                logger.atInfo().log("Using default audio device.");
                // Set up to use the default audio device for now.
                webphoneobj.API_SetAudioDevice(0, "Default", 0);
            }
            else {
                // Set up dummy sound stuff so that JVoIP works and doesn't quit.

            }

            ResolveSipSignalPort(); // Signaling port may be a command option
            ResolveAutoAnswer();    // User wants JVoIP to auto-answer calls?

        } catch (Exception e) { logger.atError().log("setDefaults() Exception: {}", e.getMessage()); }

    }

    /**
     * Helper to determine if a Instant has expired
     * 
     * @param mark Original point in time
     * @param secondsThreshold Seconds we're supposed to wait
     * @return Whether expired or not
     */
    private static boolean isExpired(Instant mark, long secondsThreshold) {
        Instant now = Instant.now();
        // Duration calculates the gap between the mark and right now
        long elapsedSeconds = Duration.between(mark, now).toSeconds();
        
        return elapsedSeconds >= secondsThreshold;
    }

    /**
     * Set the SIP User Configuration for the Softphone
     *
     * For the first time this is called, the softphone will immediately
     * start SIP registration. 
     * 
     * For subsequent times, a re-registration will be forced, but only
     * if 40 seconds have passed since the last registration request. (This
     * is a JVoIP recommendation). We will save the request and issue it
     * after the 40 seconds has expired or if a response is received.
     * 
     * @todo If we used API_Register instead, then registration starts.
     *
     * @param config User Configuration
     */
    public void setUserConfiguration(SipUserConfig config) {

        // If we have no config already, or if the last one expired
        boolean doConfig = 
            (null == pendingSipConfig ||
            isExpired(lastRegisterRequestTime, 40));

        if (doConfig) {

            // Always perform a local bind to handle VPN cases
            String localBindIp = "";
            try {
                localBindIp = NetworkAddress.getLocalRoutingAddress(config.registrar);
                logger.atDebug().log("Local bind IP: {}", localBindIp);
            } catch (Exception e) { logger.atWarn().log("Exception getting local bind IP: {}", e.getMessage()); }

            // Update the softphone credentials, initiating a re-register
            try {
                lastRegisterRequestTime = Instant.now();
                if (!localBindIp.isEmpty()) {
                    webphoneobj.API_SetParameter("bindip", localBindIp);
                }
                webphoneobj.API_Register(config.registrar,
                                         config.userName,
                                         config.password,
                                         config.authUser,
                                         config.displayName,
                                         true);
                logger.atDebug().log("setUserConfiguration: {}@{}", config.userName, config.registrar);
                sipUserConfig = config;
            } catch (Exception e) { logger.atError().log("setUserConfiguration() Exception - object dead?"); }
        }
        else {
            logger.atInfo().log("Re-registration requested too soon, will update ASAP...");
            pendingSipConfig = config;
            reRegistrationRequested = true;
        }
    }

    /**
     * Launch the Softphone using the current configuration
     *
     * @return Status of Start request
     */
    public boolean Start() {
        boolean res = false;
        logger.atTrace().log("Softphone.Start()...");
        try {
            webphoneobj.API_Start();
            res = true;
        } catch (Exception e) { logger.atError().log("Start() Exception - object dead or JVoIP failed?"); }
        return res;
    }

    /**
     * Shut down the Softphone. It may be reconfigured and restarted with Start()
     *
     * @return Status of the Stop request
     */
    public boolean Stop() {
        boolean res = false;
        logger.atInfo().log("Softphone.Stop(): Stopping JVoIP...");
        try {
            webphoneobj.API_Exit();
            res = true;
        } catch (Exception e) { logger.atError().log("Exception attempting to stop the softphone: {}", e.getMessage()); }
        logger.atDebug().log("Softphone.Stop() done.");
        return res;
    }

    /**
     * Softphone Control Functions
     */

    /**
     * BLF Support
     *
     * Eventually, we may want fine-grained support:
     * .setBLF(list); // replaces existing BLF list
     * .addBLF(list); // add list to existing BLF list
     * .removeBLF(list); // remove list members from BLF list
     * List .getBLF(); // Get list of BLF members and status
     *
     * For now, it is a simple String interface
     */
    public String getBLFExtensions() {
        return BLFExtensions;
    }

    /**
     * 
     * @param newBLFExtensions Comma-separated list of extensions to monitor. If null or empty, all BLF extensions are removed.
     * @return Status of request
     */
    public boolean setBLFExtensions(String newBLFExtensions) {
        boolean res = false;

        try {
            // Disable any existing BLF subscriptions
            if (null != BLFExtensions && !BLFExtensions.isEmpty()) {
                webphoneobj.API_DisableBLF(BLFExtensions);
                logger.atInfo().log("Disabled BLF monitoring for {}", BLFExtensions);
                BLFExtensions = null;
            }
            // Create new subscriptions
            if (null != newBLFExtensions && !newBLFExtensions.isEmpty()) {
                webphoneobj.API_CheckBLF(newBLFExtensions);
                logger.atInfo().log("Enabled BLF monitoring for {}", newBLFExtensions);
                BLFExtensions = newBLFExtensions;
            }
            res = true;
        } catch (Exception e) { logger.atError().log("Exception in setBLFExtensions(): {}", e.getMessage());}

        return res;
    }

    /**
     * Initiate outbound call
     * @param target
     * @param callerIdOptions
     * @return 0 for success, otherwise error 
     */
    public int initiateOutcall(String target, String callerIdOptions) {
        int res = 1;

        try {
            if (webphoneobj.API_Call(1, target, 0)) {
                res = 0;
            }
        } catch (Exception e) { logger.atWarn().log("Exception from Webphone in initiateOutcall(): {}", e.getMessage()); }
        return res;
    }

    public int terminateCall(String callId, String options) {
        int res = 1;

        try {
            if (webphoneobj.API_Hangup(1, "normal")) {
                res = 0;
            }
        } catch (Exception e) { logger.atWarn().log("Exception from Webphone in initiateOutcall(): {}", e.getMessage()); }
        return res;
    }

    public int answerIncall(String callerIdOptions) {
        int res = 1;

        try {
            if (webphoneobj.API_Accept(1, 0)) {
                res = 0;
            }
        } catch (Exception e) { logger.atWarn().log("Exception from Webphone in initiateOutcall(): {}", e.getMessage()); }
        return res;
    }

    public int rejectIncall() {
        int res = 400;
    
        try {
            if (webphoneobj.API_Reject(1)) {
                res = 0;
            }
        } catch (Exception e) { logger.atWarn().log("Exception from Webphone in initiateOutcall(): {}", e.getMessage()); }
        return res;
    }
}

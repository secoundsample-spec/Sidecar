package com.vertical.vcapi.Calls;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Timer;
import java.util.TimerTask;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.JacksonException;

import org.json.JSONObject;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;

import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.SidecarMain;
import com.vertical.vcapi.Calls.*;
import com.vertical.vcapi.Client.ClientGW;
import com.vertical.vcapi.Pod.PodGateway;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Util.SignalR.*;

import webphone.webphone;
import webphone.SIPNotification;

/**
 * The CallsManager class is a Runnable which wraps the softphone.
 * 
 * The softphone is the Mizutech JVoIP platform, which has its own
 * threading.
 * 
 * The CallsManager is a message router between the softphone and
 * other components in the system. The Runnable services the work
 * queue where all work is posted.
 */
public class CallsManager implements Runnable {
    private static final String thisClassStr = CallsManager.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultCMLogLevel = "DEBUG";

    /* Static stuff */
    private static final long CallsManagerTimeoutPeriodMsec = 10000;    // Only used for sanity checks
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static CallsManager _thisManager;
    // Work queue overflow monitors
    private static int queueOverflowCount = 0;
    private static final int QueueOverflowLogMax = 100;

    // Call expiration
    private static final long CallAutoDeleteDelayMsec = 1000 * 10;  // Ten second expiry
    private static final String AutoDeleteTaskName = "CallDeleteTimer";

    // Fixed strings used everywhere
    private static final String NotFoundErrorStr = "NOT FOUND";
    private static final String ServerErrorStr = "SERVER ERROR";
    private static final String WrongStateErrorStr = "WRONG CALL STATE";
    private static final String BadCallIdErrorStr = "BAD CALL ID";
    private static final String BadMethodErrorStr = "UNSUPPORTED METHOD";
    private static final String ActiveCallErrorStr = "ACTIVE ALREADY";
    private static final String BadPayloadErrorStr = "PAYLOAD SYNTAX";

    //  - To-Do queue of requests and events to process on the manager's thread
    private static LinkedBlockingQueue<WorkQueueItem> callsWorkQueue;

    /* Instance variables */
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();
    private volatile boolean terminated = false;

    private Call outgoingCall;       // Outgoing call before CallID assigned

    private HashMap<String,Call> KnownCalls;

    // Jackson databind object mapper for JSON parsing
    private ObjectMapper objectMapper;

    // Status of the Softphone library
    private boolean isApiStarted = false;
    private boolean isSipStarted = false;

    //  - SIP Parameters
    private boolean isRegistered = false;
    private SipUserConfig sipUserConfig = null;

    private Softphone softphoneObj = null;

    // Perform initialization
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultCMLogLevel);

        // Create our bounded blocking work queue
        callsWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);

        Softphone.Init();

        logger.atTrace().log("CallsManager.Init() completed.");
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atDebug().log("CallsManager received SysShutdown");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
    }

    /**
     * Post to the CallsManager work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        if (null != callsWorkQueue) {
            try {
                if (callsWorkQueue.offer(element)) {
                    res = true;
                }
                else {
                    if (QueueOverflowLogLimit >= queueOverflowCount) {
                        queueOverflowCount++;
                        logger.atWarn().log("#{}: Failed to post '{}' event to work queue", queueOverflowCount, element.getClass().toString());
                    }
                }
            } catch (Exception e) { logger.atError().log("Exception attempting to post {} event to work queue.", element.getClass().toString()); }
        } else {
            logger.atWarn().log("Attempt to post to uninitialized ClientGW work queue.");
        }
        return res;
    }

    // Registered? Available to all
    public boolean isSipRegistered() {
        return isRegistered;
    }

    /**
     * Constructor:
     *  - Create Softphone instance
     *  - Our Run() method starts running
     */
    public CallsManager() {
        logger.atTrace().log("CallsManager() CTOR");

        // Create a persistent JSON ObjectMapper
        objectMapper = new ObjectMapper();

        // Create a HashMap for calls with a CallId, and an entry
        // for outgoint calls that don't have a CallId yet.
        outgoingCall = null;
        KnownCalls = new HashMap<String,Call>(16);

        try {

            _thisManager = this;

            // Create the softphone object and start it
            softphoneObj = new Softphone();
            softphoneObj.Start();

            // Give the Call object access to the softphone
            Call.Init(softphoneObj);

        } catch(Exception e) { logger.atError().log("Exception in Ctor: {}", e.getMessage()); }
    }

    /**
     * Runnable helper methods
     */

    private void DumpActiveCalls() {
        for (Call c : KnownCalls.values()) {
            logger.atTrace().log("Call {} Status: {} Dir: {} rfc: {}",
                    c.callIdStr, c.state, c.endpointType, (null == c.rfc) ? "null" : "not null"
            );
        }
    }

    /**
     * Notification handler for the parent when the runnable exits
     */
    public CompletableFuture<Void> onExit() {
        return exitFuture;
    }

    private static boolean queueCrashed = false;    // Flag to limit "queue crashed" logs

    /**
     * run() method for runnable - Service the work queue until terminated.
     */
    @Override
    public void run() {
        logger.atTrace().log("CallsManager.run() entered.");

        // Do any thread initialization

        // Main thread loop
        while (!terminated) {
            try {

                // Wait on something from the work queue
                WorkQueueItem element = null;
                boolean queueFailed = false;

                try {
                    element = callsWorkQueue.poll(CallsManagerTimeoutPeriodMsec, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    if (null == outgoingCall) {
                        logger.atTrace().log("Act: {}, no outgoing", KnownCalls.size());
                    } else {
                        logger.atTrace().log("Act: {}, outgoing to {}, rfc is{}null", KnownCalls.size(), outgoingCall.peer,
                            (null == outgoingCall.rfc) ? " " : " not ");
                    }
                    DumpActiveCalls();
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                        case RequestToCallsManager rfc  -> handleClientRequest(rfc);
                        case EventCDR cdr               -> handleCDR(cdr);
                        case EventSipRegister regE      -> handleRegister(regE);
                        case EventSPBLF blf             -> handleBLF(blf);
                        case EventSPEvent ev            -> handleEvent(ev);
                        case EventSPPresence presE      -> handlePresence(presE);
                        case EventSoftphoneStatus cSts  -> handleCallStatus(cSts);
                        case EventSPStart strtE         -> handleSPStart(strtE);
                        case EventSPStop stpE           -> handleSPStop(stpE);
                        case LoginResponseEvent lre     -> handleLoginResponse(lre);
                        case ExecuteRunnable exr        -> handleExecuteRunnable(exr);
                        case SysShutdown shut           -> handleShutdown(shut);
                        default                         -> logger.atWarn().log("Unhandled Softphone event! '{}'", element.toString());
                    }
                }
                else if (queueFailed) {
                    if (!queueCrashed) {
                        logger.atError().log("Exception polling work queue, is it dead?");
                        queueCrashed = true;
                    }
                    // If the queue is dead, release the CPU
                    Thread.sleep(5);
                }

                // Do any timer related work, if necessary
            } catch(Exception e) {
                if (!terminated) {
                    logger.atError().log("Exception in CallsManager.run(): {}", e.getMessage());
                }
            } // catch
        } // while

        logger.atInfo().log("{}.run() terminating...", thisClassStr);
        softphoneObj.Stop();

        // Clear the work queue to be nice about it.
        callsWorkQueue.clear();

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("CallsManager.run() exiting.");

    }

    /**
     * Establish the SIP user configuration
     *
     * We normally get this information automatically as part of the
     * login process.
     * 
     * @todo this should be a Register-and-go step
     */
    private void setSipUserConfiguration(
        String userName,
        String registrar,
        String authUser,
        String password,
        String displayName) {

        sipUserConfig = new SipUserConfig(userName, registrar, authUser, password, displayName);

        // Push to the softphone if it's around.
        try {
            softphoneObj.setUserConfiguration(sipUserConfig);
        } catch (Exception e) { logger.atError().log("setSipUserConfiguration() Exception! Doing things in the right order?"); }
    }

    /**
     * Launch the softphone services and attempt to register
     *
     * Request is rejected if the SIP configuration has not been set.
     *
     * @return true if successfully launched, false otherwise
     */
    public boolean startSoftphone() {
        boolean res = false;

        if (null != sipUserConfig) {
            res = softphoneObj.Start();
        } else { logger.atInfo().log("CallsManager.startSoftphone() called without Sip credentials set."); }
        return res;
    }

    /**
     * Get the Call object that is currently "active", meaning it has
     * primary focus and the voice path.
     *
     * @return
     */
    private Call getActiveCall() {
        Call retCall = null;

        // The pending outgoing call is always active
        if (null != outgoingCall) {
            retCall = outgoingCall;
        } else {
            // Walk the HashMap of Calls looking at their status
            for (Call c : KnownCalls.values()) {
                if (c.isCallActive()) {
                    retCall = c;
                    break;
                }
            }
        }
        return retCall;
    }

    /**
     * Find an existing call (one we know and care about) by Call Id.
     *
     * @param callId String UUID for call
     * @return Call object of found call, null if not known
     */
    private Call FindExistingCall(String callId) {
        Call ret = KnownCalls.get(callId);
        logger.atTrace().log("FindExistingCall(): {} {}found.", callId, (null == ret)?"not ":"");
        return ret;
    }

    /**
     * Call Cleanup Logic - TimerTask and Timer
     *
     * When the softphone sends a "DELETABLE" status, it no longer considers the
     * call viable. We reject any further requests made to it. We also arm a timer
     * with a TimerTask to remove the call from the HashMap after a suitable timeout,
     * if the client never sends a DELETE request for the call.
     */

    /**
     * Task which runs after the "delete" timer for a call expires.
     * This happens when the client does not DELETE a call.
     *
     * The deletion code is posted to the CallsManager Runnable for execution.
     */
    TimerTask DeleteTimerTask = new TimerTask() {
        @Override
        public void run() {
            // Have the code executed on the CallsManager thread
            ExecuteRunnable exr = new ExecuteRunnable(() -> {
                Call deleteCall = null;
                // The best we can do is walk the Map and match the timer
                for (Call c : KnownCalls.values()) {
                    if (DeleteTimerTask.equals(c.selfDeleteTimerTask)) {
                        deleteCall = c;
                        break;
                    }
                }
                if (null != deleteCall) {
                    logger.atInfo().log("Deleted Call {} is being removed from the system.", deleteCall.callIdStr);
                }
                else {
                    logger.atWarn().log("Failed to find a call to delete - Check cleanup logic!");
                }
            });
            CallsManager.PostToWorkQueue(exr);
        }
    };

    /**
     * STATUS_DELETABLE events from the Softphone indicate that
     * the call is defunct. We start our cleanup timer in case the
     * client doesn't issue a DELETE.
     *
     * @param call The call to check
     * @param st The SIPNotification.Status message
     */
    public void ProcessDeletableEvent(Call call, EventSoftphoneStatus st) {
        if (SIPNotification.Status.STATUS_DELETABLE == st.status()) {
            if (null == call.selfDeleteTimer) {
                logger.atInfo().log("Arming deletion timer for call {} after {} msec", call.callIdStr, CallAutoDeleteDelayMsec);
                call.selfDeleteTimer = new Timer(AutoDeleteTaskName);
                call.selfDeleteTimer.schedule(DeleteTimerTask, CallAutoDeleteDelayMsec);
            }
        }
    }

    /**
     * Cancel any deletable timers we set up for a call
     */
    private void CancelDeletableTimer(Call call) {
        if (null != call.selfDeleteTimer) {
            call.selfDeleteTimer.cancel();
            call.selfDeleteTimer = null;
        }

    }

    /**
     * Event handlers, delivered via the calls work queue
     */

    private static Pattern newCallPattern = Pattern.compile("/vcapi/calls/?");
    private static Pattern acceptCallPattern =
        Pattern.compile("/vcapi/calls/[0-9a-zA-Z\\-_]+/accept/?");
    private static Pattern rejectCallPattern =
        Pattern.compile("/vcapi/calls/[0-9a-zA-Z\\-_]+/reject/?");

    /**
     * Process a direct request from the client - /vcapi/calls path.
     *
     * If the response is to be deferred, the rfc must be carried around for the completion.
     *
     * @param rfc The request, 
     */
    void handleClientRequest(RequestToCallsManager rfc) {
        JsonNode root;
        String payload = "";
        Call targetCall = null;
        Matcher m;
        int respCode = 500;

        logger.atTrace().log("CallsManager.handleClientRequest: {}:{}:{}:{}", rfc.seqString(), rfc.method(), rfc.callId(), rfc.body());

        // Switch on the method
        switch (rfc.method()) {
        case "POST":
        {
            // POST /vcapi/calls - Initiate or Accept a call
            // Outcall? /vcapi/calls/
            m = newCallPattern.matcher(rfc.path());
            if (m.matches()) {
                // Can't initiate outcall when another call is active
                if (null != getActiveCall()) {
                    logger.atInfo().log("Ignoring Makecall with active call");
                    respCode = 409;
                    payload = "{ \"status\": \"error\", \"reason\": \"" + ActiveCallErrorStr + "\" }\r\n";
                    break;
                }
                logger.atTrace().log("Formulating outcall");
                try {
                    // Parse the request
                    root = objectMapper.readTree(rfc.body());
                } catch (JacksonException e) {
                    logger.atInfo().log("Exception parsing outcall request: {}:{}", e.getCause(), e.getMessage());
                    respCode = 400;
                    payload = "{ \"status\": \"error\", \"reason\": \"" + BadPayloadErrorStr + "\" }\r\n";
                    break;
                }

                String targetNumber = root.path("targetNumber").asString();
                String callerIdOptions = root.path("callerIdOptions").asString();
                //  Issue request to Softphone
                targetCall = new Call(targetNumber, callerIdOptions);
                if (SIPNotification.Status.STATUS_ERROR != targetCall.state) {
                    // On success, we don't send anything until we get a status notification
                    logger.atInfo().log("Requesting outcall to target {}, storing in outgoingCall.", targetNumber);
                    outgoingCall = targetCall;
                    targetCall.rfc = rfc;
                    respCode = 0;
                } else {
                    // On failure, generate a UUID and a response
                    logger.atWarn().log("Unexpected failure attempting outcall.");
                    String uuid = UUID.randomUUID().toString();
                    respCode = 500;
                    payload = "{ \"callId\": \"" + uuid + "\", \"status\": \"" + ServerErrorStr + "\" }\r\n";
                }
                break;
            }
            // POST /vcapi/calls/callId/accept - Answer incoming call
            m = acceptCallPattern.matcher(rfc.path());
            logger.atTrace().log("Pattern: {}  path: {}  matches: {}", acceptCallPattern.pattern(), rfc.path(), m.matches());
            if (m.matches()) {
                // Find the call the client wants to answer.
                String segments[] = rfc.path().split("/");
                String callId = segments[3];
                targetCall = FindExistingCall(callId);
                if (null == targetCall) {
                    logger.atInfo().log("Client requested answer of call {} that does not exist", callId);
                    payload = "{ \"callId\": \"" + callId + "\", \"status\": \"" + NotFoundErrorStr + "\" }\r\n";
                    respCode = 404;
                    break;
                }
                // Check the call is in a state suitable for answering
                if (!targetCall.isCallAnswerable()) {
                    logger.atInfo().log("Call {} is in wrong state to be answered ({}).", callId, targetCall.state);
                    payload = "{ \"callId\": \"" + callId + "\", \"status\": \"" + WrongStateErrorStr + "\" }\r\n";
                    respCode = 405;
                    break;
                }
                logger.atDebug().log("Attempting answer...");
                if (0 == softphoneObj.answerIncall("")) {
                    // Wait for answer confirmation before completing the request
                    targetCall.rfc = rfc;
                    targetCall.acceptResponsePending = true;
                    respCode = 0;
                } else {
                    // Answer attempt failed, so return a server error
                    respCode = 500;
                }
                break;
            }

            // POST /vcapi/calls/callId/reject - Reject incoming call
            m = rejectCallPattern.matcher(rfc.path());
            logger.atTrace().log("Pattern: {}  path: {}  matches: {}", rejectCallPattern.pattern(), rfc.path(), m.matches());
            if (m.matches()) {
                // Find the call the client wants to reject.
                String segments[] = rfc.path().split("/");
                String callId = segments[3];
                targetCall = FindExistingCall(callId);
                if (null == targetCall) {
                    logger.atInfo().log("Client requested rejection of call {} that does not exist", callId);
                    payload = "{ \"callId\": \"" + callId + "\", \"status\": \"" + NotFoundErrorStr + "\" }\r\n";
                    respCode = 404;
                    break;
                }
                // Check the call is in a state suitable for rejecting, same as answering incoming calls
                if (!targetCall.isCallAnswerable()) {
                    logger.atInfo().log("Call {} is in wrong state to be rejected ({}).", callId, targetCall.state);
                    payload = "{ \"callId\": \"" + callId + "\", \"status\": \"" + WrongStateErrorStr + "\" }\r\n";
                    respCode = 405;
                    break;
                }
                logger.atDebug().log("Rejecting call...");
                if (0 == softphoneObj.rejectIncall()) {
                    // Wait for disconnect confirmation before completing the request
                    targetCall.rfc = rfc;
                    targetCall.deleteResponsePending = true;
                    respCode = 0;
                } else {
                    // Answer attempt failed, so return a server error
                    respCode = 500;
                }
                break;
            }

            // Final catcher for "POST"
            logger.atWarn().log("Unexpected POST fell through and unhandled: {}", rfc.path());
            payload = "{ \"status\": \"error\", \"reason\": \"" + BadMethodErrorStr + "\" }\r\n";
            break;
        }
        case "GET":
            // GET /vcapi/calls - Softphone status
            // GET /vcapi/calls/{callId} - Call status
            payload = "{ \"status\": \"error\", \"reason\": \"" + BadMethodErrorStr + "\" }\r\n";
            break;
        case "DELETE":
        {
            // DELETE /vcapi/calls/callId - Hangup a call
            // If there is no active call, say so
            String callId = rfc.callId();
            targetCall = FindExistingCall(callId);
            if (null == targetCall) {
                logger.atInfo().log("DELETE call requested for non-existent call '{}'.", callId);
                respCode = 404;
                payload = "{ \"status\": \"error\", \"reason\": \"" + NotFoundErrorStr + "\" }\r\n";
                break;
            }
            logger.atDebug().log("Disconnecting call {}", rfc.callId());
            try {
                //  Issue request to Softphone
                if (targetCall.Hangup("")) {
                    targetCall.rfc = rfc;
                    targetCall.deleteResponsePending = true;
                    respCode = 0;
                } else {
                    // If the Hangup itself failed, we won't fail the client.
                    logger.atInfo().log("Hangup() returned failure, call probably disconnected.");
                    respCode = 204;
                    // Remove the call from the keymap, cancel any timers in the call
                    KnownCalls.remove(targetCall.callIdStr);
                    CancelDeletableTimer(targetCall);
                }
            } catch (Exception e) {
                logger.atWarn().log("Exception terminating call: {}", e.getMessage());
                respCode = 500;
            }
            break;
        }
        default:
        {
            logger.atWarn().log("handleClientRequest: Unknown method: {}", rfc.method());
            respCode = 400;
            payload = "{ \"status\": \"error\", \"reason\": \"" + BadMethodErrorStr + "\" }\r\n";
            break;
        }
        }

        // Some requests may not have replies yet. In this case, respCode is
        // set to zero, and targetCall.rfc is not null. Otherwise, we issue a server error.
        if (0 == respCode) {
            if (null == targetCall || null == targetCall.rfc) {
                logger.atWarn().log("Internal problem; synchronous Makecall but no rfc?");
                respCode = 500;
            }
        }
        if (500 == respCode && (null == payload || payload.isEmpty())) {
            payload = "{ \"status\": \"error\", \"reason\": \"" + ServerErrorStr + "\" }\r\n";
        }
        // Finally, if we have something, post it.
        if (0 != respCode) {
            ResponseToClient response = new ResponseToClient(rfc.seqString(), payload, respCode);
            ClientGW.PostToWorkQueue(response);
        }
    }

    /**
     * Handle the CDR event received from the softphone. Pass it up for now.
     *
     * @param event The CDR event
     */
    void handleCDR(EventCDR event) {
        logger.atTrace().log("handleCDR(): Called party: {}; Caller: {}", event.calledParty(), event.callerParty());

        // Once we are done with the CDR record, repost it to the main work queue
        SidecarMain.PostToWorkQueue(event);
    }

    /**
     * Handle a BLF event for an extension of interest.
     *
     * @param event
     */
    void handleBLF(EventSPBLF event) {
        logger.atDebug().log("handleBLF(): callId: {} direction: {} ({}) peer: {} status: {} ({})",
                event.callId(), event.directionText(), event.direction(), event.peer(), event.statusText(), event.status());
    }

    /**
     * Process SIPNotification.Status for an unknown (new) call.
     *
     * Returns an EventResponse record if no futher status processing is required. If
     * null is returned, the caller should continue to process the status event.
     * 
     * @param st SIPNotification.Status event
     * @return null: Not processed; EventResponse: Processed with optional response/event
     */
    private EventResponse handleNewCallStatus(EventSoftphoneStatus st) {
        final String callIdStr = st.callid();
        EventResponse response = new EventResponse(0, "", null);
        logger.atTrace().log("handleNewCallStatus() entered...");

        int callStatus = st.status();

        // Conventience do-while. Default break will return a "processed, empty" EventResponse
        do {
            // We can get DELETABLE events for calls retired out of the keymap
            if (SIPNotification.Status.STATUS_DELETABLE == callStatus) {
                logger.atInfo().log("DELETABLE status ignored for unknown/deleted call '{}'", callIdStr);
                break;
            }

            // All incoming calls start with SIPNotification.Status.STATUS_CALL_SETUP
            if (SIPNotification.Status.STATUS_CALL_SETUP == callStatus) {
                // If we received a call ID, create a new Call object with it
                // and store it in the KnownCalls map.
                if (!callIdStr.isEmpty()) {
                    Call newCall = new Call(st);
                    KnownCalls.put(newCall.callIdStr, newCall);
                    logger.atInfo().log("CallSetup for new call {} from {}/{} to {}",
                        newCall.callIdStr, newCall.peer, newCall.peerDisplayName, newCall.localName);
                    // Build an event for the client
                    EventToClient newCallEvent = 
                        new EventToClient(
                            "calls.incoming.events",
                            "{ \"callId\": \"" + newCall.callIdStr + "\", \"from\": \"" + newCall.peer + "\", \"displayName\": \"" + newCall.peerDisplayName + "\" }");
                    response = new EventResponse(-1, null, newCallEvent);
                } else {
                    logger.atDebug().log("handleNewCallStatus(): Ignoring CALL_SETUP status for unidentified call.");
                }
                break;
            }

            /// @todo Last chance to process a STATUS event with a Call ID we don't know about!!!
            logger.atDebug().log("handleNewCallStatus(): Found nothing, returning null.");
            response = null;    // Tell the caller to keep fishing

        } while (false);

        return response;
    }

    /**
     * Process SIPNotification.Status when we have an outgoing call
     * without a Call ID yet. We're specifically looking for STATUS_CALL_SETUP
     * with a Call ID and proper context (direction, registered)
     *
     * @param st
     */
    private EventResponse handleNewOutcallStatus(Call OutgoingCall, EventSoftphoneStatus st) {
        final String callId = st.callid();
        EventResponse response = null;
        EventToClient eventToClient = null;

        logger.atTrace().log("handleNewOutcallStatus() entered...");

        do {
            // Without a Call ID in the event, there's nothing to do
            if (callId.isEmpty()) {
                logger.atDebug().log("handleNewOutcallStatus: call ID is empty");
                break;
            }
            logger.atTrace().log("Considering callId {}", callId);

            // Check endpoint type, online, registered
            if ((SIPNotification.Status.DIRECTION_OUT != st.endpointtype()) ||
                (SIPNotification.Status.NETWORK_STATE_ONLINE != st.online()) ||
                (SIPNotification.Status.REGISTER_STATE_YES != st.registered())) {
                logger.atDebug().log("handleNewOutcallStatus: inconsistent: dir: {} onl: {} reg: {}", st.endpointtypetext(), st.onlinetext(), st.registeredtext());
                break;
            }
            // Call state should be CONNECTING or CONNECTED (rarely)
            if ((SIPNotification.Status.CALL_STATE_CONNECTING != st.incall()) &&
                (SIPNotification.Status.CALL_STATE_CONNECTED != st.incall())) {
                logger.atDebug().log("handleNewOutcallStatus: inconsistent: state: {}", st.incalltext());
                break;
            }
            logger.atInfo().log("Assigning call ID {} to outgoing call.", callId);
            OutgoingCall.callIdStr = callId;
            eventToClient = OutgoingCall.updateCallFromStatus(st);
            response = new EventResponse(
                201,
                "{ \"callId\": \"" + callId + "\", \"status\": \"" + st.statustext().toUpperCase() + "\", " +
                "\"participants\": [ " + st.group() + " ] }\r\n",
                eventToClient);
        } while (false);

        return response;
    }

/**
 * @todo The following will be useful for generating Hangup REST responses:
 * 
 *       logger.atInfo().log("Terminated callId {}", currentCall.callIdStr);
         respCode = 204;
         payload = "{ \"status\": \"success\" }\r\n";
 *
 */

    private record EventResponse(
        int respCode,
        String response,
        EventToClient event
    ) { };

    private EventResponse handleGlobalStatus(final EventSoftphoneStatus st) {
        EventResponse eventResponse = null;

        /// @todo Filter some events to send to the client, although there is little information to provide

        logger.atDebug().log("handleGlobalStatus(): Ignoring status: {}", st.statustext());
        return eventResponse;
    }

    /**
     * Handle Softphone Status changes. Filter and process as necessary.
     *
     * Several possible outcomes of this method:
     *  - A REST request is completed, for outcall initiation, answering incoming calls, etc.
     *  - An event generated towards the client in one of the call event channels
     *  - An event of global interest occurs
     *
     * @param event The "full" SIPNotification.STATUS event (minus video stuff)
     */
    private void handleCallStatus(EventSoftphoneStatus event) {
        final String callIdStr = event.callid();
        Call existingCall = null;
        EventResponse eventResponse = null;
        EventToClient eventToClient = null;

        logger.atTrace().log("** STS@CM: seqNo:{} {}/{} line:{} peer:{} local:{} eptype:{}/{} callid:{} online:{}/{} registered:{}/{} incall:{}/{} mute:{}/{} hold:{}/{}",
        event.sequenceNumber(), Integer.toString(event.status()), event.statustext(), event.line(), event.peername(), event.localname(), Integer.toString(event.endpointtype()), event.endpointtypetext(), event.callid(), Integer.toString(event.online()), event.onlinetext(), Integer.toString(event.registered()), event.registeredtext(), Integer.toString(event.incall()), event.incalltext(), Integer.toString(event.mute()), event.mutetext(), Integer.toString(event.hold()), event.holdtext());

        // This do-while handles processing prior to client event generation
        do {
            // Status events we don't care about? Initialized, starting, ....
            if (SoftphoneListener.isIgnoreableStatus(event)) {
                logger.atDebug().log("Ignoring STATUS {}/{} event from softphone", event.status(), event.statustext());
                break;
            }

            logger.atTrace().log("After ignoreable...");

            // Global events are handled separately
            if (-1 == event.line()) {
                eventResponse = handleGlobalStatus(event);
                break;
            }

            logger.atTrace().log("After Global...");

            // At this point, if there isn't a call ID, we aren't interested
            if (null == callIdStr || callIdStr.isEmpty()) {
                logger.atDebug().log("Ignoring STATUS {}/{} event without a call ID", event.status(), event.statustext());
                break;
            }

            logger.atTrace().log("After empty CallId...");

            // First, process outgoing calls awaiting a call ID
            if (null != outgoingCall) {
                eventResponse = handleNewOutcallStatus(outgoingCall, event);
                if (null != eventResponse) {
                    // Move into the Map now
                    KnownCalls.put(outgoingCall.callIdStr, outgoingCall);
                    existingCall = outgoingCall;
                    outgoingCall = null;
                    break;
                }
                // If this wasn't an outcall, fall through to try other options...
            }

            logger.atTrace().log("After outgoingCall...");

            // Is this a known call?
            existingCall = FindExistingCall(callIdStr);

            // Process an event for a call we know nothing about
            if (null == existingCall) {
                eventResponse = handleNewCallStatus(event);
                if (null != eventResponse)
                    break;
            }

            logger.atTrace().log("After handleNewCallStatus...");

            // If it's still an unknown call at this point, we're stuck,
            // Don't generate anything
            if (null == existingCall) {
                logger.atError().log("Unexpected null existingCall!");
                break;
            }
            // For all other status events for this call, update the call object
            eventToClient = existingCall.updateCallFromStatus(event);

            // If we're waiting for an ACCEPT to finish
            if (existingCall.acceptResponsePending && (null != existingCall.rfc)) {
                boolean processed = false;
                // Any status that indicates "connected" is good enough for success
                switch (event.status()) {
                    case SIPNotification.Status.STATUS_CALL_CONNECT:
                    case SIPNotification.Status.STATUS_CALL_SPEAKING:
                    case SIPNotification.Status.STATUS_CALL_MIDCALL:
                        logger.atDebug().log("Generating response to ACCEPT CALL request, call connected.");
                        eventResponse = new EventResponse(200, "", eventToClient);
                        processed = true;
                        break;
                    // Bad outcomes
                    case SIPNotification.Status.STATUS_CALL_FINISHING:
                    case SIPNotification.Status.STATUS_CALL_FINISHED:
                    case SIPNotification.Status.STATUS_DELETABLE:
                        logger.atDebug().log("Generating response to ACCEPT CALL request, call abandoned from far end.");
                        eventResponse = new EventResponse(410, "", eventToClient);
                        processed = true;
                        break;
                    case SIPNotification.Status.STATUS_ERROR:
                        logger.atDebug().log("Generating response to ACCEPT CALL request, error occurred.");
                        eventResponse = new EventResponse(500, "", eventToClient);
                        processed = true;
                        break;
                }
                if (processed) {
                    existingCall.acceptResponsePending = false;
                    break;
                }
            }

            logger.atTrace().log("After Accept Pending processing...");

            // For calls being disconnected, deleted and are cleaned up far enough,
            // send the response.
            if (existingCall.deleteResponsePending && (null != existingCall.rfc)) {
                boolean processed = false;
                // Certain states are eligible!
                switch (event.status()) {
                    case SIPNotification.Status.STATUS_CALL_FINISHED:
                    case SIPNotification.Status.STATUS_DELETABLE:
                        logger.atDebug().log("Generating response to DELETE call REST request");
                        eventResponse = new EventResponse(204, "", eventToClient);
                        // Remove the call from the keymap, cancel any timers in the call
                        KnownCalls.remove(existingCall.callIdStr);
                        CancelDeletableTimer(existingCall);
                        processed = true;
                        break;
                    default:
                        break;
                }
                if (processed)
                    break;
            }

            logger.atTrace().log("After DELETE processing...");

            // For DELETABLE status, arm our cleanup timer
            ProcessDeletableEvent(existingCall, event);

            // If we don't have an EventResponse, but we have a event armed for the client,
            // then wrap it up
            if (null == eventResponse && null != eventToClient) {
                logger.atTrace().log("Wrapping EventToClient in EventResponse");
                eventResponse = new EventResponse(-1, "", eventToClient);
            }

        } while (false);

        logger.atTrace().log("After status processing, on to response/event processing...");

        // Generate a client event, if called for
        do {
            // No event, response
            if (null == eventResponse) {
                logger.atDebug().log("Nothing to send client, eventResponse is null");
                break;
            }
            // "No-op" event or response
            if (0 == eventResponse.respCode()) {
                logger.atDebug().log("Nothing to send client, no response or event code");
                break;
            }

            if (0 < eventResponse.respCode()) {
                // REST response. There must be an rfc!
                if (null != existingCall && null != existingCall.rfc) {
                    logger.atDebug().log("Posting response to client");
                    ResponseToClient response = new ResponseToClient(existingCall.rfc.seqString(), eventResponse.response(), eventResponse.respCode());
                    ClientGW.PostToWorkQueue(response);
                    existingCall.rfc = null;
                } else {
                    logger.atWarn().log("REST response generated but no existingCall and/or rfc for sending the response!");
                }
            } else {
                if (null != eventResponse.event()) {
                    logger.atDebug().log("Posting event to client");
                    ClientGW.PostToWorkQueue(eventResponse.event());
                } else {
                    logger.atWarn().log("Event indicated but no event provided!");
                }
            }

        } while (false);
    }

    /**
     * Handle low-level softphone events.
     * Some of these are serious.
     * All of these should generate events to the client.
     *
     * @param event
     */
    void handleEvent(EventSPEvent event) {
        switch (event.type()) {
            case SIPNotification.Event.TYPE_ERROR:
                // Send a STOP to the softphone to quit receiving events.
                //softphoneObj.Stop();
                logger.atError().log("Softphone reported a serious error: {}", event.text());
                break;
            case SIPNotification.Event.TYPE_WARNING:
                logger.atWarn().log("* Warning from softphone: {}", event.text());
                break;
            default:
                logger.atDebug().log("handleEvent(): Called: '{}' ({}) Text: '{}'", event.typeText(), event.type(), event.text());
                break;
        }
        /// @todo Generate an event to the client
    }

    /**
     * Presence events. Here are some examples:
     * 
     * Placing call:    handlePresence(): Status: 4 Peer: 8001 Peer Display:  details: 'CallSetup' email:
     * On a call:       handlePresence(): Status: 4 Peer: 8001 Peer Display:  details: 'Speaking' email:
     * 
     * @param event
     */
    void handlePresence(EventSPPresence event) {
        logger.atDebug().log("handlePresence(): Status: {} Peer: {} Peer Display: {} details: '{}' email: {}",
                             event.status(), event.peerUsername(), event.peerDisplayName(),
                             event.detailsString(), event.emailString());
    }

    /**
     * Login response with SIP Credentials
     * 
     * @param lre
     */
    void handleLoginResponse(LoginResponseEvent lre)
    {
        logger.atTrace().log("CallsManager.handleLoginResponse()...");

        if (lre.responseCode() == 201) {
            logger.atDebug().log("handleLoginResponse: Setting SIP configuration");
            setSipUserConfiguration(
                lre.sipUserId(),
                lre.sipServerAddr(),
                lre.sipUserAuthId(),
                lre.sipUserAuthPw(),
                lre.sipUserDisplayName());
        } else {
            logger.atDebug().log("handleLoginRequest: LoginResponse error, not touching SIP configuration");
        }
    }

    /**
     * Handle SIP Register events.
     *
     * Notes:
     *  - Some debouncing logic is necessary during renewals.
     *  - Mizutech sends a REGISTER event "in progress" when it starts renewal. We should probably hold that up
     *
     * @param event
     */
    void handleRegister(EventSipRegister event) {
        logger.atTrace().log("handleRegister(): Status: {} User: {} line: {} reason: '{}' isMain? {}",
                             event.status(), event.user(), event.line(), event.reason(), event.isMain());
        boolean propagate = false;

        switch (event.status()) {
            
            case SIPNotification.Register.STATUS_INPROGRESS:
                logger.atDebug().log("SIP Register in progress, not propagating...");
                break;
            case SIPNotification.Register.STATUS_UNREGISTERED:
                // Propagate if we were registered
                propagate = isSipRegistered();
                isRegistered = false;
                break;
            case SIPNotification.Register.STATUS_SUCCESS:
                // We propagate successes always
                logger.atInfo().log("Successfully registered");
                propagate = true;
                isRegistered = true;
                break;
            case SIPNotification.Register.STATUS_FAILED:
                logger.atWarn().log("SIP Registration failed!");
                isRegistered = false;
                propagate = true;
            default:
                logger.atWarn().log("Unexpected status in SIP Register event.");
                break;
        }

            
        // Once we are done handling the Register event, forward any
        // significant event to the main queue.
        if (propagate) {
            SidecarMain.PostToWorkQueue(event);
        }
    }

    /**
     * Another thread wants us to run something on the CallsManager thread
     * 
     * @param exr The message with the Runnable
     */
    void handleExecuteRunnable(ExecuteRunnable exr) {
        logger.atDebug().log("handleExecuteRunnable: running something...");
        exr.action().run();
    }

    /**
     * The Softphone has sent a START event
     * 
     * @param event The Start event
     */
    void handleSPStart(EventSPStart event) {
        logger.atTrace().log("handleStart(): What: {} ({})", event.whatText(), event.what());

        switch (event.what()) {
            case SIPNotification.Start.START_API:
                isApiStarted = true;
                break;
            case SIPNotification.Start.START_SIP:
                isSipStarted = true;
                // Enable this to validate our class visibility to JVoIP
                Softphone.GetJVoIPClasses();
                break;
            default:
                logger.atWarn().log("Unexpected START event type: {}", event.whatText());
                break;
        }

        // We only propagate the start message to the main work queue
        // once we receive both the "API" and "SIP" start events.
        if (isApiStarted && isSipStarted) {
            SidecarMain.PostToWorkQueue(event);
        }
    }

    /**
     * The Softphone has sent a Stop event
     */
    void handleSPStop(EventSPStop event) {

        // For SIP shutdown, make sure everyone knows the stack is down
        // For API shutdown, shut down CallsManager
        switch (event.what()) {
            case SIPNotification.Stop.STOP_SIP:
                logger.atDebug().log("handleStop(): SIP Stack stopped");
                break;
            case SIPNotification.Stop.STOP_API:
                logger.atDebug().log("handleStop(): API Stopped, terminating CallsManager.");
                terminated = true;
                break;
            default:
                logger.atWarn().log("handleStop(): Unknown event: {} {}", event.what(), event.whatText());
                break;
        }
        // Once we are done handling the Stop event, forward it to
        // the main work queue.
        PodGateway.PostToWorkQueue(new RequestToPod("RequestToPod","signalR","Logout",SignalRGW.sessionID));
        SidecarMain.PostToWorkQueue(event);
    }

    /**
     * SysShutdown received, tell the softphone to shut down.
     *
     * @param request SysShutdown request (contents ignored)
     */
    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("handleShutdown(): Stopping softphone...");
        // Decommission the Call object
        Call.DeInit();
        softphoneObj.Stop();
    }

}

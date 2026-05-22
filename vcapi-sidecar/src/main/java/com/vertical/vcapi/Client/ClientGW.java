package com.vertical.vcapi.Client;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;

import com.vertical.vcapi.SidecarMain;
import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.Util.SignalR.*;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Client.JavalinGW;
import com.vertical.vcapi.Pod.PodGateway;
import com.vertical.vcapi.Calls.CallsManager;

/**
 * The ClientGW class is a Runnable which wraps the interface to the Client
 *
 * This class implements the intial "web service" for the client. The main
 * purpose is to route requests to their appropriate handler, which may
 * be local or remote.
 *
 * This Runnable services a work queue of incoming REST requests outgoing 
 * REST responses and asynchronous events.
 */
public class ClientGW implements Runnable {
    private static final String thisClassStr = ClientGW.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    /* Static stuff */
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static int queueOverflowCount = 0;
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

    // Whether the NATS bits got loaded
    private static boolean IsNatsLoaded = false;

    //  - To-Do queue of requests and events to process on the Pod gateway's thread
    private static LinkedBlockingQueue<WorkQueueItem> clientWorkQueue = null;

    // The Javalin instance
    private JavalinGW javalinGW;

    // The NATS Gateway instance
    private NatsGW natsGW = null;
    private CompletableFuture<Void> fut_NatsGW;

    // Jackson databind object mapper for JSON parsing
    private ObjectMapper objectMapper;

    // Sequence number of current request. Empty if no request
    private String activeSeqNoString;

    /* Instance variables */
    private volatile boolean terminated = false;

    private String sessionId = null;
    private Boolean isLoggedIn = false;

    /**
     * Static initialization. The main sidecar thread calls this function
     * during sidecar initialiation. Perform static initialization here,
     * along with any necessary instantiations. Connection parameters 
     * are provided with the constructor.
     */
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        logger.atTrace().log("ClientGW.Init() entered.");

        // Create our bounded blocking work queue
        clientWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);

        // Call JavalinGW.Init()
        JavalinGW.Init();

        // Call NatsGW.Init() and note whether it succeeded
        IsNatsLoaded = NatsGW.Init();
        if (!IsNatsLoaded) {
            logger.atError().log("Fatal: NATS Server image failed to load.");
        }
        logger.atTrace().log("ClientGW.Init() completed.");
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atDebug().log("Sending ClientGW a SysShutdown");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
    }

    /**
     * Post to the ClientGW work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        if (null != clientWorkQueue) {
            try {
                if (clientWorkQueue.offer(element)) {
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

    /**
     * Constructor:
     *  - Define any necessary parameters to open connection(s)
     *  - Our Run() method starts automatically
     */
    public ClientGW() {
        logger.atTrace().log("ClientGW() CTOR");

        activeSeqNoString = "";

        // Create a persistent JSON ObjectMapper
        objectMapper = new ObjectMapper();

        // Start Javalin, which uses its own threading
        javalinGW = new JavalinGW(this);

        // If we have a NATS Server binary loaded, then start it up.
        if (IsNatsLoaded) {
            natsGW = new NatsGW(this);
            fut_NatsGW = CompletableFuture.runAsync(natsGW, SidecarMain.GetExecutorService());

            // Send a message to NatsGW to start it
            logger.atDebug().log("Sending 'start' to NatsGW...");
            NatsGW.PostToWorkQueue(new NATSServiceRequest("start", ""));
        }

        logger.atTrace().log("ClientGW() CTOR exiting");
    }

    /**
     * Public methods for the class
     */

    /**
     * Private methods for the class
     */

    private static boolean queueCrashed = false;    // Flag to limit "queue crashed" logs

    /**
     * run() method for runnable - Service the work queue until terminated.
     */
    @Override
    public void run() {
        logger.atTrace().log("ClientGW.run() entered.");

        // Do any thread initialization

        // Main thread loop
        while (!terminated) {
            try {

                // Wait on something from the work queue
                WorkQueueItem element = null;
                boolean queueFailed = false;

                try {
                    // This permanently blocks until something is posted
                    // to the queue. If you want to wake this up, create a new
                    // message and create a handler for it (see SysShutdown)
                    element = clientWorkQueue.take();
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                        case LoginResponseEvent lre -> handleLoginResponse(lre);
                        case RequestFromClient req  -> handleClientRequest(req);
                        case RequestToCallsManager rcm  -> handleCallsManagerRequest(rcm);
                        case ResponseToClient resp  -> handleClientResponse(resp);
                        case EventToClient etc      -> handleEventToClient(etc);
                        case SysShutdown shut       -> handleShutdown(shut);
                        default                     -> logger.atWarn().log("Unhandled Client event! '{}'", element.toString());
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
                    logger.atError().log("Exception in ClientGW.run(): {}", e.getMessage());
                }
            } // catch
        } // while

        // We are being terminated, so terminate....

        // Tell NatsGW to shutdown, then block on its completable future.
        logger.atInfo().log("ClientGW.run(): Shutting down NATS...");
        try {
            NatsGW.Shutdown("Sidecar Shutdown", true);
            logger.atDebug().log("Waiting for NatsGW at join()...");
            fut_NatsGW.join();
        } catch (Exception e) { logger.atWarn().log("Exception shutting down NatsGW - {}: {}", e.getCause(), e.getMessage()); }

        logger.atDebug().log("Proceeding with ClientGW shutdown.");

        // Clear the work queue to be nice about it.
        clientWorkQueue.clear();

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("ClientGW.run() exiting.");

    }

    /**
     * Message Handlers
     */

    /**
     * Login response with SIP credentials and anything else the client needs!
     * 
     * @param lre
     */
    void handleLoginResponse(LoginResponseEvent lre)
    {
        logger.atTrace().log("ClientGW.handleLoginResponse() entered...");
        if (activeSeqNoString.isEmpty()) {
            logger.atWarn().log("Login response received without a request");
            return;
        }
        sessionId = (null == lre.sessionId()) ? "" : lre.sessionId();
        if (!sessionId.isEmpty()) {
            isLoggedIn = true;
        }
        logger.atInfo().log("User LoginResponse, status: {}, session ID: '{}'  isLoggedIn: {}", lre.statusStr(), (null != sessionId)?sessionId:"null", isLoggedIn);

        // Unless something else needs to be done, just forward to Javalin
        LoginResponseEvent newLre = new LoginResponseEvent(
            activeSeqNoString,
            lre.statusStr(),
            lre.responseCode(),
            lre.sessionId(),
            lre.sipServerAddr(),
            lre.sipUserId(),
            lre.sipUserAuthId(),
            lre.sipUserAuthPw(),
            lre.sipUserDisplayName());
        activeSeqNoString = "";
        javalinGW.ProcessClientResponse(newLre);
    }

    /**
     * Process a request from the client. These requests are for everything except /vcapi/calls
     * 
     * @param request Generic /vcapi request
     */
    private void handleClientRequest(RequestFromClient request) {
        int responseCode = 500;
        String payload = "{ \"status\": \"error\", \"reason\": \"server error\" }\r\n";

        // Convenient once-only loop to break out
        do {
            // If we already have an active request then reject this one.
            if (!activeSeqNoString.isEmpty()) {
                logger.atWarn().log("Overlapping client requests not allowed yet!");
                responseCode = 409;
                payload = "{ \"status\": \"error\", \"reason\": \"request pending\" }\r\n";
                break;
            }

            logger.atDebug().log("ClientGW.handleClientRequest: Processing {}...", request.path());

            /// @todo Smarter Filter based on path (stem search!) You need to implement DELETE /vcapi/login/{session-id}
            switch (request.path()) {
                case null:
                case "":
                    logger.atWarn().log("Client request path is empty or null");
                    responseCode = 400;
                    payload = "{ \"status\": \"error\", \"reason\": \"bad request\" }\r\n";
                    break;

                case "/vcapi/login":
                case "/vcapi/login/":
                    /// @todo If this is a GET method we should do something different
                    if (isLoggedIn) {
                        responseCode = 409;
                        payload = "{ \"status\": \"error\", \"reason\": \"already logged in\" }\r\n";
                        break;
                    }
                    try {
                        JsonNode root = objectMapper.readTree(request.body());
                        LoginRequest loginRequest = new LoginRequest();

                        loginRequest.requestType = root.path("requestType").asString();
                        loginRequest.deviceID = SidecarMain.MacAddress;
                        loginRequest.firstname = root.path("firstname").asString();
                        loginRequest.lastname = root.path("lastname").asString();
                        loginRequest.eID = root.path("eID").asString();
                        loginRequest.role = root.path("role").asString();
                        loginRequest.manager = root.path("manager").asBoolean();

                        PodGateway.PostToWorkQueue(new RequestToPod("RequestToPod", "Login", "signalR", loginRequest));
                        activeSeqNoString = request.seqString();
                        responseCode = 0;

                    } catch (Exception e) { logger.atWarn().log("Malformed request: {}", request.body()); }
                    break;

                case "/vcapi/calls":
                case "/vcapi/calls/":
                    // These requests should not route here!
                    logger.atWarn().log("/vcapi/calls request routed to ClientRequest instead of CallsManagerRequest. Ignored!");
                    break;

                default:
                    logger.atWarn().log("Unrecognized client request path: {}", request.path());
                    responseCode = 400;
            }
        } while (false);

        // If the response code is anything but zero, send the response to Javalin, we rejected the request
        if (0 != responseCode) {
            javalinGW.ProcessClientResponse(new ResponseToClient(request.seqString(), payload, responseCode));
        }
    }

    /**
     * Process a /vcapi/calls request from the client. These target the CallsManager
     * 
     * @param request
     */
    private void handleCallsManagerRequest(RequestToCallsManager request) {
        int responseCode = 500;
        String payload = "{ \"status\": \"error\", \"reason\": \"server error\" }\r\n";

        // Convenient one-time loop for easy break out
        do {
            // Stop if not logged in
            if (!isLoggedIn) {
                responseCode = 403;
                payload = "{ \"status\": \"error\", \"reason\": \"not logged in\" }\r\n";
                break;
            }

            // If we already have an active request then reject this one.
            if (!activeSeqNoString.isEmpty()) {
                logger.atWarn().log("Overlapping client requests not allowed.");
                responseCode = 409;
                payload = "{ \"status\": \"error\", \"reason\": \"request pending\" }\r\n";
                break;
            }

            // Add any other checks here before posting to CallsManager

            logger.atDebug().log("ClientGW.handleCallsManagerRequest: Forwarding {} to CallsManager", request.path());

            try {
                CallsManager.PostToWorkQueue(request);
                activeSeqNoString = request.seqString();
                responseCode = 0;
            } catch (Exception e) { logger.atWarn().log("Error posting to CallsManager work queue: {}", e.getMessage()); }
        } while (false);

        // If the response code is anything but zero, send the response to Javalin, we rejected the request
        if (0 != responseCode) {
            javalinGW.ProcessClientResponse(new ResponseToClient(request.seqString(), payload, responseCode));
        }
    }

    /**
     * Process the response for the active request. The active request is cleared.
     * 
     * @param response
     */
    private void handleClientResponse(ResponseToClient response) {
        // Forward the response to Javalin once we check it out.
        if (activeSeqNoString.isEmpty()) {
            logger.atWarn().log("Client response received without a request");
            return;
        }
        activeSeqNoString = "";
        javalinGW.ProcessClientResponse(response);
    }

    /**
     * Handle Client Events by forwarding them directly to NATS
     *
     * @param event The Client Event
     */
    private void handleEventToClient(EventToClient event) {
        NatsGW.PostToWorkQueue(event);
    }

    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("Starting {}.run() termination.", thisClassStr);

        terminated = true;
    }
}

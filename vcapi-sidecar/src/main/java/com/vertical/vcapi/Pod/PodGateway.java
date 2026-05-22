package com.vertical.vcapi.Pod;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;

import org.json.JSONObject;
import org.slf4j.Logger;

import com.vertical.vcapi.Calls.CallsManager;
import com.vertical.vcapi.Client.ClientGW;
import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.WorkQueue.*;

import netscape.javascript.JSObject;

/**
 * The PodGateway class is a Runnable which wraps the interface to the Pod
 *
 * The Pod provides the intelligence for the sidecar, including all
 * configuration and user features.
 *
 * This Runnable services a work queue of incoming and outgoing messages
 * to the Pod. Incoming work from the Pod is captured from the Listener and
 * posted to the queue. Requests to the Pod are made from other components
 * and routed to the Pod.
 */

public class PodGateway implements Runnable {
    private static final String thisClassStr = PodGateway.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    /* Static stuff */
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static int queueOverflowCount = 0;
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

    //  - To-Do queue of requests and events to process on the Pod gateway's thread
    private static LinkedBlockingQueue<WorkQueueItem> podWorkQueue = null;

    /* Instance variables */
    // Work queue overflow monitors
    private volatile boolean terminated = false;

    // Sequence number of an outstanding request
    private String requestSeq = "";

    /**
     * Static initialization. The main sidecar thread calls this function
     * during sidecar initialiation. Perform static initialization here,
     * along with any necessary instantiations. Connection parameters 
     * are provided with the constructor.
     */
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);

        // Create our bounded blocking work queue
        podWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);
        logger.atTrace().log("PodGateway.Init() completed.");
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atDebug().log("PodGateway shutdown requested.");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
    }

    /**
     * Post to the PodGateway work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        logger.atTrace().log("received new message with type " + element.getClass().toString());
        if (null != podWorkQueue) {
            try {
                if (podWorkQueue.offer(element)) {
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
            logger.atWarn().log("Attempt to post to uninitialized PodGateway work queue.");
        }
        return res;
    }

    /**
     * Constructor:
     *  - Define any necessary parameters to open connection(s)
     *  - Our Run() method starts automatically
     */
    public PodGateway() {
        logger.atTrace().log("PodGateway() CTOR");

        // Initiate the connection open here, or at the beginning of run()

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
        logger.atTrace().log("PodGateway.run() entered.");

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
                    element = podWorkQueue.take();
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                        case LoginResponseEvent lre -> handleLoginResponse(lre);
                        case RequestToPod req       -> handlePodRequest(req);
                        case ResponseFromPod resp   -> handlePodResponse(resp);
                        case SysShutdown shut       -> handleShutdown(shut);
                        default                     -> logger.atWarn().log("Unhandled Softphone event! '{}'", element.toString());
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
                    logger.atError().log("Exception in PodGateway.run(): {}", e.getMessage());
                }
            } // catch
        } // while

        // We are being terminated, so terminate....

        // Clear the work queue to be nice about it.
        podWorkQueue.clear();

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("PodGateway.run() exiting.");

    }

    /**
     * Message Handlers
     */

    /**
     * Login response received from the Pod. We process this in
     * the following sequence:
     *  - Forward the message to CallsManager to start the Softphone
     *  - Forward the message to ClientGW
     * 
     * @param event Login response from Pod
     */
    void handleLoginResponse(LoginResponseEvent lre) {
        logger.atTrace().log("PodGateway.handleLoginResponse()...");
        if (!requestSeq.isEmpty()) {
            // Add the request sequence to a new response.
            LoginResponseEvent newLre = new LoginResponseEvent(
                requestSeq,
                lre.statusStr(),
                lre.responseCode(),
                lre.sessionId(),
                lre.sipServerAddr(),
                lre.sipUserId(),
                lre.sipUserAuthId(),
                lre.sipUserAuthPw(),
                lre.sipUserDisplayName());
            requestSeq = "";
            CallsManager.PostToWorkQueue(newLre);
            ClientGW.PostToWorkQueue(newLre);
        }
        else {
            logger.atWarn().log("LoginResponse received without request.");
        }
    }

    /**
     * Generic request received from the Pod.
     * @param request
     */
    private void handlePodRequest(RequestToPod request) {
        // Process outgoing requests to the Pod
        logger.atTrace().log("Handling request to pod with method " + request.method());
        if (!requestSeq.isEmpty()) {
            logger.atWarn().log("Pending request already posted to pod.");
            return;
        }
        if("signalR".equals(request.destination()))
        {
            // Save the sequence number for the response
            requestSeq = request.what();
            //handle signalR request
            //convert to signalR request?
            logger.atInfo().log("Posting request {} to signalR queue: {}:{}", requestSeq, request.method(), request.payload());
            RequestToSignalR srr = new RequestToSignalR("RequestToSignalR",request.method(),request.payload());
            SignalRGW.PostToWorkQueue(srr);
        }
        else
        {
            //REST request? somehow?
        }

        
    }

    private void handlePodResponse(ResponseFromPod response) {
        // Handle responses from the Pod here
        logger.atTrace().log("Handling response from Pod");
        switch(response.what())
        {
            case "LoginResponse":
                //not using this right now
                break;
                default:
                    break;
        }
    }

    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("Terminating PodGateway...");
        terminated = true;
    }
}

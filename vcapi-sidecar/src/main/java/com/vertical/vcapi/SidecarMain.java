package com.vertical.vcapi;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.json.JSONObject;
import org.slf4j.Logger;
import tools.jackson.databind.*;

import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.Calls.CallsManager;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Pod.*;
import com.vertical.vcapi.Util.SignalR.*;
import com.vertical.vcapi.Client.*;
import com.vertical.vcapi.JVoIP;

/**
 * Main Sidecar Class - main() entry point
 *
 * Responsible for bootstrapping the other services in the sidecar.
 * Spins the main work queue service thread.
 *
 * @todo -
 *      - Make services restartable
 *
 */
public class SidecarMain implements Runnable {
    private static final String thisClassStr = SidecarMain.class.getName();
    private static Logger logger = null;      // Initialize this after LoggerUtil.Init()!
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    /* Common properties file for app */
    public static final String PropertiesFilename = "sidecar-config.properties";

    /* Static work queue stuff */
    private static final long WorkQueueTimeoutPeriodMsec = 10000;    // For sanity purposes only
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static int QueueOverflowCount = 0;

    private static SidecarMain m_this = null;
    private static boolean terminated = false;

    // CallsManager runnable
    private CallsManager m_CallsManager = null;
    private CompletableFuture<Void> fut_CallsManager;

    private SignalRGW m_SRGW = null;
    private CompletableFuture<Void> fut_SRGW;

    // Management variables for the PodGateway
    private PodGateway m_PodGateway = null;
    private CompletableFuture<Void> fut_PodGateway;

    // ClientGW runnable
    private ClientGW m_ClientGW = null;
    private CompletableFuture<Void> fut_ClientGW;

    // JVoIP runnable
    private JVoIP m_JVoIP = null;
    private CompletableFuture<Void> fut_JVoIP;

    private static ExecutorService VirtualThreadExecutor = null;
    private static CompletableFuture<Void> mainThreadFuture = null;

    // Sidecar work queue of requests, responses, events, and whatnot
    private static LinkedBlockingQueue<WorkQueueItem> workQueue;

    public static String MacAddress;

    public static void main(String[] args) {
        // LoggerUtil.Init() is responsible for initializing the Jul-to-Slf4j logging bridge.
        LoggerUtil.Init();

        LoggerUtil.setRootLevel(LoggerUtil.DEFAULT_LEVEL);
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        logger = LoggerUtil.getLogger(thisClassStr);
        logger.atInfo().log("SidecarMain main()");

        CreateShutdownHook();       // Catch TERM-CTRL/C to initiate clean shutdown

        // Parse the command line arguments into a hash table
        AppCmdArgs.parseCommandArguments(args);

        // Create the work queue
        workQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);

        // Create a Virtual Thread executor which all our threads will run off
        VirtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();

        // Initialize our infrastructure, which forks to launch everything else.
        mainThreadFuture = CompletableFuture.runAsync(new SidecarMain(), VirtualThreadExecutor);

        // 
        /// @note use the following to "self-exit" after a period of time.
        //logger.atInfo().log("SidecarMain main() waiting for 20 seconds.");
        //try {
        //    Thread.sleep(20000);
        //} catch (Exception e) {}
        //logger.atInfo().log("SidecarMain main() sending Shutdown to main Runnable...");
        //Shutdown("Shutdown test", false);

        logger.atInfo().log("SidecarMain main() waiting for main thread...");
        mainThreadFuture.join();
        logger.atInfo().log("SidecarMain main() exiting...");

    }

    /**
     * Post to the SidecarMain work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        if (null != workQueue) {
            try {
                if (workQueue.offer(element)) {
                    res = true;
                }
                else {
                    if (QueueOverflowLogLimit >= QueueOverflowCount) {
                        QueueOverflowCount++;
                        logger.atWarn().log("#{}: Failed to post '{}' event to work queue", QueueOverflowCount, element.getClass().toString());
                    }
                }
            } catch (Exception e) { logger.atError().log("Exception attempting to post {} event to work queue.", element.getClass().toString()); }
        } else {
            logger.atWarn().log("Attempt to post to uninitialized ClientGW work queue.");
        }
        return res;
    }

    /**
     * This function posts the given work queue item to every high-level
     * work queue: SidecarMain, PodGateway, ClientGW, and CallsManager. These
     * entities are responsible for propagation to subsystems.
     * 
     * @param element Generic work queue item
     */
    public static void BroadcastToWorkQueues(WorkQueueItem element) {
        SidecarMain.PostToWorkQueue(element);
        PodGateway.PostToWorkQueue(element);
        ClientGW.PostToWorkQueue(element);
        CallsManager.PostToWorkQueue(element);
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atDebug().log("SidecarMain shutdown requested.");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
    }

    /**
     * Get the Sidecar's ExecutorService of Virtual Threads. Clients are free to
     * wrap the service and pass as a thread pool to other services, like Javalin.
     * 
     * @return VirtualThreadExecutor, check for null!
     */
    public static ExecutorService GetExecutorService() {
        return VirtualThreadExecutor;
    }

    /**
     * Constructor:
     *  - Create the output queue to the client
     *  - Start our worker thread
     */
    public SidecarMain() {
        logger.atInfo().log("SidecarMain() CTOR");
    }

    /**
     * Main work queue thread.
     *
     * All other services are launched from this thread.
     * Poll the work queue with a timeout, dispatch to handlers.
     */
    @Override
    public void run() {
        try {
            logger.atTrace().log("SidecarMain.run() entered.");

            // Initialize any of our stuff

            // Initialize the Client Gateway
            ClientGW.Init();

            // Initialize the Pod Gateway
            PodGateway.Init();

            SignalRGW.Init();
            // Initialize the softphone
            CallsManager.Init();

            // Initialize and instantiate the JVoIP validator
            JVoIP.Init();
            m_JVoIP = new JVoIP();
            fut_JVoIP = CompletableFuture.runAsync(m_JVoIP);

            // Create the softphone, it will wait for credentials
            m_CallsManager = new CallsManager();
            fut_CallsManager = CompletableFuture.runAsync(m_CallsManager, VirtualThreadExecutor);

            // Instantiate the Pod Gateway with the connection parameters
            m_PodGateway = new PodGateway(/* Connection parameters here */);
            fut_PodGateway = CompletableFuture.runAsync(m_PodGateway, VirtualThreadExecutor);

            m_SRGW = new SignalRGW();
            fut_SRGW = CompletableFuture.runAsync(m_SRGW,VirtualThreadExecutor);
            // Client Gateway
            m_ClientGW = new ClientGW( /* Any client parameters here */);
            fut_ClientGW = CompletableFuture.runAsync(m_ClientGW, VirtualThreadExecutor);

            MacAddress = NetworkAddress.GetAddress("mac");

            // Main thread loop
            while (!terminated) {
                WorkQueueItem element;

                try {
                    // Wait on something from the work queue, with timeout
                    element = workQueue.poll(WorkQueueTimeoutPeriodMsec, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) { element = null; }

                // Use pattern matching of the different record types and dispatch
                if (element != null) {
                    switch (element) {
                        case LoginResponseEvent lre         -> handleLoginResponse(lre);
                        case EventCDR cdr                   -> handleCDR(cdr);
                        case EventFromPod pe                -> handlePodEvent(pe);
                        case EventFromSP spe                -> handleSoftphoneEvent(spe);
                        case EventSipRegister esip          -> handleSipRegister(esip);
                        case EventSPStart espstrt           -> handleSPStart(espstrt);
                        case EventSPStop espstop            -> handleSPStop(espstop);
                        case RequestFromClient crq          -> handleClientReq(crq);
                        case ResponseToClient crsp          -> handleClientResp(crsp);
                        case RequestToPod prq               -> handlePodRequest(prq);
                        case ResponseFromPod prsp           -> handlePodResponse(prsp);
                        case SysShutdown shut               -> handleShutdown(shut);
                        default                             -> logger.atWarn().log("Unhandled work queue item! '{}'", element.toString());
                    }
                }
                else {
                    // logger.atTrace().log("timeout...");
                    Thread.sleep(1);        // In case the queue is broken
                }

                // Do any timer related work, if necessary
            }
        } catch(Exception e) {
            e.printStackTrace();
            if (!terminated) logger.atError().log("Fatal Exception in SidecarMain.run(): '{}'", e.getMessage());
        }
        // Shutdown logic begins. Send a stop() to all classes with runnables.
        CallsManager.Shutdown("Main Shutdown", false);
        PodGateway.Shutdown("Main Shutdown", false);
        ClientGW.Shutdown("Main Shutdown", false);
        JVoIP.Shutdown("Main Shutdown", false);

        // Collect a list of CompletableFutures from our runnables
        final List<CompletableFuture<Void>> futures = List.of(
            fut_CallsManager, fut_PodGateway, fut_ClientGW, fut_JVoIP
        );

        // Create a master CompletableFuture incorporating the others
        CompletableFuture<Void> allFutures = CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));

        logger.atInfo().log("SidecarMain.run(): Waiting for threads to finish...");

        // When all futures complete, shut down everything.
        allFutures.thenRun(() -> {
            logger.atInfo().log("SidecarMain.run(): All threads/runnables have finished. Wrapping up.");

            // Clear the work queue
            workQueue.clear();
            logger.atInfo().log("SidecarMain.run() terminating.");
            mainThreadFuture.complete(null);
            })
        .orTimeout(10, TimeUnit.SECONDS)
            .exceptionally(ex -> {
                logger.atError().log("SidecarMain.run(): Thread shutdown timed out or failed: '{}'", ex.getMessage());

                // Log which futures are still not done for debugging
                long pendingCount = futures.stream()
                    .filter(f -> !f.isDone())
                    .count();
                logger.atError().log("SidecarMain.run(): Number of outstanding threads: {}", pendingCount);

                workQueue.clear();
                logger.atInfo().log("SidecarMain.run() terminating with timeouts");
                mainThreadFuture.complete(null);
                return null;
            })
        .join();

        logger.atInfo().log("SidecarMain.run() exiting.");
    }

    /**
     * Notification handler for the parent when the runnable exits
     */
    public CompletableFuture<Void> onExit() {
        return mainThreadFuture;
    }

    /**
     * Return the workqueue so producers can post to it.
     *
     * @return The main Sidecar work queue
     */
    public static LinkedBlockingQueue<WorkQueueItem> getWorkQueue() {
        return workQueue;
    }

    /**
     * Handlers for the various messages in the work queue
     *
     * These are all templates or prototypes that need to be filled out
     */

    /**
     * Login response received from the Pod. 
     * 
     * @param event Login response from Pod
     */
    void handleLoginResponse(LoginResponseEvent lre) {
        logger.atTrace().log("SidecarMain.handleLoginResponse()...");
    }

    /**
     * A CDR Record for a client call received
     *
     * @param event
     */
    void handleCDR(EventCDR event) {
        logger.atDebug().log("handleCDR(): Called: "+event.calledParty()+" Caller: "+event.callerParty());
    }

    void handleSipRegister(EventSipRegister event) {
        logger.atDebug().log("handleSipRegister(): Status: "+event.status()+" User: "+event.user()+" line: "+event.line()+" reason: '"+event.reason()+"' isMain? "+event.isMain());
    }

    void handleSPStart(EventSPStart event)
    {
        logger.atDebug().log("handleSPStart(): What: "+event.whatText()+" ("+event.what()+")");
    }

    void handleSPStop(EventSPStop event)
    {
        logger.atDebug().log("handleStop(): What: "+event.whatText()+" ("+event.what()+")");
    }

    /**
     * A REST request was received from the client
     *
     * @param request
     */
    void handleClientReq(RequestFromClient request)
    {
        logger.atDebug().log("handleClientReq what: "+request.body());
    }

    /**
     * A REST response to be sent to the client
     *
     * @param response
     */
    void handleClientResp(ResponseToClient response)
    {
        logger.atDebug().log("handleClientResp seqString {} payload {}", response.seqString(), response.payload());
    }

    /**
     * An asynchronous event was received from the Pod
     *
     * Dispatch the event to whatever service handles it.
     *
     * @param event
     */
    void handlePodEvent(EventFromPod event)
    {
        logger.atDebug().log("handlePodEvent what: "+event.what());
    }

    /**
     * A REST request is to be sent to the Pod
     *
     * Track and send this request to the Pod
     *
     * @param request
     */
    void handlePodRequest(RequestToPod request)
    {
        logger.atDebug().log("handlePodRequest what: "+request.what());
    }

    /**
     * A REST response was received from the Pod
     *
     * Associate response with request and dispatch
     *
     * @param response
     */
    void handlePodResponse(ResponseFromPod response)
    {
        logger.atDebug().log("handlePodResponse  what: "+response.what());
    }

    /**
     * An event was received from the Softphone
     *
     * Dispatch to wherever it needs to go
     *
     * @param request
     */
    void handleSoftphoneEvent(EventFromSP event)
    {
        logger.atDebug().log("handleSoftphoneEvent what: "+event.what());
    }
//TODO: this needs to be called by somebody
  /*  void handleLoginRequest(LoginRequest lr)
    {
        //how is this request going to be received from the client?
        SignalRGW.PostToWorkQueue(new RequestToSignalR("RequestToSignalR", "Login", lr.ToString());
    }*/
    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("Initiating {}.run() termination...", thisClassStr);
        terminated = true;
    }

    /**
     * The main() function or similar should call this function to set up a Java
     * ShutdownHook to run if a terminate signal is received.
     * 
     * All our hook has to do is send a SysShutdown to SidecarMain and it will
     * shut down all of the other Runnables.
     */
    private static void CreateShutdownHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.atInfo().log("TERM received, sending SysShutdown.");
            SidecarMain.PostToWorkQueue(new SysShutdown("TERM Signal", true));
        }, "Shutdown-Thread"));
    }


}

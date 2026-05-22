package com.vertical.vcapi.Util;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.UUID;

import org.json.JSONObject;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.slf4j.LoggerFactory;
import io.reactivex.rxjava3.core.Single;

import com.microsoft.signalr.HubConnection;
import com.microsoft.signalr.HubConnectionBuilder;
import com.vertical.vcapi.SidecarMain;
import com.vertical.vcapi.Calls.CallsManager;
import com.vertical.vcapi.Pod.PodGateway;
import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.Util.SignalR.*;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Client.NatsGW;

/**
 * The SignalRGW wraps the SignalR interface for clients
 * who want access to SignalR. This module provides 
 * public interfaces to do the following:
 *
 *      - Create new private or public HubConnections
 *      - Find existing public HubConnections
 *      - Establish subscriptions to hub methods
 */
public class SignalRGW implements Runnable {
    private static final String thisClassStr = SignalRGW.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = "INFO";

    // Access the  SignalR Logger
    private static final Logger SignalrLogger = (Logger) LoggerFactory.getLogger("com.microsoft.signalr");
    private static final String SignalrDefaultLogLevel = "WARN";

    private static final String PodServerIpKeyString = "pod-ip";
    private static final String PodServerDefaultIp = "127.0.0.1";
    private static final String PodServerPortKeyString = "pod-port";
    private static final String PodServerDefaultPort = "5172";

    private static final long HandshakeTimeoutDefaultMsec = 15000; // Could parameterize
    private static final long HandshakeKeepaliveIntervalDefaultMsec = 10000;
    private static final long ServerTimeoutDefaultMsec = 5000;

    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static SignalRGW _this = null;
    public static String signalRSessionID;
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

    //  - To-Do queue of SignalR messages, in and out
    private static LinkedBlockingQueue<WorkQueueItem> signalrWorkQueue;

    /* Instance variables */
    // Work queue overflow monitors
    private static int queueOverflowCount = 0;
    private static final int QueueOverflowLogMax = 100;
    private volatile boolean terminated = false;
    public static String sessionID;
    private static boolean queueCrashed = false; 
    private static HubConnection hubConnection;

    private String PodIp;
    private int PodPort;
    private boolean isConnected;

    /**
     * Constructor
     */
    public SignalRGW() {
        // Resolve the Pod IP, either default or through App registry
        PodIp = AppCmdArgs.getOrDefault(PodServerIpKeyString, PodServerDefaultIp);
        String PodPortStr = AppCmdArgs.getOrDefault(PodServerPortKeyString, PodServerDefaultPort);
        // If port is borked, use the default
        try {
            PodPort = Integer.parseInt(PodPortStr);
            // Only allow between 5000 and 5999
            if (PodPort < 5000 || PodPort > 5999) {
                throw new IllegalArgumentException("Port must be between 5000 and 5999.");
            }
        } catch (Exception e) {
            logger.atWarn().log("Illegal {} argument: {}", PodServerPortKeyString, e.getMessage());
            PodPort = Integer.parseInt(PodServerDefaultPort);
        }

        // Determine the local IP address which routes to the pod. We may be on VPN!
        String bindAddress = "";
        try {
                bindAddress = NetworkAddress.getLocalRoutingAddress(PodIp);
                logger.atDebug().log("Local bind IP: {}", bindAddress);
            } catch (Exception e) { logger.atWarn().log("Exception getting local bind IP: cause:'{}' class:'{}' msg:'{}'", e.getCause(), e.getClass(), e.getMessage()); }

        try {
            JSONObject connectionparams = GetConnectionParams();

            // (The original code)
            //setup signalR 
            //hubConnection = HubConnectionBuilder.create(connectionparams.getString("url"))
            //        .build();

            // Making sure we bind to the correct local IP requires some magic.
            // We have the BoundSocketFactory class which does all the magic
            // with okhttp3
            InetAddress tunnelIp = InetAddress.getByName(bindAddress);

            hubConnection = HubConnectionBuilder
                    .create(connectionparams.getString("url"))
                    /// @todo Need a handler for the following?
                    .withHandshakeResponseTimeout(HandshakeTimeoutDefaultMsec)
                    .withKeepAliveInterval(HandshakeKeepaliveIntervalDefaultMsec)
                    //.withServerTimeout(ServerTimeoutDefaultMsec)      // This expects a periodic message from the server
                    .setHttpClientBuilderCallback(builder -> {
                        // This 'builder' is the one SignalR will use for 
                        // both the Negotiate (HTTP) and WebSocket transport.
                        builder.socketFactory(new BoundSocketFactory(tunnelIp));
                    })
                    //.setHttpClient(new OkHttpHttpClient(customClient)) // Custom wrapper
                    .build();

            /* SignalR Actions follow */

            hubConnection.on("SessionID", (message) -> {
                logger.atInfo().log("New sessionID message: " + message.sessionID );
                handleSessionID(message);

            }, SessionIDResponse.class);
            hubConnection.on("LoginResponse", (message) -> {
                logger.atInfo().log("New signalR message: " + message );
                handleLoginResponse(message);

            }, LoginResponse.class);

            //todo: implement bindsessionID response and handler
            //hubConnection.on("StoreStatus", //TODO);
            //TODO: hubConnection.onClosed(callback);
            logger.atInfo().log("Connecting to SignalR Gateway at " + connectionparams.getString("url"));

            Boolean ret = hubConnection.start().blockingAwait(10000,TimeUnit.MILLISECONDS);
            logger.atInfo().log("Connected to signalR Gateway =" + ret);
            isConnected = true;

        } catch (Exception e) {
            /// @todo Flag that this instance is defunct
            logger.atWarn().log("Exception establishing SignalR connection: {}", e.getMessage());
            isConnected = false;
        }
    }

    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        SignalrLogger.setLevel(Level.toLevel(SignalrDefaultLogLevel));

        // Create our bounded blocking work queue
        signalrWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);
        logger.atTrace().log("SignalRGateway.Init() completed.");
    }

    /**
     * Post to the SignalRGW work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        if (null != signalrWorkQueue) {
            try {
                if (signalrWorkQueue.offer(element)) {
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
     * @note
     *  When creating a new HubConnection:
     *      - Register an onClosed() method
     */
    /**
     * Runnable main routine
     */
    @Override
    public void run() {
           logger.atTrace().log("SignalRGW.run() entered.");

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
                    element = signalrWorkQueue.take();
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                      case RequestToSignalR req -> handleSendSignalRMessage(req);
                      //  case EventFromSignalR req -> handleReceieveSignalRMessage(req);

                      default -> logger.atWarn().log("Unhandled signalR event! '{}'", element.toString());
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
                    logger.atError().log("Exception in SignalRGateway.run(): {}", e.getMessage());
                }
            } // catch
        } // while

        // We are being terminated, so terminate....

        // Clear the work queue to be nice about it.
        signalrWorkQueue.clear();

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("signalrgw.run() exiting.");

    }

    /**
     * Send a request over SignalR and set up a CompletableFuture
     * to handle the result of the send.
     *
     * @param request
     */
    private void handleSendSignalRMessage(RequestToSignalR request) {
 
        if (isConnected) {
            logger.atDebug().log("Sending request: {} {}", request.method(), request.payload());

            CompletableFuture<Object> future = new CompletableFuture<>();
            try {
                hubConnection.invoke(Object.class,request.method(),request.payload())
                             .subscribe(
                                result -> future.complete(result),  // onNext
                                error -> future.completeExceptionally(error) // onError
                             );

                // Handle the result asynchronously (Non-blocking)
                future.thenAccept(result -> {
                    logger.atTrace().log("Request successful: {}", result);
                }).exceptionally(e -> {
                    logger.atWarn().log("Exception sending request: {}", e.getMessage());
                    return null;
                });
            } catch (Exception e) { logger.atWarn().log("Exception sending request: {}", e.getMessage()); }
        } else {
            logger.atDebug().log("SignalR connection down, dropping request.");
        }
    }


    private JSONObject GetConnectionParams()
    {
        //TODO: implement getting connection params
        StringBuilder builder = new StringBuilder(64);
        builder.append("http://").append(PodIp).append(":").append(PodPort).append("/eventshub");
        String url = new String(builder);

        JSONObject params = new JSONObject();
        params.put("url", url);
        return params;
    }

    private static void handleSessionID(SessionIDResponse sessionID)
    {
        logger.atDebug().log("SessionIDResponse: {}", sessionID.toString());
        signalRSessionID = sessionID.sessionID;
    }

    /**
     * Login Response received. This significant event is reported
     * up the stack to the PodGateway.
     * 
     * @param lr Work queue item
     */
    private static void handleLoginResponse(LoginResponse lr)
    {
        String sessionID = "";
        int responseCode = 401;
        logger.atDebug().log("SignalRW.handleLoginResponse: status {}, sessionID {}, loginIP {}, loginID {}, loginAuthID {}, loginPass xxxx, loginDisplayName {}",
            lr.status, 
            lr.sessionID,
            lr.loginIP,
            lr.loginID,
            lr.loginAuthID,
            lr.loginPass,
            lr.loginDisplayName);
        if (null != lr.loginIP && !lr.loginIP.isEmpty()) {
            sessionID = lr.sessionID;
            if (null == sessionID) {
                /// @todo If we have a defined UUID range, put it here
                sessionID = NatsGW.GenerateNUID();
                logger.atInfo().log("handleLoginResponse: Created sessionID '{}' because none provided from Pod.", sessionID);
            }
            responseCode = 201;
        }
        LoginResponseEvent lre = new LoginResponseEvent(
            "",
            lr.status,
            responseCode,
            sessionID,
            lr.loginIP,
            lr.loginID,
            lr.loginAuthID,
            lr.loginPass,
            lr.loginDisplayName);
        // We post to the the PodGateway work queue and let it distribute the event from there.
        PodGateway.PostToWorkQueue(lre);
    }

    public class SessionIDResponse{
        public String sessionID;
    }

}

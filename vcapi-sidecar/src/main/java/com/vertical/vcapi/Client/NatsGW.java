package com.vertical.vcapi.Client;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import io.nats.client.*;
import io.nats.client.ConnectionListener.Events;
import okhttp3.internal.connection.ConnectionListener;
import io.nats.NatsServerRunner;
import io.nats.NatsServerRunnerOptions;
import io.nats.NatsServerRunnerOptionsImpl;
import io.nats.NatsServerRunner.Builder;
import io.nats.NatsRunnerUtils;
import io.nats.NatsRunnerUtils.*;
import io.nats.DebugLevel;

import org.slf4j.Logger;
import tools.jackson.databind.ObjectMapper;

import com.vertical.vcapi.SidecarMain;
import com.vertical.vcapi.Client.ClientGW;
import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.WorkQueue.*;

import java.util.logging.Level;

/**
 * The NatsGW class is a Runnable which implements low-level traffic to the client via NATS
 *
 * This Runnable services a work queue of messages targeting the client, or managing
 * the NATS connection.
 * 
 * jnats-runner logging note: jnats-runner uses java.util.logging. In order to vector
 * back to the sidecar's slf4j, LoggerUtil.Init() creates the bridge from JUL to slf4j.
 */

public class NatsGW implements Runnable {
    private static final String thisClassStr = NatsGW.class.getSimpleName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = "DEBUG";

    /* Static stuff */
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static int queueOverflowCount = 0;
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

    //  - To-Do queue of requests and events to process on the Pod gateway's thread
    private static LinkedBlockingQueue<WorkQueueItem> NatsWorkQueue = null;

    // There is a question as to whether jnats plays well with Virtual Threads,
    // so we create our own CachedPoolThread to use for it.
    private static final ExecutorService NatsExecutorSvc = SidecarMain.GetExecutorService();
                                    //Executors.newCachedThreadPool();

    // Default values that can't change
    public static final String ConnectedStr = "connected";
    public static final String DisconnectedStr = "disconnected";

    // Base paths to files bundled in the JAR
    private static final boolean IsJetstreamEnabled = false;

    // Paths to loaded artifacts to launch with NatsServerRunner.
    private static String NatsBinaryPath = "";
    private static String NatsConfigPath = "";

    // Other default values that could be overridden at runtime
    private static volatile String NatsServerAddress = "127.0.0.1";
    private static volatile int NatsConnectionPort = 4449;          // nats-port
    private static volatile String NatsConnectionName = "vcapi-events";
    private static Level NatsDefaultLogLevel = Level.FINEST;   // nats-loglevel
    private static DebugLevel NatsDefaultDebugLevel = DebugLevel.DEBUG_VERBOSE_TRACE; // nats-debuglevel
    private static final String NatsWsPortKey = "websockets.port";
    private static final int NatsWsDefaultPort = 8080;              // nats-wsport
    private static int NatsMonitorDefaultPort = 8222;          // nats-monport
    private static long NatsConnectionTimeoutMillis = 5000;
    private static int NatsOutgoingQueueSize = 16;
    private static int NatsMaxReconnectAttempts = -1;   // -1:infinite; 0:never
    private static long NatsPingIntervalSec = 20;
    private static int NatsSocketReadWriteTimeoutMillis = 2500;
    private static int NatsSocketSoLingerSec = 5;

    // Flag to indicate whether posting messages is even worth it
    private static volatile boolean isOperational = false;

    private static int NatsWsPort;      // Resolved WS port to use

    /* Instance variables */
    private volatile boolean terminated = false;
    private NatsServerRunner ServerRunner;
    private final ClientGW clientGW;
    private Connection natsConnection;
    private NatsConnMgr connectionMgr;
    private CompletableFuture fut_ConnMgr;
    private boolean isNatsConnected = false;

    /**
     * Static initialization. The main sidecar thread calls this function
     * during sidecar initialiation. Perform static initialization here,
     * along with any necessary instantiations. Connection parameters 
     * are provided with the constructor.
     */
    public static boolean Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        logger.atTrace().log("{}.Init() entered.", thisClassStr);

        // Pull App arguments to override our defaults
        // Overriding WebSockets port?
        String WsPortStr = AppCmdArgs.getOrDefault(NatsWsPortKey, String.valueOf(NatsWsDefaultPort));
        NatsWsPort = Integer.valueOf(WsPortStr);

        // Create our bounded blocking work queue
        NatsWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);

        // Extract the NATS Server image and return the path to it
        NativeLoader.NatsAssets assets = NativeLoader.LoadNATSServer(NatsWsPort);
        NatsBinaryPath = assets.imagePath();
        NatsConfigPath = assets.configPath();

        boolean ret = ! (NatsBinaryPath.isEmpty() || NatsConfigPath.isEmpty());

        logger.atDebug().log("NatsGW.Init() completed, returning {}", ret);
        return ret;
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        logger.atTrace().log("{}.Shutdown() entered.", thisClassStr);

        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atInfo().log("NatsGW shutdown requested.");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
        logger.atTrace().log("{}.Shutdown() exiting.", thisClassStr);
    }

    private static int logCount = 0;    // Only log fatal post error once

    /**
     * Post to the NatsGW work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        logger.atTrace().log("{}.PostToWorkQueue() entered.", thisClassStr);
        if ((null != NatsWorkQueue) && isOperational) {
            try {
                if (NatsWorkQueue.offer(element)) {
                    res = true;
                }
                else {
                    if (QueueOverflowLogLimit >= queueOverflowCount) {
                        queueOverflowCount++;
                        logger.atWarn().log("#{} Failed to post '{}' event to work queue", queueOverflowCount, element.getClass().toString());
                    }
                }
            } catch (Exception e) { logger.atError().log("Exception attempting to post {} event to work queue.", element.getClass().toString()); }
        } else {
            if (0 == logCount) {
                logCount++;
                logger.atError().log("Attempt to post message to uninitialized ClientGW work queue or broken NATS server. This is a permanent error.");
            }
        }
        logger.atTrace().log("{}.PostToWorkQueue() exiting: {}", thisClassStr, res);
        return res;
    }

    /**
     * Return a unique ID - NUID. We use the shared global NUID instance in nats.client
     *
     * @return A unique URL-safe ID
     */
    public static String GenerateNUID() {
        return NUID.nextGlobal();
    }

    /**
     * Constructor:
     *  - Define any necessary parameters to open connection(s)
     *  - Our instance must be dropped into an ExecutorService as part of
     *    a CompletableFuture to start the Runnable and synchronize its exit.
     * 
     * Note: The NATS Server itself runs as a separate process on Windows and
     * Linux. We have no control beyond what the NatsServerRunner implements.
     */
    public NatsGW(ClientGW clientGW) {
        logger.atTrace().log("{}.{}() entered.", thisClassStr, thisClassStr);

        this.clientGW = clientGW;

        // Enable the work queue
        isOperational = true;

        /// @todo - In the future, the following stages could be performed via messages
        /// so the service can be partially restarted.

        // If our proper image is loaded, then configure and start it.
        if (NatsBinaryPath.isEmpty()) {
            logger.atError().log("NatsGW(): NATS Server image failed to load, NATS is broken.");
            return;
        }

        NatsHooks.setRunnerDefaults();

        // Configure and create the NATS Server, but don't start it.
        NatsServerRunner.Builder builder = new NatsServerRunner.Builder();
        builder
            .executablePath(NatsBinaryPath)
            .configFilePath(NatsConfigPath)
            //.output(NatsHooks.getLoggingOutput())
            .debugLevel(NatsDefaultDebugLevel)      // Sets -D -V switches
            .outputLevel(NatsDefaultLogLevel)
            .jetstream(IsJetstreamEnabled)
            .port(NatsConnectionPort)
            .processStartTries(5)
            .processStartRetryDelay(2)
            .fullErrorReportOnStartup(true)
            .autoStart(false)
            ;

        try (NatsServerRunner runner = builder.build()) {
            ServerRunner = runner;
            logger.atInfo().log("NATS Server created.");
        } catch (Exception e) {
            logger.atError().log("Exception launching NATS: {}", e.getMessage());
            throw new RuntimeException(e);
        }

        logger.atTrace().log("{}.{}() exiting.", thisClassStr, thisClassStr);
    }

    /**
     * Public methods for the class
     */
    Connection getNatsConnection() {
        return natsConnection;
    }

    /**
     * Private methods for the class
     */

    private void Start() {
        logger.atInfo().log("NatsGW.Start() entered...");
        if (null != ServerRunner) {
            ServerRunner.start();
        }
        logger.atInfo().log("NATS started.");

        // Launch a runnable to manage the connection and reconnects
        connectionMgr = new NatsConnMgr();
        fut_ConnMgr = CompletableFuture.runAsync(connectionMgr, SidecarMain.GetExecutorService());

        logger.atInfo().log("NatsGW.Start() exiting...");
    }

    private static boolean queueCrashed = false;    // Flag to limit "queue crashed" logs

    /**
     * run() method for runnable - Service the work queue until terminated.
     */
    @Override
    public void run() {
        logger.atTrace().log("NatsGW.run() entered.");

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
                    element = NatsWorkQueue.take();
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                        case EventNATSStatus eNats  -> handleNatsStatus(eNats);
                        case NATSServiceRequest nsr -> handleRequest(nsr);
                        case EventToClient etc      -> handleEventToClient(etc);
                        case SysShutdown shut       -> handleShutdown(shut);
                        default                     -> logger.atWarn().log("Unhandled NATS work queue item! '{}'", element.toString());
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
                    logger.atError().log("Exception in NatsGW.run(): '{}'", e.getMessage());
                }
            } // catch
        } // while

        // We are being terminated, so terminate....
        isOperational = false;

        // Tell NatsConnMgr to shutdown, then wait for its completable
        logger.atInfo().log("NatsGW.run(): Shutting down NatsConnMgr...");
        try {
            connectionMgr.Shutdown();
            logger.atDebug().log("Waiting for NatsConnMgr at join()...");
            fut_ConnMgr.join();
        } catch (Exception e) { logger.atWarn().log("Exception shutting down NatsConnMgr - {}:{}", e.getCause(), e.getMessage()); }

        logger.atDebug().log("Proceeding with NatsGW shutdown.");

        // Clear the work queue to be nice about it.
        NatsWorkQueue.clear();

        // Wait for the connection manager's future
        logger.atDebug().log("Waiting for NatsConnMgr future...");

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("NatsGW.run() exiting.");

    }

    /**
     * Message Handlers
     */

    /**
     * Handle Low-Level status events from NATS
     *
     * Currently limited to indicating "connected" vs. "disconnected" states.
     *
     * @param eNats EventNATSStatus record
     */
    private void handleNatsStatus(EventNATSStatus eNats) {
        boolean connectedNow = false;
        switch (eNats.status()) {
            case ConnectedStr:      connectedNow = true; break;
            case DisconnectedStr:   connectedNow = false; break;
            default:
                logger.atWarn().log("Unexpected event: {}", eNats.toString());
                return;
        }
        if (connectedNow != isNatsConnected) {
            logger.atInfo().log("NATS Connection status changed to {}", eNats.status());
            isNatsConnected = connectedNow;
        }
    }

    /**
     * Handle a generic NATS request from a client. Supported "req.req" values:
     * 
     *      "start"     - Invoke ServerRunner.Start()
     *      "stop"      - Invoke ServerRunner.shutdown()
     * @param req
     */
    private void handleRequest(NATSServiceRequest req) {
        switch (req.req()) {
            case "start":
                Start();
                break;
            case "stop":
                if (null != ServerRunner) {
                    try {
                        ServerRunner.shutdown();
                    } catch (InterruptedException e) { logger.atWarn().log("InterruptedException stopping NATS Server - {}:{}", e.getCause(), e.getMessage()); }
                }
                break;
            default:
                break;
        }
    }

    /**
     * Client events are posted to NATS
     *
     * @param event The Client Event
     */
    private void handleEventToClient(EventToClient event) {
        byte[] payloadBytes = event.payload().getBytes(StandardCharsets.UTF_8);
        logger.atDebug().log("Posting to NATS: {} : {}", event.target(), event.payload());
        try {
            natsConnection.publish(event.target(), payloadBytes);
        } catch (Exception e) { logger.atWarn().log("Exception posting message to NATS: {}:{}", e.getCause(), e.getMessage()); }
    }

    /**
     * The sidecar is shutting down entirely, so shutdown the Runnable
     *
     * @param request
     */
    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("Terminating NatsGW...");

        // Tell our NATS connection manager to stop
        
        if (null != ServerRunner) {
            try {
                // This blocks! We would otherwise have to jump through
                // hoops to learn if the NATS Server process exited.
                logger.atDebug().log("Calling ServerRunner.shutdown()...");
                ServerRunner.shutdown();
                logger.atDebug().log("ServerRunner.shutdown() returned.");
            } catch (InterruptedException e) { logger.atWarn().log("NATS shutdown interrupted, {}:{}", e.getCause(), e.getMessage()); }
        }

        // This should only be done once all potential messages have been processed.
        terminated = true;
    }

    /**
     * Local class to manage the NATS server connection
     *
     * Instantiate this class after launching the NATS server. It will automatically
     * 
     */
    private class NatsConnMgr implements Runnable {
        private static final String _thisClassStr = NatsConnMgr.class.getSimpleName();
        private static final Logger _logger = LoggerUtil.getLogger(_thisClassStr);
        private static final String defaultLogLevel = "DEBUG";

        private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

        private volatile boolean terminated = false;
        private volatile boolean problemReported = false;

        private enum state { Unknown, Disconnected, Connected };
        private final AtomicReference<state> ConnState = new AtomicReference<>(state.Disconnected);
        private final Semaphore runThreadSignal = new Semaphore(0);

        private final long DICONNECTED_CHECK_PERIOD_SEC = 2;
        private final long CONNECTED_CHECK_PERIOD_SEC = 10;
        private long TimeoutPeriodSec = DICONNECTED_CHECK_PERIOD_SEC; // This changes!

        private long DisconnectEventsCount = 0;

        /**
         * Constructor - Launch the runnable
         */
        public NatsConnMgr() {
            LoggerUtil.setLevel(_thisClassStr, defaultLogLevel);
            _logger.atDebug().log("{} CTOR", _thisClassStr);
        }

        public void ReportIssue(String reason) {
            _logger.atInfo().log("ReportIssue: {}", reason);
            problemReported = true;
        }

        public void Shutdown() {
            _logger.atDebug().log("{}.Shutdown()", _thisClassStr);
            terminated = true;
            runThreadSignal.release();
        }

        /**
         * Listener which receives connection events from jnats-runner
         * 
         * @param conn The connection object (we only have one)
         * @param event The connection event
         */
        private void NatsConnectionListener(Connection conn, Events event ) {
            logger.atTrace().log("NATS connection state changed: {}", event.toString());
            state newState = state.Unknown;
            String newStateStr = "";
            switch (event) {
                case CONNECTED:
                case RECONNECTED:
                    newState = state.Connected;
                    DisconnectEventsCount = 0;
                    break;
                case CLOSED:
                case LAME_DUCK:
                    newState = state.Disconnected;
                    break;
                case DISCONNECTED:
                    if (DisconnectEventsCount++ <= 5) {
                        newState = ConnState.get();
                    } else {
                        newState = state.Disconnected;
                    }
                    break;
                default:
                    break;      // Others we don't care about
            }
            // Only change the state if it really changed, and send a broadcast
            if ((state.Unknown != newState) && (newState != ConnState.get())) {
                switch (newState) {
                    case state.Connected:       newStateStr = ConnectedStr; break;
                    case state.Disconnected:    newStateStr = DisconnectedStr; break;
                    default:
                        logger.atWarn().log("Inconsistent state! newState: {}", newState);
                        return;
                }
                ConnState.set(newState);
                EventNATSStatus natsEvent = new EventNATSStatus(newStateStr);
                SidecarMain.BroadcastToWorkQueues(natsEvent);
                logger.atInfo().log("ConnState changed to {}", newState.toString());
            }
        }

        /**
         * Generate an Options object passed when we connect to NATS
         *
         * @return The Options object
         */
        private Options BuildNatsOptions(String url) {
            Options result;
            logger.atTrace().log("BuildNatsOptions() entered...");
            Options.Builder builder = new Options.Builder()
                .callbackExecutor(NatsExecutorSvc)      // Not using Virtual Threads
                .connectExecutor(NatsExecutorSvc)      // Not using Virtual Threads
                .executor(NatsExecutorSvc)      // Not using Virtual Threads
                .connectionListener(this::NatsConnectionListener)
                //.connectionName(NatsConnectionName)
                .connectionTimeout(NatsConnectionTimeoutMillis)
                .discardMessagesWhenOutgoingQueueFull()
                .ignoreDiscoveredServers()
                .maxMessagesInOutgoingQueue(NatsOutgoingQueueSize)
                .maxPingsOut(2)
                .maxReconnects(NatsMaxReconnectAttempts)
                .pingInterval(Duration.ofSeconds(NatsPingIntervalSec))
                .server(url)
                //.socketReadTimeoutMillis(NatsSocketReadWriteTimeoutMillis)
                //.socketWriteTimeout(NatsSocketReadWriteTimeoutMillis)
                .socketSoLinger(NatsSocketSoLingerSec)
                ;

            builder = builder.errorListener(new ErrorListener() {
                @Override
                public void slowConsumerDetected(Connection conn, Consumer consumer) {
                    logger.atWarn().log("NATS connection slow consumer detected: {}", consumer.toString());
                }

                @Override
                public void exceptionOccurred(Connection conn, Exception exp) {
                    logger.atWarn().log("NATS connection slow consumer detected - {}:{}", exp.getCause(), exp.getMessage());
                }

                @Override
                public void errorOccurred(Connection conn, String error) {
                    logger.atWarn().log("NATS connection error detected:{}", error);
                }
            });

            result = builder.build();
            logger.atTrace().log("BuildNatsOptions() exiting, Options built.");
            return result;
        }

        /**
         * Connection appears to be down. Check current state, initially connect, check recovery, etc.
         *
         * This must be executed from the NatConnMgr Runnable.
         */
        private void TestConnection() {
            // Only do something if we aren't connected and NATS appears open
            if ((null == natsConnection) && isNatsListening()) {
                // Try to connect
                String url = "nats://" + NatsServerAddress + ":" + String.valueOf(NatsConnectionPort);
                try {
                    _logger.atDebug().log("Connecting to NATS server at {}", url);
                    natsConnection = Nats.connect(BuildNatsOptions(url));
                } catch (Exception e) {
                    _logger.atDebug().log("Failed to connect to {}; {}: {}", url, e.getCause(), e.getMessage());
                    natsConnection = null;
                    // State hasn't changed
                }
            } else if (null != natsConnection) {
                    _logger.atDebug().log("Still waiting for NATS connection to complete...");
            } else {
                logger.atDebug().log("NATS server port is still closed.");
            }
        }

        /**
         * Connection state is presently disconnected. See if we can connect
         */
        private void checkDisconnected() {
            logger.atTrace().log("checkDisconnected() entered.");
            TestConnection();
            logger.atTrace().log("checkDisconnected() exiting.");
        }

        /**
         * Connection state is Connected. Do any health checks.
         *
         * Not sure what we can do here except keep count of
         * messages and errors.
         */
        private void checkConnected() {
            _logger.atTrace().log("checkConnected(), not doing anything yet...");
        }

        @Override
        public void run() {
            logger.atTrace().log("{}.run() entered.", _thisClassStr);

            // Do until terminated:
            while (!terminated &&
                   !Thread.currentThread().isInterrupted())
            {
                logger.atTrace().log("NatsGW.run() loop...");
                switch (ConnState.get()) {
                    case state.Disconnected: { checkDisconnected(); break; }
                    case state.Connected:    { checkConnected(); break; }
                    case state.Unknown:      { break; }
                }
                // Delay the amount the action method prescribed, while
                // waiting for the runThread semaphone
                try {
                    if (runThreadSignal.tryAcquire(TimeoutPeriodSec, TimeUnit.SECONDS)) {
                        logger.atInfo().log("{}.run() runThread signal received.", _thisClassStr);
                        break;
                    };
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            // If we still have a connection, try to force it closed.
            if (state.Connected == ConnState.get()) {
                try {
                    _logger.atDebug().log("Closing open connection.");
                    natsConnection.close();
                } catch (InterruptedException e) { }
            } else {
                _logger.atDebug().log("No connection to close");
            }

            // Trigger the CompletableFuture for our parent
            exitFuture.complete(null);
            _logger.atInfo().log("{}.run() exiting...", _thisClassStr);
        }

        public boolean isNatsListening() {
            logger.atTrace().log("isNatsListening() entered, trying {}:{}...", NatsServerAddress, NatsConnectionPort);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(NatsServerAddress, NatsConnectionPort), 250);
                socket.close();
                return true;
            } catch (IOException e) {
                logger.atTrace().log("isNatsListening() Exception: {}:{}", e.getMessage(), e.toString());
                return false; // Connection refused or timeout
            }
        }
    }
}

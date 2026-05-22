package com.vertical.vcapi;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;

import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.WorkQueue.*;

/**
 * The JVoIP class is a Runnable which provides license keying for Mizutech.
 *
 * Mizutech licensing for Vertical requires the runtime to expose a public
 * class known to Mizutech. This class is "com.vertical.vcapi.JVoIP"
 */
public class JVoIP implements Runnable {
    private static final String thisClassStr = JVoIP.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    /* Static stuff */
    private static final int WorkQueueCapacity = 100;
    private static final int QueueOverflowLogLimit = 10;
    private static int queueOverflowCount = 0;
    private final CompletableFuture<Void> exitFuture = new CompletableFuture<>();

    //  - To-Do queue of requests and events to process on the Pod gateway's thread
    private static LinkedBlockingQueue<WorkQueueItem> jVoIPWorkQueue = null;

    /* Instance variables */
    // Work queue overflow monitors
    private volatile boolean terminated = false;

    /**
     * Static initialization. The main sidecar thread calls this function
     * during sidecar initialiation. Perform static initialization here,
     * along with any necessary instantiations. Connection parameters 
     * are provided with the constructor.
     */
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);

        // Create our bounded blocking work queue
        jVoIPWorkQueue = new LinkedBlockingQueue<WorkQueueItem>(WorkQueueCapacity);
        logger.atTrace().log("JVoIP.Init() completed.");
    }

    /**
     * Static shutdown. This sends a shutdown message to the Runnable
     * which sets the terminated flag so that the run() loop exits.
     */
    public static void Shutdown(String reason, boolean force) {
        SysShutdown msg = new SysShutdown(reason, force);
        if (PostToWorkQueue(msg)) {
            logger.atDebug().log("JVoIP shutdown requested.");
        } else {
            // PostToWorkQueue() would have already logged errors.
        }
    }

    /**
     * Post to the JVoIP work queue. This can be done prior to
     * instantiation once Init() completes. Exceptions are caught and
     * logged here.
     *
     * @param element Specific element to be posted (derivative of WorkQueueItem)
     * @return Status of post request
     */
    public static boolean PostToWorkQueue(WorkQueueItem element) {
        boolean res = false;
        if (null != jVoIPWorkQueue) {
            try {
                if (jVoIPWorkQueue.offer(element)) {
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
    public JVoIP() {
        logger.atTrace().log("JVoIP() CTOR");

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
        logger.atTrace().log("JVoIP.run() entered.");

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
                    element = jVoIPWorkQueue.take();
                } catch (InterruptedException e) { queueFailed = true; }

                if (element != null) {
                    // Pattern match the flavor and invoke its dispatcher
                    switch (element) {
                        case SysShutdown shut       -> handleShutdown(shut);
                        default                     -> logger.atWarn().log("Unhandled JVoIP event! '{}'", element.toString());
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
                    logger.atError().log("Exception in JVoIP.run(): {}", e.getMessage());
                }
            } // catch
        } // while

        // We are being terminated, so terminate....

        // Clear the work queue to be nice about it.
        jVoIPWorkQueue.clear();

        // Trigger the CompletableFuture for our parent
        exitFuture.complete(null);
        logger.atTrace().log("JVoIP.run() exiting.");

    }

    /**
     * Message Handlers
     */

    private void handleShutdown(SysShutdown request) {
        logger.atInfo().log("Terminating JVoIP...");
        terminated = true;
    }
}

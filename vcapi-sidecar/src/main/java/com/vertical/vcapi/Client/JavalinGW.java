package com.vertical.vcapi.Client;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;

import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Client.ClientGW;
import com.vertical.vcapi.Pod.PodGateway;
import com.vertical.vcapi.Util.SignalR.*;

import io.javalin.Javalin;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.handler.ErrorHandler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.ConnectionLimit;
import org.eclipse.jetty.util.thread.ExecutorThreadPool;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The JavalinGW class implements the HTTP server side of the client connection.
 *
 */

public class JavalinGW {
    private static final String thisClassStr = JavalinGW.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;

    private ClientGW ClientGateway;
    private static JavalinGW thisInstance;

    private Javalin webApp;
    private boolean connected;

    // The "Local Table" mapping ID -> Outstanding Request
    // We use CompletableFuture to handle the async nature of Javalin
    private final ConcurrentHashMap<String, CompletableFuture<ClientResponse>> outstandingRequests = new ConcurrentHashMap<>();
    private final AtomicLong correlationSequence = new AtomicLong(1000);

    /**
     * Static initialization.
     */
    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        logger.atTrace().log("JavalinGW.Init() completed.");
    }

    // Get our instance
    public static JavalinGW getInstance() {
        return thisInstance;
    }

    /**
     * Post a response to the client for Javalin, completing the future
     */
    public void ProcessClientResponse(WorkQueueItem task) {
        logger.atTrace().log("JavalinGW.ProcessClientResponse() entered...");
        switch (task) {
            case LoginResponseEvent lre     -> {
                // Get the response future
                CompletableFuture<ClientResponse> responseFuture = outstandingRequests.remove(lre.seqString());
                if (null != responseFuture) {
                    StringBuilder sb = new StringBuilder();
                    if (lre.responseCode() != 201) {
                        sb.append("{ \"status\": \"error\" }\r\n");
                    }
                    else {
                        sb.append("{ \"loginID\": \"").append(lre.sipUserId()).
                            append("\", \"loginIP\": \"").append(lre.sipServerAddr()).
                            append("\", \"loginPass\": \"").append(lre.sipUserAuthPw()).
                            append("\", \"sessionId\": \"").append(lre.sessionId()).
                            append("\" }\r\n");
                    }
                    ClientResponse response = new ClientResponse(lre.responseCode(), new String(sb));
                    /// @todo This needs to be an HTTP completion class object
                    responseFuture.complete(response);
                }
                else {
                    logger.atWarn().log("Future not found for request {}", lre.seqString());
                }
            }
            case ResponseToClient rtc       -> {
                CompletableFuture<ClientResponse> future = outstandingRequests.remove(rtc.seqString());
                if (null != future) {
                    ClientResponse response = new ClientResponse(rtc.responseCode(), rtc.payload());
                    future.complete(response);
                }
                else {
                    logger.atWarn().log("Future not found for request {}", rtc.seqString());
                }
            }
            default                         -> logger.atWarn().log("Unhandled event in ProcessPodResponse: {}", task.toString());
        }

    }

    /**
     * CTOR. The main sidecar thread calls this function
     * during sidecar initialiation. Perform static initialization here,
     * along with any necessary instantiations. Connection parameters 
     * are provided with the constructor.
     */
    JavalinGW(ClientGW parent) {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);

        ClientGateway = parent;
        connected = false;
        thisInstance = this;

        webApp = Javalin.create(config -> {
            // General configuration, some can be parameterized

            // All(?) content we return is JSON
            config.http.defaultContentType = "application/json";
            // Limit size of request body. 6k should be more than enough.
            config.http.maxRequestSize = 6*1024;
            // Async request timeouts in 10 seconds
            config.http.asyncTimeout = 10000;
            // Content-type is required
            config.http.strictContentTypes = true;

            // Ignore trailing slashes when matching handlers
            config.router.ignoreTrailingSlashes = true;

            // Configure Jetty via the public "jetty" config
            config.jetty.defaultHost = "localhost";
            config.jetty.defaultPort = 4447;

            // Set up a pool of Virtual Threads for Jetty
            QueuedThreadPool pool = new QueuedThreadPool();
            pool.setVirtualThreadsExecutor(Executors.newVirtualThreadPerTaskExecutor());
            config.jetty.threadPool = pool;

            // More Jetty config....
            config.jetty.modifyServer(server -> {

                // Try to suppress exceptions for unconsumed content or client drops
                server.setErrorHandler(new ErrorHandler() {
                    @Override
                    public void handle(String target, Request baseRequest, HttpServletRequest request, HttpServletResponse response) {
                        // This intercepts the error BEFORE it hits the console
                        Throwable th = (Throwable) request.getAttribute("jakarta.servlet.error.exception");

                        // If it's a disconnect or unconsumed content, we just stop here
                        if (th instanceof java.io.IOException) {
                            baseRequest.setHandled(true); // Tell Jetty we've "dealt" with it
                            return;
                        }
                    }
                });

                // Configure Jetty to not attempt to reuse its port
                /// @note "true" causes a recoverable exception on Windows, so fix that
                /// before enabling port reuse.
                for (org.eclipse.jetty.server.Connector connector : server.getConnectors()) {
                    if (connector instanceof org.eclipse.jetty.server.ServerConnector sc) {
                        // This allows the server to bind to the port even if it's "in use" by a zombie
                        sc.setReuseAddress(false);
                    }
                }

                // Only allow one connection at a time
                server.addBean(new ConnectionLimit(1, server));

                HttpConfiguration httpConfig = new HttpConfiguration();

                // This prevents "Unconsumed content" errors by allowing Jetty to
                // discard leftover data rather than throwing an exception
                httpConfig.setDelayDispatchUntilContent(true);

                // Add a connector with our custom config
                ServerConnector connector = new ServerConnector(server, new HttpConnectionFactory(httpConfig));

                // Restricted to localhost connections only!
                connector.setHost("127.0.0.1");
                connector.setPort(4447);
                server.setConnectors(new Connector[] { connector });
            });
        })

        // This before handler consumes leftover input stream so that
        // Jetty doesn't log an "Unconsumed content" exception
        .before(ctx -> {
            if (ctx.method().toString().equalsIgnoreCase("GET")) {
                logger.atDebug().log("webApp.before() absorbing...");
                /// @todo try?
                ctx.body();
            }
        })

        // Handle client disconnects
        /// @todo This needs to be broadcast to log everything out.
        .exception(java.io.IOException.class, (e, ctx) -> {
            // This is a client-side disconnect or other I/O exception.
            logger.atInfo().log("Client closed the connection prematurely.");
            connected = false;
        })
        // Catches exceptions inside the route logic
        .exception(Exception.class, (e, ctx) -> {
            try {
                ctx.status(500).result("Internal Server Error");
            } catch (Exception ew) { }
            logger.atWarn().log("Javalin Exception: {}", e.getMessage());
        });

        // Finally start the service
        webApp.start();

        logger.atInfo().log("webApp: Setting connected to true!");
        connected = true;

        webApp.get("/vcapi", ctx -> {
            try {
                ctx.result("\r\nVCAPI is here\r\n");
            } catch (Exception e) { logger.atInfo().log("Exception sending response: {}", e.getMessage()); }
        });

        // Handle login
        webApp.post("/vcapi/login", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestFromClient loginReq = new RequestFromClient(seqNoString, "POST", ctx.path(), ctx.body());
                logger.atInfo().log("Sending POST /vcapi/login to ClientGW: {}:{}:{}", seqNoString, ctx.path(), ctx.body());
                ClientGW.PostToWorkQueue(loginReq);

                /// @note Standard pattern for handling POST completion. Error codes in responses?
                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> resultFuture = responseFuture.thenApply(response -> {
                    logger.atDebug().log("POST processingFuture started. respcode: {}, payload: {}", response.responseCode, response.responseBody);
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    logger.atWarn().log("Internal Javalin error, {}", ex.getMessage());
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> resultFuture);
            } catch (Exception e) { logger.atWarn().log("Exception handling POST /vcapi/login request: {}", e.getMessage()); }
        });
        // Handle logout
        /*
        webApp.delete("/vcapi/login/{sessionId}", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                LogoutRequest logoutReq = new LogoutRequest(seqNoString, ctx.pathParam("sessionId"));
                logger.atInfo().log("Sending DELETE /vcapi/login to ClientGW: {}:{}", seqNoString, ctx.pathParam("sessionId"));
                ClientGW.PostToWorkQueue(logoutReq);

                /// @note Standard pattern for handling DELETE completion. Error codes in responses?
                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> resultFuture = responseFuture.thenApply(response -> {
                    logger.atDebug().log("DELETE processingFuture started. res: {}", responseBody);
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    logger.atWarn().log("Internal Javalin error, {}", ex.getMessage());
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> resultFuture);
            } catch (Exception e) { logger.atWarn().log("Exception handling DELETE /vcapi/login request: {}", e.getMessage()); }
        });
        */

        /** Calls Requests **/

        // Make outgoing call
        webApp.post("/vcapi/calls", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestToCallsManager callsReq = new RequestToCallsManager(seqNoString, "POST", "", ctx.path(), ctx.body());
                logger.atInfo().log("Sending POST /vcapi/calls to ClientGW: {}:{}:{}", seqNoString, ctx.path(), ctx.body());
                ClientGW.PostToWorkQueue(callsReq);

                /// @note Standard pattern for handling POST completion. Error codes in responses?
                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> resultFuture = responseFuture.thenApply(response -> {
                    logger.atDebug().log("POST processingFuture started. respCode: {} body: {}", response.responseCode, response.responseBody);
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> resultFuture);
            } catch (Exception e) { logger.atInfo().log("Exception handling POST /vcapi/calls request: {}", e.getMessage()); }
        });

        // Accept incoming call
        webApp.post("/vcapi/calls/{callId}/accept", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestToCallsManager callsReq = new RequestToCallsManager(seqNoString, "POST", ctx.pathParam("callId"), ctx.path(), ctx.body());
                logger.atInfo().log("Sending POST /vcapi/calls to ClientGW: {}:{}:{}", seqNoString, ctx.path(), ctx.body());
                ClientGW.PostToWorkQueue(callsReq);

                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> processedFuture = responseFuture.thenApply(response -> {
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> processedFuture);
            } catch (Exception e) { logger.atInfo().log("Exception handling POST /vcapi/calls request: {}", e.getMessage()); }
        });

        // Reject incoming call
        webApp.post("/vcapi/calls/{callId}/reject", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestToCallsManager callsReq = new RequestToCallsManager(seqNoString, "POST", ctx.pathParam("callId"), ctx.path(), ctx.body());
                logger.atInfo().log("Sending POST /vcapi/calls to ClientGW: {}:{}:{}", seqNoString, ctx.path(), ctx.body());
                ClientGW.PostToWorkQueue(callsReq);

                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> processedFuture = responseFuture.thenApply(response -> {
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> processedFuture);
            } catch (Exception e) { logger.atInfo().log("Exception handling POST /vcapi/calls request: {}", e.getMessage()); }
        });

        // Get call status
        /*
        webApp.get("/vcapi/calls/{callId}", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestToCallsManager callsReq = new RequestToCallsManager(seqNoString, "GET", ctx.pathParam("callId"), ctx.path(), ctx.body());
                logger.atInfo().log("Sending GET /vcapi/calls/callId to CallsManager: {}:{}:{}", seqNoString, ctx.path(), ctx.pathParam("callId"));
                ClientGW.PostToWorkQueue(callsReq);
                // Tell Javalin to wait for the future
                ctx.future(() -> responseFuture.thenAccept(ctx::result));
            } catch (Exception e) { logger.atInfo().log("Exception handling GET /vcapi/calls/callId request: {}", e.getMessage()); }
        });
        */

        // Terminate a call
        webApp.delete("/vcapi/calls/{callId}", ctx -> {
            try {
                String seqNoString = String.valueOf(correlationSequence.incrementAndGet());
                CompletableFuture<ClientResponse> responseFuture = new CompletableFuture<>();
                outstandingRequests.put(seqNoString, responseFuture);
                RequestToCallsManager callsReq = new RequestToCallsManager(seqNoString, "DELETE", ctx.pathParam("callId"), ctx.path(), ctx.body());
                logger.atInfo().log("Sending DELETE /vcapi/calls/callId to ClientGW: {}:{}:{}", seqNoString, ctx.path(), ctx.pathParam("callId"));
                ClientGW.PostToWorkQueue(callsReq);

                // Status logic comes by way of another future when a response is ready
                CompletableFuture<String> processedFuture = responseFuture.thenApply(response -> {
                    ctx.status(response.responseCode);
                    ctx.result(response.responseBody);
                    return response.responseBody;
                }).exceptionally(ex -> {
                    ctx.status(500);
                    return "Internal Error: " + ex.getMessage();
                });
                // Pass the future to Javalin to finish
                ctx.future(() -> processedFuture);
            } catch (Exception e) { logger.atInfo().log("Exception handling POST /vcapi/calls request: {}", e.getMessage()); }
        });

        logger.atTrace().log("JavalinGW.Init() completed.");
    }

    /**
     * Shutdown. Should only be called by ClientGW. This shuts down Javalin
     * and everything else associated with this instance.
     */
    public void Shutdown(boolean force) {
    }


}

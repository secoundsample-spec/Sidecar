package com.vertical.vcapi.WorkQueue;

/**
 * A formatted AsyncAPI event to be sent to the client
 */
public record EventToClient(
    String target,          // Target channel
    String payload          // Payload to send
) implements WorkQueueItem {

    public EventToClient {
        // You may add other constructor code
    }

}

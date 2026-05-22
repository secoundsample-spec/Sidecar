package com.vertical.vcapi.WorkQueue;

public record NATSServiceRequest(
    String req,     // "start", "stop"
    String source   // Who made the request
) implements WorkQueueItem {

    public NATSServiceRequest {
        // Add additional constructor code, if desired.
    }
}

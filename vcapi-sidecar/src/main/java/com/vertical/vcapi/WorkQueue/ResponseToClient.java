package com.vertical.vcapi.WorkQueue;

public record ResponseToClient(
    String seqString,   // Client request ID
    String payload,     // Response payload (JSON)
    int responseCode    // HTTP Response code
) implements WorkQueueItem {

    public ResponseToClient {
        // You may add other code inside this constructor
    }
};

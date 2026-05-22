package com.vertical.vcapi.WorkQueue;

public record ResponseFromPod(
    String what,    // UUID of request
    Object payload  // Response payload
) implements WorkQueueItem {

    public ResponseFromPod {
        // You may add other code inside this constructor
    }
};

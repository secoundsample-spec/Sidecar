package com.vertical.vcapi.WorkQueue;

/**
 * An asynchronous event received from the Pod.
 */
public record EventFromPod(
    String what
) implements WorkQueueItem {

    public EventFromPod {
        // You may add other code inside this constructor
    }
};

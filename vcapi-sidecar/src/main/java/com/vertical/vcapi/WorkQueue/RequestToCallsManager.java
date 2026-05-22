package com.vertical.vcapi.WorkQueue;

public record RequestToCallsManager(
    String seqString,
    String method,
    String callId,
    String path,
    String body
) implements WorkQueueItem {

    public RequestToCallsManager {
        // You may add other code inside this constructor
    }
};

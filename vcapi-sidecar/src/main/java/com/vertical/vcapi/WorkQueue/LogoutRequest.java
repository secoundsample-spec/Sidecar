package com.vertical.vcapi.WorkQueue;

public record LogoutRequest(
    String seqString,
    String sessionId
) implements WorkQueueItem {

    public LogoutRequest {
        // You may add other code inside this constructor
    }
};


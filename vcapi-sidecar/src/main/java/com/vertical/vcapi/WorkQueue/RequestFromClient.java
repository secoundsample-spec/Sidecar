package com.vertical.vcapi.WorkQueue;

public record RequestFromClient(
    String seqString,
    String method,
    String path,
    String body
) implements WorkQueueItem {

    public RequestFromClient {
        // You may add other code inside this constructor
    }
};

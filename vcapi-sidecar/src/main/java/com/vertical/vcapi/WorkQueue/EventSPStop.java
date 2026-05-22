package com.vertical.vcapi.WorkQueue;

public record EventSPStop(
    int what,
    String whatText
) implements WorkQueueItem {

    public EventSPStop {
        // You may add other code inside this constructor
    }
};

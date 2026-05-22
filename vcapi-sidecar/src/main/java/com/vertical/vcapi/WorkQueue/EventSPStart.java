package com.vertical.vcapi.WorkQueue;

public record EventSPStart(
    int what,
    String whatText
) implements WorkQueueItem {

    public EventSPStart {
        // You may add other code inside this constructor
    }
};

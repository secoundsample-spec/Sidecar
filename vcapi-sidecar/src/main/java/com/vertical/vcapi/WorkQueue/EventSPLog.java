package com.vertical.vcapi.WorkQueue;

public record EventSPLog(
    int type,
    String typeText,
    String whatText
) implements WorkQueueItem {

    public EventSPLog {
        // You may add other code inside this constructor
    }
};

package com.vertical.vcapi.WorkQueue;

public record EventSPEvent(
    int type,
    String typeText,
    String text
) implements WorkQueueItem {

    public EventSPEvent {
        // You may add other code inside this constructor
    }
};

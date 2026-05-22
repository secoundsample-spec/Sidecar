package com.vertical.vcapi.WorkQueue;

public record EventSPBLF(
    int status,
    String statusText,
    int direction,
    String directionText,
    String peer,
    String callId
) implements WorkQueueItem {

    public EventSPBLF {
        // You may add other code inside this constructor
    }
};

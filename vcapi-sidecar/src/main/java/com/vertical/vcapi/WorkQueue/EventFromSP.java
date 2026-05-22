package com.vertical.vcapi.WorkQueue;

public record EventFromSP(
    String what
) implements WorkQueueItem {

    public EventFromSP {
        // You may add other code inside this constructor
    }
};

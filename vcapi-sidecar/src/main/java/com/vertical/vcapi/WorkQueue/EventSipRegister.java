package com.vertical.vcapi.WorkQueue;

public record EventSipRegister(
    int status,
    String user,
    int line,
    String reason,
    boolean isMain
) implements WorkQueueItem {

    public EventSipRegister {
        // You may add other code inside this constructor
    }
};

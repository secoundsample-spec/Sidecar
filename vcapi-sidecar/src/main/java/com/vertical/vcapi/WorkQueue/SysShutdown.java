package com.vertical.vcapi.WorkQueue;

public record SysShutdown(
    String reason,
    boolean force
) implements WorkQueueItem {

    public SysShutdown {
        // You may add other code inside this constructor
    }
};

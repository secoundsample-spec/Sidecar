package com.vertical.vcapi.WorkQueue;

public record ExecuteRunnable(
    Runnable action
) implements WorkQueueItem {

    public ExecuteRunnable {
        // You may add other code inside this constructor
    }
};

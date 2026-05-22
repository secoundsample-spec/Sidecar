package com.vertical.vcapi.WorkQueue;

public record EventNATSStatus(
    String status          // "connected", "disconnected"
) implements WorkQueueItem {

    public EventNATSStatus {
        // You may add other code inside this constructor
    }
} 

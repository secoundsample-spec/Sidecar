package com.vertical.vcapi.WorkQueue;

public record EventSPPresence(
    int status,
    String statusText,
    String peerUsername,
    String peerDisplayName,
    String detailsString,
    String emailString
) implements WorkQueueItem {

    public EventSPPresence {
        // You may add other code inside this constructor
    }
};

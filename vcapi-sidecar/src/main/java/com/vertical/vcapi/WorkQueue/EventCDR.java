package com.vertical.vcapi.WorkQueue;

/**
 * A CDR Event that originated from the Softphone,
 * and may be propagated to the client or the pod
 */
public record EventCDR(
    String calledParty,
    String callerParty,
    long connectTime,
    int discoParty,
    String discoPartyText,
    String discReason,
    long durationTime,
    int line,
    String peerUsername,
    String peerAddress
) implements WorkQueueItem {
    public EventCDR {
        // You may add other code inside this constructor
    }
};

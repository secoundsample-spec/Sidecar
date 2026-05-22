package com.vertical.vcapi.WorkQueue;

public record LoginResponseEvent(
    String seqString,
    String statusStr,
    int responseCode,
    String sessionId,
    String sipServerAddr,
    String sipUserId,
    String sipUserAuthId,
    String sipUserAuthPw,
    String sipUserDisplayName
) implements WorkQueueItem {

    public LoginResponseEvent {
        // You may add other code inside this constructor
    }
};


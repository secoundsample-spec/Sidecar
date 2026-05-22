package com.vertical.vcapi.WorkQueue;

import org.json.JSONObject;

public record RequestToSignalR(
    String what,
    String method, //httpput, httpget, httpdelete, httppost, signalr
    Object payload  //actual json payload
) implements WorkQueueItem {

    public RequestToSignalR {
        // You may add other code inside this constructor
    }
};

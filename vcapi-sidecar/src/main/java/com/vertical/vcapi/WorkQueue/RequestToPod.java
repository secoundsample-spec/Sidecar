package com.vertical.vcapi.WorkQueue;

import org.json.JSONObject;

public record RequestToPod(
    String what,    // UUID for this request
    String method, //httpput, httpget, httpdelete, httppost, signalr
    String destination, //if signalr, this is the method. otherwise its the uri
    Object payload  //actual json payload
) implements WorkQueueItem {

    public RequestToPod {
        // You may add other code inside this constructor
    }
};

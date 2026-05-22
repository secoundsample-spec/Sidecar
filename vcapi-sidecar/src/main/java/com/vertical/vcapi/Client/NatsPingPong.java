package com.vertical.vcapi.Client;

import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.Dispatcher;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;

import com.vertical.vcapi.SidecarMain;
import com.vertical.vcapi.Util.*;
import com.vertical.vcapi.WorkQueue.*;

public class NatsPingPong {
private final Connection nats;

    public NatsPingPong(Connection natsConnection) {
        this.nats = natsConnection;
    }

    public void start() {
        // Create a dispatcher to handle incoming messages
        Dispatcher d = nats.createDispatcher(msg -> {
            String subject = msg.getSubject();
            String payload = new String(msg.getData(), StandardCharsets.UTF_8);
            
            if ("test.ping".equals(subject)) {
                System.out.println("Sidecar received PING: " + payload);
                // Respond with PONG
                nats.publish("test.pong", "PONG from Sidecar".getBytes(StandardCharsets.UTF_8));
            } else if ("test.pong".equals(subject)) {
                System.out.println("Sidecar received PONG: " + payload);
            } else {
                System.out.println("Sidecar received raw data: {" + payload + "}");
            }
        });

        // Subscribe to both to monitor the test
        d.subscribe("test.ping");
        d.subscribe("test.pong");
    }

    // Method to manually initiate a ping from the Sidecar
    public void initiatePing() {
        System.out.println("Sidecar initiating PING...");
        nats.publish("test.ping", "PING from Sidecar".getBytes(StandardCharsets.UTF_8));
    }
}

package com.vertical.vcapi.Util;

import okhttp3.OkHttpClient;
import javax.net.SocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Class to wrap a SocketFactory that persistently binds to your tunnel IP
 * 
 */
public class BoundSocketFactory extends SocketFactory {
    private final InetAddress localAddr;

    public BoundSocketFactory(InetAddress localAddr) {
        this.localAddr = localAddr;
    }

    @Override
    public Socket createSocket() throws IOException {
        Socket socket = new Socket();
        // Bind to the tunnel interface's IP and an anonymous port (0)
        socket.bind(new InetSocketAddress(localAddr, 0));
        return socket;
    }

    // Override other createSocket methods to use the same logic...
    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket socket = createSocket();
        socket.connect(new InetSocketAddress(host, port));
        return socket;
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        Socket socket = createSocket();
        socket.connect(new InetSocketAddress(host, port));
        return socket;
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return createSocket(host, port); // Ignore requested localHost, force ours
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
        return createSocket(address, port); // Ignore requested localAddress, force ours
    }
}


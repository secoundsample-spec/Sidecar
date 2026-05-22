package com.vertical.vcapi.Client;

public class ClientResponse {
    public final int responseCode;
    public final String responseBody;

    ClientResponse(int _respcode, String _respBody) {
        responseCode = _respcode;
        responseBody = _respBody;
    }
}

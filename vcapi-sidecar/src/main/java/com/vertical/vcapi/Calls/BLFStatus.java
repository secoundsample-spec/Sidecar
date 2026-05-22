package com.vertical.vcapi.Calls;

/**
 * A mostly data class representing the state of a BLF extension
 */
public class BLFStatus {
    private int status;
    private String statusText;
    private int direction;
    private String directionText;
    private String peer;
    private String callId;

    public BLFStatus(int _status, String _statusText, int _direction, String _directionText, String _peer, String _callId) {
        status = _status;
        statusText = _statusText;
        direction = _direction;
        directionText = _directionText;
        peer = _peer;
        callId = _callId;
    }

    public int getStatus() { return status; }
    public String getStatusText() { return statusText; }
    public void setStatus(int newStatus, String newStatusText) {
        status = newStatus;
        statusText = newStatusText;
    }
    public int getDirection() { return direction; }
    public String getDirectionText() { return directionText; }
    public void setDirection(int newDirection, String newDirectionText) {
        direction = newDirection;
        directionText = newDirectionText;
    }
    public String getPeer() { return peer; }
    public void setPeer(String newPeer) {
        peer = newPeer;
    }
    public String getCallId() { return callId; }
    public void setCallId(String newCallId) {
        callId = newCallId;
    }
}

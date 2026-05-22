package com.vertical.vcapi.Calls;

import java.util.UUID;
import java.util.Timer;
import java.util.TimerTask;
import java.time.Instant;

import org.slf4j.Logger;
import com.vertical.vcapi.Util.LoggerUtil;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Calls.*;

import webphone.SIPNotification;
import webphone.webphone;

public class Call {
    private static final String thisClassStr = Call.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = LoggerUtil.DEFAULT_LEVEL;;

    private static Softphone softphoneObj = null;

    // The following is mostly taken from the SIPNotification.Status event
    public int     line;                // -1 for global status, positive value for specific lines
    /// @todo change the following two to "status" and add a "state" for CALL_STATE_*
    public int     state;               // One of SIPNotification.Status.STATUS_*;
    public String  stateStr;            // from st.getStatusText() if possible
    public String  callIdStr;           // String representation of call ID
    //public UUID    callId;              // Call ID for this call
    public int     endpointType;        // One of SIPNotification.Status.DIRECTION_*
    public String  endpointTypeStr;     // from st.getEndpointTypeText() if possible
    public String  peer;                // Far-end
    public String  peerDisplayName;     // Far-end display name
    public String  localName;           // Local ID for call
    public int     onlineStatus;        // One of SIPNotification.Status.NETWORK_STATE_*
    public String  onlineStatusStr;     // from st.getOnlineText() if possible
    public int     registered;          // One of SIPNotification.Status.REGISTER_STATE_*
    public String  registeredStr;       // from st.getRegisteredText() if possible
    public int     incall;              // One of SIPNotification.Status.CALL_STATE_*
    public String  incallStr;           // from st.getIncallTest() if possible
    public int     mute;                // One of SIPNotification.Status.MUTE_STATE_*
    public String  muteStr;             // from st.getMuteTest() if possible
    public int     hold;                // One of SIPNotification.Status.HOLD_STATE_*
    public String  holdStr;             // from st.getHoldText() if possible
    public String  groupStr;            // Group chat and conference members, separated by '|'

    // Placeholder for a Client RequestToCallsManager that still needs
    // a REST response
    public RequestToCallsManager rfc = null;
    // Indicates when the client has DELETEd the call and needs a response
    public boolean deleteResponsePending = false;
    // Indicates when the client has ACCEPTed the call and is waiting for a response
    public boolean acceptResponsePending = false;
    // Timer to force deleting of the call when the client doesn't
    public Timer selfDeleteTimer;
    public TimerTask selfDeleteTimerTask;

    /**
     * Initialize Softphone object
     *
     * @param spObj
     */
    public static void Init(Softphone spObj) {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);

        softphoneObj = spObj;

        // Do any other pre-instance initialization
    }

    /**
     * Decommission softphone upon shutdown
     */
    public static void DeInit() {
        softphoneObj = null;
    }

    /**
     * Attempt outbound call, return Call object
     * 
     * @param destination target to call
     * @param callerIdOptions Options for sending/displaying caller ID (reserved)
     */
    public Call(String destination, String callerIdOptions) {
        logger.atTrace().log("MakeCall Call({}, {})", destination, callerIdOptions);
        this.line = -1;
        this.state = SIPNotification.Status.STATUS_CALL_SETUP;
        this.stateStr = "CallSetup";
        callIdStr = "";
        this.endpointType = SIPNotification.Status.DIRECTION_OUT;
        this.endpointTypeStr = "out";
        this.peer = destination;
        this.peerDisplayName = "";
        this.localName = "";

        if (0 == softphoneObj.initiateOutcall(destination, callerIdOptions)) {
            logger.atDebug().log("Call(): Successfully initiated outcall to {}", destination);
        }
        else {
            this.state = SIPNotification.Status.STATUS_ERROR;
            logger.atWarn().log("Softphone outcall attempt failed!");
        }
        logger.atTrace().log("Call.Call() exits.");
    }

    /**
     * Constructor for an Incoming Call
     * 
     * This constructor is called with the sealed record which 
     * announced the incoming call, used to populate the Call object.
     *
     * @param st SIPNotification.Status object initiating the call
     */
    public Call(EventSoftphoneStatus st) {
        this.line = st.line();
        this.state = st.status();
        this.stateStr = st.statustext();
        this.callIdStr = st.callid();
        this.endpointType = st.endpointtype();
        this.endpointTypeStr = st.endpointtypetext();
        this.peer = st.peername();
        this.peerDisplayName = st.peerdisplayname();
        this.localName = st.localname();
        this.onlineStatus = st.online();
        this.onlineStatusStr = st.onlinetext();
        this.registered = st.registered();
        this.registeredStr = st.registeredtext();
        this.incall = st.incall();
        this.incallStr = st.incalltext();
        this.mute = st.mute();
        this.muteStr = st.mutetext();
        this.hold = st.hold();
        this.holdStr = st.holdtext();
    }

    /**
     * Hangup the current call, providing an optional reason.
     *
     * @param reason null or empty OK, "normal" used by default
     * @ret Indicates if request succeeded (and is pending) or failed (is done)
     */
    public boolean Hangup(String reason) {
        boolean ret = false;
        logger.atTrace().log("Call.Hangup() entered");

        // Convenience do-while
        do {
            if (0 == softphoneObj.terminateCall(reason, "")) {
                logger.atDebug().log("Call hangup requested.");
                deleteResponsePending = true;
                ret = true;
            } else {
                logger.atWarn().log("Softphone hangup attempt failed!");
                ret = false;
            }
        } while (false);
        return ret;
    }

    public boolean isCallActive() {
        boolean ret = false;

        switch (state) {
            case SIPNotification.Status.STATUS_CALL_SETUP:
            case SIPNotification.Status.STATUS_CALL_ROUTED:
            case SIPNotification.Status.STATUS_CALL_PROGRESS:
            case SIPNotification.Status.STATUS_CALL_SESSIONPROGRESS:
            case SIPNotification.Status.STATUS_CALL_RINGING:
            case SIPNotification.Status.STATUS_CALL_CONNECT:
            case SIPNotification.Status.STATUS_CALL_SPEAKING:
            case SIPNotification.Status.STATUS_CALL_MIDCALL:
            case SIPNotification.Status.STATUS_CALL_MUTE:
                ret = true;
            default:
                break;
        }

        return ret;
    }

    /**
     * Is this an incoming call?
     *
     * @return true if so indicated
     */
    public boolean isCallIncoming() {
        return (endpointType == SIPNotification.Status.DIRECTION_IN);
    }

    /**
     * Is this an outgoing call?
     *
     * @return true if so indicated
     */
    public boolean isCallOutgoing() {
        return (endpointType == SIPNotification.Status.DIRECTION_OUT);
    }

    /**
     * Can this call be answered? Must be incoming and in a 
     * state of setup/progress/ringing.
     *
     * @return true if answerable
     */
    public boolean isCallAnswerable() {
        boolean ret = false;
        if (isCallIncoming()) {
            switch (state) {
                case SIPNotification.Status.STATUS_CALL_SETUP:
                case SIPNotification.Status.STATUS_CALL_PROGRESS:
                case SIPNotification.Status.STATUS_CALL_RINGING:
                    ret = true;
                    break;
                default:
                    break;
            }
        }
        return ret;
    }

    /**
     * Update fields in a call object from a SIPNotification
     *
     * For any reportable status changes, we return an EventToClient record with the new status
     *
     * @param st The status event
     * @return Updated status EventToClient to send to client, or null.
     */
    public EventToClient updateCallFromStatus(EventSoftphoneStatus st) {
        EventToClient event = null;
        do {
            final int stLine = st.line();

            // Global status indicated with line of -1
            if (-1 == stLine) {
                logger.atDebug().log("Global STATUS event, not updating Call object.");
                break;
            }

            // We always assume the incoming line, since it may not have been set
            if (line != stLine) {
                logger.atDebug().log("Setting Call line to {}", stLine);
                line = stLine;
            }

            // Make a note if the direction changes. It shouldn't, and we don't
            if (endpointType != st.endpointtype()) {
                logger.atWarn().log("Unexpected endpoint change from {} to {}, not doing it.", endpointTypeStr, st.endpointtypetext());
            }

            /// @todo Eventually, state/stateStr -> status, and state will reflect "state"
            // If the status changes, generate an event
            int oldState = state;
            state = st.status();
            String newStatusStr = "";
            if (state != oldState) {
                switch (state) {
                    case SIPNotification.Status.STATUS_CALL_ROUTED:
                    case SIPNotification.Status.STATUS_CALL_PROGRESS:
                    case SIPNotification.Status.STATUS_CALL_SESSIONPROGRESS:
                        // If the call is outbound, generate "DIALING" status
                        if (SIPNotification.Status.DIRECTION_OUT == endpointType) {
                            newStatusStr = "DIALING";
                        }
                        break;
                    case SIPNotification.Status.STATUS_CALL_RINGING:
                        newStatusStr = "RINGING";
                        break;
                    case SIPNotification.Status.STATUS_CALL_CONNECT:
                        newStatusStr = "CONNECTED";
                        break;
                    case SIPNotification.Status.STATUS_CALL_HOLD:
                        newStatusStr = "ON_HOLD";
                        break;
                    case SIPNotification.Status.STATUS_CALL_FINISHED:
                        newStatusStr = "DISCONNECTED";
                        break;
                    default:
                        break;
                }
                if (!newStatusStr.isEmpty()) {
                    event = new EventToClient("calls.status.events",
                        "{ \"callId\": \"" + callIdStr + "\", \"status\": \"" + newStatusStr + "\", " +
                        "\"timestamp\": \"" + Instant.now().toString() + "\" }\r\n"
                    );
                }
            }
            stateStr = st.statustext();

            if (!peer.equals(st.peername())) {
                peer = st.peername();
                logger.atDebug().log("Peer updated to {}", peer);
            }
            if (!peerDisplayName.equals(st.peerdisplayname())) {
                peerDisplayName = st.peerdisplayname();
                logger.atDebug().log("Peer-Display-Name updated to {}", peerDisplayName);
            }
            if (!localName.equals(st.localname())) {
                localName = st.localname();
                logger.atDebug().log("Local-Name updated to {}", localName);
            }

            // Everything else gets copied without notice
            onlineStatus = st.online();
            onlineStatusStr = st.onlinetext();
            registered = st.registered();
            registeredStr = st.registeredtext();
            incall = st.incall();
            incallStr = st.incalltext();
            mute = st.mute();
            muteStr = st.mutetext();
            hold = st.hold();
            holdStr = st.holdtext();
            groupStr = st.group();

        } while (false);
        return event;
    }

}

package com.vertical.vcapi.Calls;

/**
 * Notification Listener for events from JVoIP
*/

import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import com.vertical.vcapi.Util.LoggerUtil;

import com.vertical.vcapi.Calls.*;
import com.vertical.vcapi.WorkQueue.*;
import com.vertical.vcapi.Util.RecordObjectCloner;

import webphone.SIPNotification;
import webphone.SIPNotification.Status;
import webphone.SIPNotificationListener;
import webphone.webphone;

public class SoftphoneListener extends SIPNotificationListener
{
    private static final String thisClassStr = "SPListener";
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLogLevel = "DEBUG";

    private webphone webphoneobj = null;
    private int queueOverflowCount = 0;
    private static final int QueueOverflowLogMax = 100;

    private final static AtomicLong eventSequenceNumber = new AtomicLong(0);

    /**
     * ctor
     */
    public SoftphoneListener(webphone _webphoneobj)
    {
        LoggerUtil.setLevel(thisClassStr, defaultLogLevel);
        logger.atTrace().log("Constructor entered...");

        webphoneobj = _webphoneobj;

        // For best performance, we tell JVoIP to use a single notification object,
        // and to notify us on the caller thread. We promise in return to fully
        // consume the notification object here and send it to a work queue forthwith.
        webphoneobj.API_SetNotificationListener(this);
        webphoneobj.API_SetParameter("notificationssingleton", 1);      // Use a single notification object
        webphoneobj.API_SetParameter("notificationeventthread", 1);     // Use caller thread for events
        webphoneobj.API_SetParameter("notificationevents", 4);          // Use SIPNotification events exclusively
    }

    /***************************************************
     * Static Helpers
     */

    /**
     * Is this SIPNotification.Status event a disconnect of some type?
     * 
     * @param SipNotificationStatus SIPNotification.Status status value, also Call.state
     * @return true if a disconnect event
     */
    public static boolean isDisconnectStatus(int SipNotificationStatus) {
        boolean result = false;

        switch (SipNotificationStatus) {
            case SIPNotification.Status.STATUS_CALL_FINISHED:
                result = true;
                break;
            default:
                break;
        }
        return result;
    }

    /**
     * Is a Call Deleteable based on this SIPNotification.Status event?
     * 
     * @param st SIPNotification.Status event
     * @return true if event indicates call should be deleted
     */
    public static boolean isDeletableStatus(SIPNotification.Status st) {
        return SIPNotification.Status.STATUS_DELETABLE == st.getStatus();
    }

    /**
     * Is this a SIPNotification.Status event we can ignore?
     * 
     * @param st SIPNotification.Status event
     * @return true if event indicates call should be deleted
     */
    public static boolean isIgnoreableStatus(EventSoftphoneStatus st) {
        boolean ignoreable = true;

        do {
            // Global event (line == -1)? For now, we pass along
            if (-1 == st.line()) {
                ignoreable = false;
                break;
            }
            // No endpoint type? We're not interested
            if (SIPNotification.Status.DIRECTION_UNKNOWN == st.endpointtype())
                break;
            // Don't know if we're online? Drop
            //if (SIPNotification.Status.NETWORK_STATE_UNKNOWN == st.getOnline())
            //    break;
            // Don't know if we're registered? Drop
            //if (SIPNotification.Status.REGISTER_STATE_UNKNOWN == st.getRegistered())
            //    break;
            switch (st.status()) {
                case SIPNotification.Status.STATUS_UNKNOWN:
                case SIPNotification.Status.STATUS_NOTREADY:
                case SIPNotification.Status.STATUS_INITIALIZING:
                case SIPNotification.Status.STATUS_READY:
                case SIPNotification.Status.STATUS_OUTBAND:     // May care about this later
                case SIPNotification.Status.STATUS_REGISTER:
                case SIPNotification.Status.STATUS_REGISTERED:
                case SIPNotification.Status.STATUS_REGISTERFAILED:
                case SIPNotification.Status.STATUS_UNREGISTER:
                case SIPNotification.Status.STATUS_SUBSCRIBE:
                case SIPNotification.Status.STATUS_MESSAGE:
                    break;
                default:
                    // For everything else, look at it
                    ignoreable = false;
                    break;
            }
        } while (false);

        return ignoreable;
    }

    /***************************************************
     * Overrides for SIPNotificationListener
     * 
     * We have prototypes for nearly all of them.
     */

    public void onAll( SIPNotification e)
    {
        // Warning - traces everything!
        //logger.atDebug().log("** ANY: type: "+Integer.toString(e.getNotificationType())+"/"+e.getNotificationTypeText()+", as string: "+e.toString());
    }

    public void onStart( SIPNotification.Start e)
    {
        // START notifications:
        //  SIPNotification.Start.START_API - API started
        //  SIPNotification.Start.START_SIP - SIP stack started
        //switch (e.getWhat())
        //{
        //    case SIPNotification.Start.START_API: logger.atDebug().log("* START notification received: API started."); break;
        //    case SIPNotification.Start.START_SIP: logger.atDebug().log("* START notification received: SIP started."); break;
        //    default: logger.atWarn().log("* START notification received: " + e.getWhatText()); break;
        //}
        logger.atDebug().log("** START: {}", e.toString());
        EventSPStart event = new EventSPStart(e.getWhat(), e.getWhatText());
        CallsManager.PostToWorkQueue(event);
    }

    public void onStop( SIPNotification.Stop e)
    {
        // STOP notifications:
        //  SIPNotification.Stop.STOP_API - API is stopped
        //  SIPNotification.Stop.STOP_SIP - SIP stack stopped (unused)

        //switch (e.getWhat())
        //{
        //    case SIPNotification.Stop.STOP_API: logger.atDebug().log("* STOP notification received: API stopped."); break;
        //    case SIPNotification.Stop.STOP_SIP: logger.atDebug().log("* STOP notification received: SIP stopped."); break;
        //    default: logger.atWarn().log("* STOP notification received: " + e.getWhatText()); break;
        //}

        logger.atDebug().log("** STOP received. {}", e.toString());
        EventSPStop event = new EventSPStop(e.getWhat(), e.getWhatText());
        CallsManager.PostToWorkQueue(event);
    }

    public void onRegister( SIPNotification.Register e)
    {
        // SIP registration change
        //  SIPNotification.Register.STATUS_INPROGRESS - Working - In progress
        //  SIPNotification.Register.STATUS_SUCCESS - Registered
        //  SIPNotification.Register.STATUS_FAILED - Failed after retries
        //  SIPNotification.Register.STATUS_UNREGISTERED - Unregistered
        logger.atDebug().log("** REGISTER: {}", e.toString());

        EventSipRegister event = new EventSipRegister(e.getStatus(), e.getUser(), e.getLine(), e.getReason(), e.getIsMain());
        CallsManager.PostToWorkQueue(event);
    }

    public void onPresence( SIPNotification.Presence e)
    {
        // Presence change notification for different things:
        //  SIPNotification.Presence.PRESENCE_AWAY - Idle
        //  SIPNotification.Presence.PRESENCE_BUSY - In call
        //  SIPNotification.Presence.PRESENCE_DND - Do not disturb
        //  SIPNotification.Presence.PRESENCE_OFFLINE - Closed
        //  SIPNotification.Presence.PRESENCE_ONLINE - Available
        //  SIPNotification.Presence.PRESENCE_PENDING - New user
        //  SIPNotification.Presence.PRESENCE_UNKNOWN - Other
        //
        //  Incoming calls are delivered as PRESENCE_ONLINE, getDetails() returns "CallSetup".
        //
        logger.atDebug().log("** PRESENCE: {}", e.toString());

        EventSPPresence event = new EventSPPresence(e.getStatus(), e.getStatusText(), e.getPeer(), e.getPeerDisplayname(), e.getDetails(), e.getEmail());
        CallsManager.PostToWorkQueue(event);
    }

    public void onCDR( SIPNotification.CDR e)
    {
        // Notification containing CDR record for the just-ended call
        //logger.atDebug().log("* CDR notification received, as string:"+e.toString());

        EventCDR event = new EventCDR(e.getCalled(), e.getCaller(), e.getConnectTime(),
                                      e.getDiscParty(), e.getDiscPartyText(), e.getDiscReason(),
                                      e.getDuration(), e.getLine(), e.getPeer(), e.getPeerAddress());
        CallsManager.PostToWorkQueue(event);
    }

    public void onEvent( SIPNotification.Event e)
    {
        // This is received for any generic SIP event
        logger.atDebug().log("** EVENT: {}", e.toString());

        EventSPEvent event = new EventSPEvent(e.getType(), e.getTypeText(), e.getText());
        CallsManager.PostToWorkQueue(event);
    }

    public void onBLF( SIPNotification.BLF e)
    {
        // This is received from any endpoints for which we are BLF-subscribed
        logger.atDebug().log("** BLF: {}", e.toString());

        EventSPBLF event = new EventSPBLF(e.getStatus(), e.getStatusText(), e.getDirecton(), e.getDirectionText(), e.getPeer(), e.getCallid());
        CallsManager.PostToWorkQueue(event);
    }

    private static boolean logSpewWarned = false;
    /**
     * Log message received from JVoIP. 
     * 
     * To avoid overhead, we log it directly here, using fluent and parameters
     */
    public void onLog( SIPNotification.Log e)
    {
        Logger jVoIPLogger = Softphone.getSoftphoneLogger();
        switch (e.getType()) {
            case SIPNotification.Log.TYPE_EVENT:
                jVoIPLogger.atDebug().log("{}: {}", e.getTypeText(), e.getText());
                // If DEBUG wasn't enabled, we should warn the user
                // we're wasting resources throwing away log events
                if (!jVoIPLogger.isDebugEnabled() && !logSpewWarned) {
                    jVoIPLogger.atWarn().log("** Softphone is generating disabled low-level logs! This impacts performance! **");
                    logSpewWarned = true;
                }
                break;
            case SIPNotification.Log.TYPE_RTP:
                jVoIPLogger.atInfo().log("{}: {}", e.getTypeText(), e.getText());
                break;
            case SIPNotification.Log.TYPE_WARNING:
                jVoIPLogger.atWarn().log("{}: {}", e.getTypeText(), e.getText());
                break;
            case SIPNotification.Log.TYPE_ERROR, SIPNotification.Log.TYPE_CRITICAL:
                jVoIPLogger.atError().log("{}: {}", e.getTypeText(), e.getText());
                break;
            default:
                jVoIPLogger.atWarn().log("*UNK* {}: {}", e.getTypeText(), e.getText());
                break;
        }
    }

    //here is a template to handle all notifications
    //uncomment and replace the function bodies after your needs (by default it will just log the events, using most of the SIPNotification class member functions)

    public void onPopup( SIPNotification.Popup e)
    {
        logger.atDebug().log("** POPUP: {}", e.toString());
    }
    public void onLine( SIPNotification.Line e)
    {
        logger.atDebug().log("** LINE: {}", e.toString());
    }
    public void onStatus( SIPNotification.Status e)
    {
        // Line or global call state has changed
        final long seqNum = eventSequenceNumber.incrementAndGet();

        EventSoftphoneStatus ev = new EventSoftphoneStatus(
            e.getStatusText(),
            e.getStatus(),
            e.getLine(),
            e.getPeer(),
            e.getLocalname(),
            e.getEndpointType(),
            e.getEndpointTypeText(),
            e.getPeerDisplayname(),
            e.getCallID(),
            e.getOnline(),
            e.getOnlineText(),
            e.getRegistered(),
            e.getRegisteredText(),
            e.getIncall(),
            e.getIncallText(),
            e.getMute(),
            e.getMuteText(),
            e.getHold(),
            e.getHoldText(),
            e.getEncrypted(),
            e.getVideo(),
            e.getGroup(),
            e.getRtpsent(),
            e.getRtprec(),
            e.getRtploss(),
            e.getRtplosspercent(),
            e.getVideoHold(),
            e.getVideoRtpsent(),
            e.getVideoRtprec(),
            e.getServerstats(),
            seqNum);

        logger.atDebug().log("** STATUS: seqNo:{} {}/{} line:{} peer:{} local:{} eptype:{}/{} callid:{} online:{}/{} registered:{}/{} incall:{}/{} mute:{}/{} hold:{}/{}",
        seqNum, Integer.toString(e.getStatus()), e.getStatusText(), e.getLine(), e.getPeer(), e.getLocalname(), Integer.toString(e.getEndpointType()), e.getEndpointTypeText(), e.getCallID(), Integer.toString(e.getOnline()), e.getOnlineText(), Integer.toString(e.getRegistered()), e.getRegisteredText(), Integer.toString(e.getIncall()), e.getIncallText(), Integer.toString(e.getMute()), e.getMuteText(), Integer.toString(e.getHold()), e.getHoldText());
        CallsManager.PostToWorkQueue(ev);
    }

    public void onDTMF( SIPNotification.DTMF e)
    {
        logger.atDebug().log("** DTMF: {}", e.toString());
    }
    public void onINFO( SIPNotification.INFO e)
    {
        logger.atDebug().log("** INFO: {}", e.toString());
    }
    public void onUSSD( SIPNotification.USSD e)
    {
        logger.atDebug().log("** USSD: {}", e.toString());
    }
    public void onChat( SIPNotification.Chat e)
    {
        logger.atDebug().log("** CHAT: {}", e.toString());
    }
    public void onChatReport( SIPNotification.ChatReport e)
    {
        logger.atDebug().log("** CHATREPORT: {}", e.toString());
    }
    public void onChatComposing( SIPNotification.ChatComposing e)
    {
        logger.atDebug().log("** CHATCOMPOSING: {}", e.toString());
    }
    public void onShouldReset( SIPNotification.ShouldReset e)
    {
        logger.atDebug().log("** SHOULDRESET: {}", e.toString());
    }
    public void onPlayReady( SIPNotification.PlayReady e)
    {
        logger.atDebug().log("** PLAYREADY: {}", e.toString());
    }
    public void onSRS( SIPNotification.SRS e)
    {
        logger.atDebug().log("** SRS: {}", e.toString());
    }
    public void onSIP( SIPNotification.SIP e)
    {
        logger.atDebug().log("** SIP: {}", e.toString());
    }
    public void onBlock( SIPNotification.Block e)
    {
        logger.atDebug().log("** BLOCK: {}", e.toString());
    }
    public void onVAD( SIPNotification.VAD e)
    {
        logger.atDebug().log("** VAD: {}", e.toString());
    }
    public void onRTPE( SIPNotification.RTPE e)
    {
        logger.atDebug().log("** RTPE: {}", e.toString());
    }
    public void onRTPT( SIPNotification.RTPT e)
    {
        logger.atDebug().log("** RTPT: {}", e.toString());
    }
    public void onRTPStat( SIPNotification.RTPStat e)
    {
        logger.atDebug().log("** RTPSTAT: {}", e.toString());
    }
    public void onCredit( SIPNotification.Credit e)
    {
        logger.atDebug().log("** CREDIT: {}", e.toString());
    }
    public void onRating( SIPNotification.Rating e)
    {
        logger.atDebug().log("** RATING: {}", e.toString());
    }
    public void onServerContacts( SIPNotification.ServerContacts e)
    {
        logger.atDebug().log("** SERVERCONTACTS: {}", e.toString());
    }
    public void onMWI( SIPNotification.MWI e)
    {
        logger.atDebug().log("** MWI: {}", e.toString());
    }
    public void onNewContact( SIPNotification.NewContact e)
    {
        logger.atDebug().log("** NEWUSER: {}", e.toString());
    }
    public void onAnswer( SIPNotification.Answer e)
    {
        logger.atDebug().log("** ANSWER: {}", e.toString());
    }
    public void onVideo( SIPNotification.Video e)
    {
        logger.atDebug().log("** VIDEO: {}", e.toString());
    }

    public void onAPIResult(SIPNotification.a e) {
        logger.atDebug().log("** APIResult: {}", e.toString());
    }

    public void onLicKey(SIPNotification.c e) {
        logger.atDebug().log("** ONLICKEY: {}", e.toString());
    }
}

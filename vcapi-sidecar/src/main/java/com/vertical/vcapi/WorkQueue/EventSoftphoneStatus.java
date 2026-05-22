package com.vertical.vcapi.WorkQueue;

import webphone.SIPNotification;

// This is a clone of the webphone.SIPNotification.Status class, because:
//   - Mizutech provides us a pointer to a structure that changes
//   - There is no public "clone" method to replicate the event, so we do.
//     See where we instantiate this. Everything is defined in the same order
//     as defined in SIPNotification$Status.class.

public record EventSoftphoneStatus(
    String statustext,
    int status,
    int line,
    String peername,
    String localname,
    int endpointtype,
    String endpointtypetext,
    String peerdisplayname,
    String callid,
    int online,
    String onlinetext,
    int registered,
    String registeredtext,
    int incall,
    String incalltext,
    int mute,
    String mutetext,
    int hold,
    String holdtext,
    int encrypted,
    int video,
    String group,
    long rtpsent,
    long rtprec,
    long rtploss,
    int rtplosspercent,
    int video_hold,
    long video_rtpsent,
    long video_rtprec,
    String serverstats,
    long sequenceNumber
) implements WorkQueueItem {

    public EventSoftphoneStatus {
        // You may add other code inside this constructor
    }
}

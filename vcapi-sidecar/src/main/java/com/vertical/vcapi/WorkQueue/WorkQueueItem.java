package com.vertical.vcapi.WorkQueue;

/**
 * Sealed interface representing an item of work in one of the
 * work queues (CallManager or SidecarMain).
 */
public sealed interface WorkQueueItem
    permits EventCDR, EventFromPod, EventFromSP, EventSipRegister,
            EventSPBLF, EventSPEvent, EventSPLog, EventSPPresence,EventSPStart,
            EventSPStop, RequestFromClient, RequestToPod,
            ResponseFromPod, ResponseToClient, SysShutdown,RequestToSignalR,
            LoginResponseEvent, LogoutRequest, RequestToCallsManager,
            NATSServiceRequest, EventSoftphoneStatus, EventNATSStatus,
            ExecuteRunnable, EventToClient {
   
    // Any common data or constructor code can go here
}

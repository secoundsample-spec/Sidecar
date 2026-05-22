# The WorkQueue Sealed Interface

This directory contains the base definition for the Sealed Interface `WorkQueueItem` and its derivative record classes. Together, these comprise the fundamental data structure in the sidecar.

Refer to [this chapter](https://docs.oracle.com/en/java/javase/17/language/sealed-classes-and-interfaces.html) of Java 17 Updates for more details.

## Why Use It?

The sidecar by design is event-driven. Each functional worker thread processes its workqueue and otherwise sleeps. All external events, including client REST requests, Pod events, and softphone events must
be processed on a worker thread. Therefore, all event handlers are
*message producers*.

It follows that new message types and their handlers will be defined,
so the process should be easy.

## How It Works

### Define the Sealed Interface

`WorkQueueItem.java` defines the sealed interface, on which other records are based. The definition primarily includes a `permits` clause which enumerates all of the records
defined off the base sealed interface.

It may have additional methods or a more complicated constructor, but it is not necessary at this time.

### Define Separate Interfaces

Each unique event or message results in the definition of a record which encapsulates all required data. Each definition primarily consists of a
special constructor which includes every field defined in the record. Your constructor can also execute any other special code.

### Create a Record

To create a record, simply define a variable of the specific record type and
invoke its constructor.

*Tip:* For asynchronous events, if the data payload isn't *too large*, simply create a new sealed interface record class that matches the data payload.

The Mizutech softphone generates many different events with types. Here is
an example of one event listener which repackages the event and queues it to
the CallsManager work queue. The CDR record has many fields, and we just pass them on for
the eventual consumer(s).
```Java
public void onCDR( SIPNotification.CDR e)
{
    // Notification containing CDR record for the just-ended call

    EventCDR event = new EventCDR(e.getCalled(), e.getCaller(),
                                  e.getConnectTime(), e.getDiscParty(),
                                  e.getDiscPartyText(), e.getDiscReason(),
                                  e.getDuration(), e.getLine(),
                                  e.getPeer(), e.getPeerAddress());
    postToCMWorkQueue(event, "EventCDR");
}
```

### Use the Record

Once a record is created, it can be used wherever the base sealed interface `WorkQueueItem` is used.

### Selection Logic

The big bonus is that `switch` statements can be used on any item in the
sealed interface and use the specific type as the `case` clause; for example:
```java
WorkQueueItem element = null;
boolean queueFailed = false;

try {
    element = callsWorkQueue.poll(
                CallsManagerTimeoutPeriodMsec,
                TimeUnit.MILLISECONDS);
} catch (InterruptedException e) { queueFailed = true; }

if (element != null) {
    // Pattern match the flavor and invoke its dispatcher
    switch (element) {
        case EventCDR cdr           -> handleCDR(cdr);
        case EventSipRegister regE  -> handleRegister(regE);
        case EventSPBLF blf         -> handleBLF(blf);
        case EventSPEvent ev        -> handleEvent(ev);
        case EventSPPresence presE  -> handlePresence(presE);
        case EventSPStart strtE     -> handleStart(strtE);
        case EventSPStop stpE       -> handleStop(stpE);
        default                     -> logger.atWarn().log(
                                            "Unhandled Softphone event! '{}'",
                                            element.toString());
    }
}
```
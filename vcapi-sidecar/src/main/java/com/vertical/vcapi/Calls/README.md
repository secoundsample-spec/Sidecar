# Voice Calling and Softphone Classes

This directory contains classes dealing with the Mizutech softphone and
voice call management.

# Event Notifications

Mizutech delivers asynchronous notitifications via its `SIPNotificationListener` and
`SIPNotification` base class which is inherited for each type of notification of interest.
`SoftphoneListener.java` is our implementation, which includes stubs for each type
of notification.

When we receive a notification here, we create an appropriate `WorkQueueItem` object, fill it
with the event details, and offer it to the `CallsManager` work queue.
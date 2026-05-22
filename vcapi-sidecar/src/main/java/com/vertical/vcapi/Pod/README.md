# Pod Gateway Logic

This directory hosts the business logic and high-level connection patterns to
the Vertical Pod, which the sidecar needs to provide complete services.

The initial class is `PodGateway`, which implements a Runnable, the fundamental execution
unit in the sidecar. As with the other Runnables in the sidecar, the life cycle goes:
* Static Init() method called by main(). Assume Pod connectin parameters aren't available yet.
* Constructor called by main(). *(Connection parameters for arguments?)* This launches the run() method.
* A CompletableFuture is used to synchronize with the management thread when run() terminates.

Most important:
* All meaningful work that is done, is done off the run() work queue loop. This means:
** Listeners for external events create their sealed interface record and post it to the work queue.
** Requests for Pod services from other threads likewise create a sealed interface record and post it.
** If requests and replies require tracking, that is up to the implementation.
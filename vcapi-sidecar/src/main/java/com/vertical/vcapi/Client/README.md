# Client Gateway Logic

This directory hosts "web service" back end for the Javalin front end to which the client connects.

The initial class is `ClientGW`, which implements a Runnable, the fundamental execution
unit in the sidecar. As with the other Runnables in the sidecar, the life cycle goes:
* Static Init() method called by main().
* Constructor called by main(), with any specific configuration Javalin. This launches the run() method.
* A CompletableFuture is used to synchronize with the management thread when run() terminates.

**Most important:** All meaningful work that is done, is done off the run() work queue loop. This means:
* Javalin method handlers create a sealed interface record containing the request content and post it to **_a_** work queue.
* All client responses are generated off the work queue and asynchronously posted to the client.
* If requests and replies require tracking, that is up to the implementation.
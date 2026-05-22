# VCAPI-Sidecar

VCAPI and softphone implemented as a JAR sidecar.
This is a Maven project implementation of an exportable JAR containing JVoIP.jar. After
building, the consumable JAR is located under ./target.

# Table of Contents

* [**Design Guidelines**](#design-guidelines)
  * [**Database Classes**](#database-classes)
  * [**Audio Classes**](#audio-classes)
  * [**CallsManager and Calls Classes**](#callsmanager-and-calls-classes)
  * [**SidecarMain Class**](#sidecarmain-class)
  * [**Util Classes**](#util-classes)
* [**Logging**](#logging)
  * [**Output Format**](#output-format)
  * [**Fluent Logging API**](#fluent-logging-api)
  * [**Parameterized Logging**](#parameterized-logging)
  * [**How to Use**](#how-to-use)
* [**Development Notes**](#development-notes)
  * [**To Compile and Run**](#to-compile-and-run)
  * [**Prerequisites to Build**](#prerequisites-to-build)
    * [*Ubuntu*](#ubuntu)
    * [*Red Hat and Rocky*](#red-hat-and-rocky)

# Design Guidelines

* The sidecar is an event-based message passing proxy with some added
business value and state logic.

* Each thread ("Runnable," actually) services a LinkedBlockingQueue to which other components can post. The Runnable may ignore the message, process and consume it completely, perform some logic and forward it to
other services, or some combination of this.

* Messages are based on Sealed Interfaces, a concept introduced in Java 21.
Our based sealed interface is the `WorkQueueItem`. New message types
are "permitted" under the `WorkQueueItem` and defined as simple POJOs (Plain Old Java Objects). See [README.md](WorkQueue/README.md) in the `WorkQueue` directory for details.

* Sidecar initialization:
    - All major classes have ::Init() called.
    - CallsManager::Init() starts the Mizutech softphone but waits for SIP credentials.
    - (TBD) "Phone home" to validate the API and other stuff.
    - Initialize Javalin and open localhost:4447 for a client connection.

* Nothing much happens until user does POST /vcapi/login. GET requests on
components returns basic info about that component.

* The Java source directory layout will mirror VPMA's layout, with directories of categories below the main `vcapi` directory. Each directory can have an arbitrary number of related classes. Any listener classes should be defined with their overall category. These are the existing directories and some possible candidates:
    * Calls (CallsManager and Softphone and friends)
    * Client (Client Gateway, Javalin handlers and event generators)
    * Pod (Pod Gateway - connection and traffic)
    * Util (Utility classes used by others)
        * SignalR - Low-level SignalR handlers
    * (TBD) Session (API certification, user login and logout)
    * (TBD) Applications (Application proxy to the Pod - might be too generic)
    * (TBD) People (contacts, extensions, groups)
    * (TBD) Call Logs
    * (TBD) Audio (audio hardware, audio configuration, tone generators, wav players)
    * (TBD) Database (generic persistent store for classes that need it)

* The single source file in the `vcapi` directory is `SidecarMain.java`, the entry point
for the sidecar, which bootstraps the rest of the sidecar classes.

## Database Classes
*(In development)* A local database is needed for fundamental purposes:
* Saved context, mostly for diagnostic uploads:
    * API certification information
    * Pod connection information
    * Session information (appropriately anonymized)
    * SIP configuration
    * Audio device selection and configuration

A main Database class instance manages the persistent store, performing any
initialization and validation functions. This instance is used to expose methods for provider classes for other classes. For example, `SipConfigContentProvier.java` in the Database directory is the helper class
to save and retrieve the SIP configuration.
Any persistent store for the sidecar should be implemented using one of the following options:
* The [SQLite-JDBC](https://github.com/xerial/sqlite-jdbc) package, the industry standard, storing everything in a single .db file, and includes crash protection.
* Java [H2](http://h2database.com/html/main.html), implemented in native Java, runs in the same process space as the sidecar, and has a "JSON" data type which can leverage schema files like `common-schemas.yaml` from VCAPI. We really don't store these data types.
* MVStore, the fast engine underneath [H2](http://h2database.com/html/main.html). MVStore is incredibly fast, but only
supports key-value pairs.

## Audio Classes
Audio is supported through two mechanisms: audio hardware device selection and
audio device configuration.

The AudioHardware class exposes static methods to obtain a list of the
active audio devices on the system (filtered to be suitable for VoIP), and the current audio device. Another method allows the sidecar to change the audio device to be used for future calls.

The AudioConfig class exposes methods to query and change the configuration of the active audio device. This includes microphone mute/unmute, speaker mute/unmute, and speaker volume change by delta or absolute.

## CallsManager and Calls Classes

The `CallsManager` implements the helper layer between VCAPI and the Mizutech softphone. It implements and enforces the following features:
* One active call at a time - "active" meaning "live audio."
* One call can be on hold at a time.
* A call placed on manual hold can be merged into a conference, but cannot be transferred.
* There is no "flash" functionality.
* Consult call legs can be Transferred or Conferenced.
* Certain functions require App support or iPECS key codes

* `CallsManager` instantiates (but does not start) the `Softphone`, which wraps Mizutech:
    ``` Java
    softPhone = new SoftPhone().
    ```
* Once SIP credentials are known (login is completed), `Softphone` is started from any object with access:
    ``` Java
    m_CallsManager.setSipUserConfiguration(user, server, auth, pass, dispName, blfExtensions);
    ```

* Data the `CallsManager` class takes care of:
    - Map/hash of calls under its purvue
    - SIP Settings
    - Consistency check of calls hash:
        - Only one call on hold at a time
        - Only one active call at a time

* Each `Call` object holds
    - "Current" state of the call and its parameters
    - Accumulated statistics for the call

## SidecarMain Class

The SidecarMain class is the "bootstrap" class for the sidecar and the
other classes.

### SidecarMain.main() Method
The main() function does the following:
* Sets the logger "root" level to the default level from Util.LoggerUtil.
* Parses any command line arguments are stores them under the AppCmdArgs registry.
* Loads any helper native libraries (codecs for the softphone) if necessary. This only performs actions on Windows, and as native library loading occurs automatically on Linux.
* Creates its own work queue, creates the ExecutorService for handling the Runnables on Virtual Threads, and then instantiates its own Runnable.
* `main()` at this point waits for its Runnable's future to complete, where it exits.

### SidecarMain.run() Runnable
SidecarMain's Runnable is responsible for initializing and instantiating the other classes.

* Calls the static `Init()` function for all major classes that have Runnables. Typically, `Init()` is used to create the Runnable's work queue. Some classes have special requirements:
    * The `Database::Init()` function `(TBD)` instantiates the local database provider for other classes and validates any existing datastore. Other classes can use their database helper classes after this.
    * The `Pod::Init()` function is responsible for validating the API, and returns an error if it fails.
    * The `CallsManager::Init()` function initializes the softphone and starts it, but it does not attempt to register until SIP credentials are established.
* One all `Init()` calls have successfully completed, the SidecarMain Runnable instantiates all the major classes, which in turn invokes each's Runnable.

## Util Classes

The Util directory contains various utility classes.

# Logging
Logging will use the following packages and policies:
* Sidecar logging will be *completely local*. This, to minimize unnecessary network traffic.
* Local log files will have a protection mask of "`rw-------`", meaning accessible only by the user running the app. (This is currently disabled, as the feature is broken on Windows.)
* Logging must never log to standard output (which would conflict with an Electron front end.
* Local logging is configured for log file rotation (daily or 10MB) and compression, and expiration (keep 7 archives up to 50MB total).
* Logging must redact sensitive information. The configured Appender uses pattern/replace logic to redact the values for `auth=`, `password=`, and `token=` keys. This can be enhanced as necessary.
* Default logging level for all classes is "INFO". This is initialized with the "Root" logger.
* Logging levels will be configurable by class, using a map. Classes may modify their own filter or change another class' filter by its name.
* The `Logback` package, which is similar to `log4j` but is simpler and extremely fast.
* The server (Pod) or client will have the ability to dynamically adjust the logging level of any class.

Refer to [`logback.xml`](./src/main/resources/logback.xml) for Logback configuration.

## Output Format
Logging format is defined in the configuration file, [`logback.xml`](./src/main/resources/logback.xml). It should be self-explanatory.

## Fluent Logging API
A "fluent logging API" refers to one where a log message is constructed bit by bit from different producers, ultimately emitted (or not) at the conclusion.

A particular feature of the `LoggingEventBuilder` class at the core are the `atTrace()`, `atDebug()`, `atInfo()`, `atWarn()`, and `atError()` methods. For disabled log levels, these methods return an instance of `LogEventBuilder` which does nothing, thus preserving nanosecond performance.

**All log generation must use a flavor of the `atXxxx()` method to generate the log record.** See [**How To Use**](#how-to-use) for an example.

## Parameterized Logging
*How* the argument list is constructed for `Logger` use is extremely important. Specifically, `String` expressions like '**+**' are a big no-no. This is because Java will evaluate the `String` expression in the argument list first, before invoking the `Logger` methods which determine if the log will be emitted at all.

Modern loggers support argument substitution using brace pairs "**{}**" as placeholders for a variable argument list entry. Logback does not support any fancy formatting within the "**{}**"
construct, it tries to render the argument as best as it can, unless the argument is a simple type.

Classically, one would write:
``` Java
    logger.debug("Temperature: " + temp + " Humidity: " + hum + "%");
```
Java always evaluates the `String` argument expression, even if the logging level isn't `DEBUG` or `TRACE`.

More modern and efficient:
``` Java
    logger.atDebug().log("Temperature: {} Humidity: {}%", temp, hum);
```
In this case, unless the logging level for the logger is `DEBUG` or `TRACE`, a no-op log instance is generated, and the argument list is never evaluated unless the log is enabled.

**All log generation must use parameterized argument lists, and not `String` expressions.** Use of conversion methods (`toString()`) is obviously encouraged.

## How To Use

Logback has a very simple interface to create individual Loggers and to set the logging level for them. Logback supports a naming hierarchy, but we will
only use the "Root" logger and a set of loggers below that. These loggers will inherit the level set for the Root logger.

Typically, only two `imports` are required, the base Logger package, and our
the class name for each Logger. Typical class modules will use the following boilerplate:
``` Java
import org.slf4j.Logger;    // SLF4J logger core
import com.vertical.vcapi.Util.LoggerUtil;  // VCAPI log helpers

public class MyClass {
    private static final String thisClassStr = MyClass.class.getName();
    private static final Logger logger = LoggerUtil.getLogger(thisClassStr);
    private static final String defaultLevel = LoggerUtil.DEFAULT_LEVEL;

    public static void Init() {
        LoggerUtil.setLevel(thisClassStr, defaultLevel);
    }

    public MyClass() {

        // Not necessary if done in Init()
        LoggerUtil.setLevel(thisClassStr, defaultLevel);

        logger.atDebug().log("Current log level: {}",
                             LoggerUtil.getLevel(thisClassStr));
    }
}
```
# Development Notes

## To Compile and Run

To compile and package the JAR (if the softphone JAR is stored on Gitea):
```
$ mvn --settings ~/settings-gitea.xml clean package
```
This drops the output JAR under the target/ directory.

Setup the settings-gitea.xml file by adding your username where {USERNAME} is, and your application token where ${USER_AUTHTOKEN} is. Application tokens can be generated at https://gitea-server.vertical.com:3000/user/settings/applications

### Javalin Sidecar Manual Invocation
Valid on all platforms.
```
$ java -jar target/VCAPI-Sidecar-m.n.p.jar
```

### Javalin Sidecar User Service

*TBD*

## Minimal Runtime
This section lists the minimal required packages in order to run the sidecar.

* `openjdk-21-jre` - Only the Java 21 runtime is required.

## Prerequisites to Build

1. Install Maven and a OpenJDK version 21.
2. Open the firewall.
3. Set up audio. On the head, ensure your sound device is configured and working.

### Ubuntu
In Ubuntu 24.04, the ufw firewall appears to be disabled by default.
```sh
$ sudo apt install maven openjdk-21-jdk
$ sudo ufw disable
```

### Red Hat and Rocky
The firewall must be specifically opened for SIP and OPUS.
```sh
$ sudo dnf install maven-openjdk21 java-21-openjdk-devel
$ sudo firewall-cmd --permanent --add-service=sip
$ sudo firewall-cmd --permanent --add-port=4000-4100/udp
$ sudo firewall-cmd --reload
```

### Windows
Visual Studio Code works well with the following extensions (or equivalent):
* Java, installed from Microsoft or Oracle
* Maven for Java
* Language Support for Java by Red Hat
* Extension Pack for Java

**Note:** On Windows, the native libraries bundled into the sidecar must be extracted to local DLL files. This occurs during startup. If the files already exists, no further action is taken. Logging at the DEBUG level shows this process.
# Java LLD: Logger --- Design Takeaways

## 1. Appender owns its dependencies

An `Appender` should expose a small interface:

``` java
public interface Appender {
    void append(LogRecord record);
}
```

A concrete appender owns the collaborators it needs to perform that
operation.

``` java
public class ConsoleAppender implements Appender {
    private final Formatter formatter;
    private final BufferedWriter writer;

    public ConsoleAppender(Formatter formatter, BufferedWriter writer) {
        this.formatter = formatter;
        this.writer = writer;
    }

    @Override
    public synchronized void append(LogRecord record) throws IOException {
        writer.write(formatter.format(record));
        writer.newLine();
        writer.flush();
    }
}
```

The caller only supplies the `LogRecord`. It does not need to know which
formatter or writer the appender uses.

### Why not pass Formatter and BufferedWriter to every append call?

This is possible:

``` java
void append(
    LogRecord record,
    Formatter formatter,
    BufferedWriter writer
) {
    // Format and write
}
```

But it pushes dependency management onto the caller and allows the
dependencies to vary on every invocation.

  -----------------------------------------------------------------------
  Constructor-injected dependencies   Method parameters
  ----------------------------------- -----------------------------------
  Configured once when the appender   Supplied on every call
  is created                          

  Consistent across calls             Could vary between calls

  Simple `append(record)` API         Larger, noisier API

  Appender encapsulates its           Caller coordinates collaborators
  collaborators                       
  -----------------------------------------------------------------------

**Takeaway:** Use constructor injection when a dependency is part of an
object's stable configuration or identity. Pass a value to a method when
it is genuinely specific to that operation.

## 2. Why use `private final`?

``` java
private final Formatter formatter;
private final BufferedWriter writer;
```

`final` prevents the fields from being reassigned after construction.

It does not make the referenced objects immutable. A `BufferedWriter`
remains mutable and stateful even when the reference is final.

For example:

``` java
formatter = new SimpleFormatter(); // Not allowed after construction
```

The reference cannot be replaced, but methods on the referenced object
can still change its internal state.

**Takeaway:** `private final` is a good default for dependencies that
are supplied at construction and should remain associated with that
instance.

## 3. Resource ownership: who creates and closes the writer?

There are two reasonable designs.

### Option A: Inject the writer

``` java
public class FileAppender implements Appender {
    private final Formatter formatter;
    private final BufferedWriter writer;

    public FileAppender(Formatter formatter, BufferedWriter writer) {
        this.formatter = formatter;
        this.writer = writer;
    }
}
```

This makes the appender easy to test and allows the caller to configure
the destination. However, the ownership contract must be clear: who is
responsible for flushing and closing the writer?

### Option B: Let the appender create and own the writer

``` java
public class FileAppender implements Appender, AutoCloseable {
    private final Formatter formatter;
    private final BufferedWriter writer;

    public FileAppender(Formatter formatter, Path path) throws IOException {
        this.formatter = formatter;
        this.writer = Files.newBufferedWriter(path);
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
```

This makes the appender responsible for the resource lifecycle.

For a console appender, using `System.out` directly may be sufficient.
It generally should not close the process-wide standard output stream.

**Takeaway:** Choose one clear resource-ownership model. Avoid ambiguous
ownership where both the caller and appender might try to close the same
writer.

## 4. Logger-level threshold filtering

A threshold on each `Logger` instance is practical.

Assume the enum is ordered from least severe to most severe:

``` java
public enum LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}
```

Then a logger can filter messages before creating or dispatching a
record:

``` java
public class Logger {
    private final LogLevel threshold;

    public Logger(LogLevel threshold) {
        this.threshold = threshold;
    }

    public void log(LogLevel level, String message) {
        if (level.compareTo(threshold) < 0) {
            return;
        }

        // Create LogRecord and send it to appenders.
    }
}
```

For an `INFO` threshold:

-   `DEBUG` is discarded.
-   `INFO`, `WARN`, and `ERROR` are accepted.

This is convenient when a component or logger needs one overall logging
policy.

### Logger-level versus appender-level thresholds

**Logger-level threshold**

``` text
Logger (INFO threshold)
        |
        +----> ConsoleAppender
        |
        +----> FileAppender
```

All appenders receive only records that pass the logger's threshold.

**Appender-level thresholds**

``` text
                 Logger
                   |
          +--------+--------+
          |                 |
   ConsoleAppender     FileAppender
     (WARN)              (DEBUG)
```

Different destinations can receive different levels. For example, the
console can show warnings and errors while the file records debug
messages too.

**Interview approach:** Start with a logger-level threshold unless the
requirements explicitly call for different filtering policies per
appender. Add appender-level filtering when that requirement appears.

### Note about enum ordering

Using `compareTo()` relies on enum declaration order. That is fine for a
small interview implementation if the order is deliberate and
documented.

For a design where severity ordering should not depend on declaration
position, define an explicit numeric severity:

``` java
public enum LogLevel {
    DEBUG(10),
    INFO(20),
    WARN(30),
    ERROR(40);

    private final int severity;

    LogLevel(int severity) {
        this.severity = severity;
    }

    public int severity() {
        return severity;
    }
}
```

Then compare `level.severity()` with `threshold.severity()`.

## 5. Formatter belongs naturally in the Appender

The formatter can be injected through the appender constructor:

``` java
public interface Formatter {
    String format(LogRecord record);
}
```

``` java
public class ConsoleAppender implements Appender {
    private final Formatter formatter;

    public ConsoleAppender(Formatter formatter) {
        this.formatter = formatter;
    }
}
```

This is an application of the Strategy Pattern: the appender delegates
formatting to a replaceable strategy.

The same `LogRecord` can be rendered differently by different appenders:

``` text
LogRecord
   |
   +----> ConsoleAppender + SimpleFormatter
   |          [INFO] Payment successful
   |
   +----> FileAppender + JsonFormatter
              {"level":"INFO","message":"Payment successful"}
```

If the logger formats the record before dispatching it, all appenders
receive the same preformatted representation. That makes it harder for
different destinations to use different formats.

**Takeaway:** Keep formatting inside the appender when each destination
may need its own representation.

## 6. Suggested responsibility split

``` text
Logger
  - Holds the logger-level threshold.
  - Checks whether a message should be logged.
  - Creates a LogRecord.
  - Dispatches the record to registered appenders.

Appender
  - Defines append(LogRecord).
  - Represents a destination for log records.

ConsoleAppender / FileAppender
  - Own or receive the output resource.
  - Hold a Formatter.
  - Format and write the record.
  - Handle the relevant output and resource lifecycle.

Formatter
  - Converts a LogRecord into a string representation.

LogRecord
  - Carries the timestamp, message, level, thread, and other event data.
```

The Logger should not need to know whether an appender writes to the
console, a file, or another destination.

## 7. Thread-safety consideration

If multiple threads can call `append()` on the same appender, writes
must be coordinated so that output from different records does not
become interleaved.

For a simple synchronous interview implementation, synchronizing the
append operation is a reasonable starting point:

``` java
@Override
public synchronized void append(LogRecord record) {
    // Format and write the complete record.
}
```

This is not the only production solution. An asynchronous logging design
could instead use a queue and a dedicated writer thread.

Also consider whether `flush()` should happen on every append. It
improves visibility of recent output but can reduce throughput. The
choice depends on the requirements.

## 8. Interview-ready design decisions

  -----------------------------------------------------------------------
  Concern                             Starting design
  ----------------------------------- -----------------------------------
  Appender API                        `append(LogRecord)`

  Formatter                           Constructor-injected dependency

  Writer                              Appender-owned or
                                      constructor-injected, with clear
                                      lifecycle

  Dependency fields                   `private final`

  Threshold                           Logger-level

  Multiple output destinations        Multiple Appender implementations

  Different output formats            Formatter strategy per appender

  Concurrent writes                   Synchronize writes for a simple
                                      synchronous design

  Asynchronous logging                Add only if required
  -----------------------------------------------------------------------

## 9. How to explain the design in an interview

A concise explanation:

> The Logger is responsible for filtering messages based on its
> configured threshold, creating a LogRecord, and dispatching it to
> registered appenders. Each appender encapsulates its output
> destination and formatting strategy. I inject the formatter through
> the constructor so that the same appender can support different
> formats without changing its implementation. The appender exposes a
> small `append(LogRecord)` method, keeping the Logger independent of
> output details. For the initial design, I use a logger-level threshold
> and synchronous appending. I would introduce per-appender thresholds
> or asynchronous dispatch if the requirements called for them.

## 10. Quick revision checklist

Before finishing a Logger LLD interview, be ready to explain:

-   [ ] Why Formatter and writer are constructor dependencies rather
    than parameters to every `append()` call.
-   [ ] What `private final` guarantees, and what it does not guarantee.
-   [ ] Who owns and closes a `BufferedWriter`.
-   [ ] Why a logger-level threshold is a reasonable starting point.
-   [ ] When per-appender thresholds become useful.
-   [ ] Why formatting can belong to each appender.
-   [ ] How concurrent writes are protected.
-   [ ] What changes would be needed for asynchronous logging.

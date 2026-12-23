# Java LLD Notes: Logger, Rate Limiter, and Concurrency

A revision guide covering the concepts discussed while studying **Design
a Logger & Rate Limiter**.

------------------------------------------------------------------------

## 1. Java `record`

A Java `record` is a concise way to declare a data-carrier class.
Records were finalized in Java 16.

``` java
record LogRecord(
    Instant time,
    LogLevel level,
    String thread,
    String message
) {}
```

The compiler generates:

-   Private, final fields for the record components.
-   A constructor that initializes those components.
-   Accessor methods named after the components, such as `time()` and
    `level()`.
-   Implementations of `equals()`, `hashCode()`, and `toString()`.

For example:

``` java
LogRecord record = new LogRecord(
    Instant.now(),
    LogLevel.INFO,
    Thread.currentThread().getName(),
    "Application started"
);

System.out.println(record.message());
```

### Records are not suitable for mutable bucket state

A record's component fields are final. You cannot later do this:

``` java
record.tokens = 5; // Compilation error
```

Records are also only **shallowly immutable**: if a component refers to
a mutable object, that object may still be changed unless it is
protected separately.

**Use records** for data carriers such as log events, DTOs, and
immutable value objects.

**Use a regular class** when an object needs mutable state, as a token
bucket does.

------------------------------------------------------------------------

## 2. `CopyOnWriteArrayList`

`CopyOnWriteArrayList` is a thread-safe implementation of `List` from
`java.util.concurrent`.

Its defining behaviour is that a write operation creates a new
underlying array rather than modifying the array that existing readers
may be using.

``` java
private final List<Appender> appenders =
    new CopyOnWriteArrayList<>();
```

### What happens during a write?

Suppose the current array contains:

``` text
Array A: [ConsoleAppender, FileAppender]
```

A writer adds `RemoteAppender`:

1.  The writer coordinates with other writers using an internal lock.
2.  It creates a new array and copies the existing elements.
3.  It adds the new element to the new array.
4.  It publishes the new array as the current array.

After publication:

``` text
Array B: [ConsoleAppender, FileAppender, RemoteAppender]
```

### What if a reader is still using Array A?

The reader continues using Array A. Replacing the list's current array
reference does not invalidate references already held by readers.

-   Existing iterators continue over their original snapshot.
-   A new iterator created after publication sees Array B.
-   The old array can be garbage-collected once nothing references it.

Readers do not wait for a writer to finish copying, and a writer does
not wait for existing readers to finish iterating. Writers do, however,
coordinate with other writers.

### Snapshot iterator example

``` java
CopyOnWriteArrayList<String> list =
    new CopyOnWriteArrayList<>();

list.add("Console");
list.add("File");

Iterator<String> iterator = list.iterator();

list.add("Remote");

while (iterator.hasNext()) {
    System.out.println(iterator.next());
}
```

Output:

``` text
Console
File
```

The iterator was created before `"Remote"` was added, so it sees the
earlier snapshot.

### When is it useful?

It is a good fit when reads and iteration are frequent but writes are
rare:

-   Logger appender lists
-   Configuration listeners
-   Other read-heavy collections

It is usually a poor fit for frequent writes because every write copies
the array and creates allocation overhead.

**Important:** It makes iteration over the list safe. It does not
automatically make the individual objects stored in the list
thread-safe.

------------------------------------------------------------------------

## 3. `ConcurrentHashMap.computeIfAbsent()`

A rate limiter can maintain one bucket per user:

``` java
private final Map<String, Bucket> userTokens =
    new ConcurrentHashMap<>();
```

`computeIfAbsent()` returns the value for a key if it already exists. If
it does not exist, it invokes a mapping function, stores the returned
value, and returns it.

``` java
Bucket b = userTokens.computeIfAbsent(
    key,
    k -> new Bucket(capacity, System.currentTimeMillis())
);
```

Conceptually:

``` text
If key exists:
    return the existing Bucket

Otherwise:
    create a Bucket using the mapping function
    insert it
    return the new Bucket
```

### What is `k`?

`k` is simply the lambda parameter. It represents the key passed to the
mapping function.

These parameter names are equivalent:

``` java
k -> new Bucket(capacity, System.currentTimeMillis())

userKey -> new Bucket(capacity, System.currentTimeMillis())

keyValue -> new Bucket(capacity, System.currentTimeMillis())
```

The parameter name is your choice. In this example, the key is not used
inside the lambda, so a name such as `ignored` would also be valid.

If needed, the lambda can use the key:

``` java
Bucket b = userTokens.computeIfAbsent(key, userKey -> {
    double initialTokens =
        userKey.startsWith("premium") ? 20 : 5;

    return new Bucket(
        initialTokens,
        System.currentTimeMillis()
    );
});
```

### Why not use `containsKey()` followed by `put()`?

This is unsafe as a check-then-act sequence:

``` java
if (!userTokens.containsKey(key)) {
    userTokens.put(key, new Bucket(capacity, System.currentTimeMillis()));
}
```

Two threads could both observe that the key is absent and both create a
bucket. One value could overwrite the other.

`ConcurrentHashMap.computeIfAbsent()` performs the mapping operation
atomically for the key, avoiding competing initializations of the same
mapping.

**Important:** Atomic map initialization does not make the mutable
fields inside a `Bucket` thread-safe. We still need synchronization when
updating those fields.

------------------------------------------------------------------------

## 4. Token Bucket rate-limiting algorithm

The Token Bucket algorithm controls how frequently a user can make
requests while allowing limited bursts.

Each user has an independent bucket containing:

-   `tokens`: the number of currently available tokens.
-   `lastRefillTime`: the timestamp used for the previous refill
    calculation.

The limiter has:

-   `capacity`: the maximum number of tokens the bucket can hold.
-   `tokensPerSec`: the refill rate.

Every allowed request consumes one token.

### Example

Suppose:

``` text
Capacity = 5 tokens
Refill rate = 1 token per second
Cost per request = 1 token
```

The bucket starts full:

``` text
[●] [●] [●] [●] [●]   5 tokens
```

Five immediate requests can be allowed. A sixth immediate request is
rejected because no tokens remain.

After waiting two seconds, two tokens are replenished, allowing two more
requests.

### Lazy replenishment

We do not need a background thread constantly adding tokens.

Instead, whenever a request arrives, calculate how many tokens should
have accumulated since the previous refill calculation.

The calculation is:

\[ `\text{newTokens}`{=tex} = `\min`{=tex}`\left`{=tex}(
`\text{capacity}`{=tex}, `\text{currentTokens}`{=tex} +
`\text{elapsedSeconds}`{=tex} `\times `{=tex}`\text{tokensPerSec}`{=tex}
`\right`{=tex}) \]

If time is measured in milliseconds:

\[ `\text{elapsedSeconds}`{=tex} =
`\frac{\text{nowMillis} - \text{lastRefillMillis}}{1000.0}`{=tex} \]

The `.0` matters: it ensures floating-point division rather than integer
division.

### The three core steps

**Step 1: Replenish**

``` java
b.tokens = Math.min(
    capacity,
    b.tokens +
        ((now - b.lastRefillTime) / 1000.0) * tokensPerSec
);
```

For example:

``` text
Current tokens = 3
Elapsed time = 5 seconds
Refill rate = 2 tokens/second

Calculated tokens = 3 + (5 × 2) = 13
Capacity = 10

Result = min(10, 13) = 10
```

The bucket must never exceed its capacity.

**Step 2: Update the timestamp**

``` java
b.lastRefillTime = now;
```

This ensures the next request calculates elapsed time from the current
refill calculation, rather than counting the same elapsed time again.

**Step 3: Consume a token or reject**

``` java
if (b.tokens >= 1) {
    b.tokens--;
    return true;
}

return false;
```

A request costs one complete token, so checking `>= 1` is clearer and
safer than checking `> 0`.

------------------------------------------------------------------------

## 5. Why synchronize on an individual bucket?

The bucket's `tokens` and `lastRefillTime` are mutable shared state. Two
threads processing requests for the same user must not update that state
concurrently without coordination.

Use:

``` java
synchronized (b) {
    // Refill tokens, update timestamp, consume token
}
```

### Why not synchronize on the entire map?

A global lock would serialize requests for all users, even though each
user has an independent bucket.

With per-bucket locking:

``` text
Thread 1                  Thread 2
User A                    User B
Locks Bucket A            Locks Bucket B
Refills and consumes      Refills and consumes
Unlocks Bucket A          Unlocks Bucket B
```

Both operations can proceed concurrently.

If two requests for User A arrive at the same time, they both need the
same bucket lock. One waits until the other finishes, ensuring the token
calculation and consumption happen in sequence.

This is called **fine-grained locking** or **per-key locking**.

### Interview-ready explanation

> We use per-key synchronization to minimize lock contention. Requests
> belonging to the same user must be serialized because they modify
> shared bucket state. Requests belonging to different users operate on
> independent buckets and can execute concurrently. This improves
> throughput compared with using a global lock.

------------------------------------------------------------------------

## 6. Why is `Bucket` a static nested class?

A class declared inside another class is a nested class. A nested class
can be static or non-static.

### Non-static inner class

``` java
class TokenBucketLimiter {
    private double capacity = 10;

    class Bucket {
        double tokens;

        Bucket() {
            tokens = capacity;
        }
    }
}
```

A non-static inner-class object is associated with a particular instance
of the enclosing class. It has an implicit reference to that outer
instance.

Conceptually, the compiler maintains a reference often represented as
`this$0`:

``` text
Bucket object
    |
    +---- implicit reference ----> TokenBucketLimiter object
```

That reference lets the inner class access instance members of its
enclosing object, such as `capacity`.

You instantiate it through an outer instance:

``` java
TokenBucketLimiter limiter = new TokenBucketLimiter();
TokenBucketLimiter.Bucket bucket = limiter.new Bucket();
```

### Static nested class

``` java
class TokenBucketLimiter {
    private double capacity = 10;

    static class Bucket {
        double tokens;

        Bucket(double capacity) {
            this.tokens = capacity;
        }
    }
}
```

A static nested class does not hold an implicit reference to a
particular enclosing object. It cannot directly access the outer class's
instance fields, so required values are passed explicitly.

``` java
Bucket bucket = new Bucket(capacity);
```

### Why use static for this rate limiter?

A bucket only needs to maintain its own state:

-   Available tokens
-   Last refill timestamp

It does not need to access the `TokenBucketLimiter` instance that
created it.

Declaring it static:

1.  Avoids an unnecessary implicit reference to the outer object.
2.  Makes the bucket's independence explicit.
3.  Keeps the nested class logically grouped with the limiter.

`static` does **not** mean there can only be one bucket. You can create
one bucket per user, or thousands of buckets.

------------------------------------------------------------------------

## 7. Consolidated implementation

This version brings together the concepts discussed above. It uses a
regular mutable static nested class for the bucket, `computeIfAbsent()`
for bucket creation, and per-bucket synchronization for state updates.

``` java
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

interface RateLimiter {
    boolean allow(String key);
}

class TokenBucketLimiter implements RateLimiter {

    private static class Bucket {
        double tokens;
        long lastRefillTime;

        Bucket(double tokens, long lastRefillTime) {
            this.tokens = tokens;
            this.lastRefillTime = lastRefillTime;
        }
    }

    private final double capacity;
    private final double tokensPerSec;

    private final Map<String, Bucket> userTokens =
        new ConcurrentHashMap<>();

    TokenBucketLimiter(double capacity, double tokensPerSec) {
        this.capacity = capacity;
        this.tokensPerSec = tokensPerSec;
    }

    @Override
    public boolean allow(String key) {

        Bucket b = userTokens.computeIfAbsent(
            key,
            userKey -> new Bucket(
                capacity,
                System.currentTimeMillis()
            )
        );

        synchronized (b) {
            long now = System.currentTimeMillis();

            // 1. Replenish tokens based on elapsed time.
            b.tokens = Math.min(
                capacity,
                b.tokens +
                    ((now - b.lastRefillTime) / 1000.0)
                    * tokensPerSec
            );

            // 2. Update the refill timestamp.
            b.lastRefillTime = now;

            // 3. Consume one token if available.
            if (b.tokens >= 1) {
                b.tokens--;
                return true;
            }

            return false;
        }
    }
}
```

### Implementation notes

-   Validate that `capacity` and `tokensPerSec` are positive.
-   `System.currentTimeMillis()` is used here for readability. For
    elapsed-time measurement, `System.nanoTime()` is preferable because
    it is monotonic and is not affected by wall-clock adjustments.
-   If using `System.nanoTime()`, convert the elapsed nanoseconds to
    seconds using `1_000_000_000.0`.
-   A production implementation should consider removing inactive user
    buckets, since the map can otherwise grow as new user keys arrive.
-   The `Bucket` fields are deliberately mutable, and their updates are
    protected by `synchronized (b)`.

------------------------------------------------------------------------

## 8. Final revision checklist

  -----------------------------------------------------------------------
  Concept                             Remember
  ----------------------------------- -----------------------------------
  Java record                         Concise, shallowly immutable data
                                      carrier

  CopyOnWriteArrayList                New array on writes; snapshot
                                      iteration for readers

  `computeIfAbsent()`                 Atomically creates a missing
                                      mapping

  Lambda parameter (`k`)              Ordinary parameter name; can be
                                      renamed

  Token Bucket                        Refill, cap, consume

  Lazy replenishment                  Calculate tokens when a request
                                      arrives

  Per-bucket synchronization          Same user's requests are serialized

  Static nested class                 No implicit reference to an
                                      enclosing instance

  `System.nanoTime()`                 Preferred for measuring elapsed
                                      time
  -----------------------------------------------------------------------

## 9. Practice questions

Try answering these without looking at the notes:

1.  Why is a Java record unsuitable for the mutable `Bucket` state?
2.  What happens if an iterator is created before a
    `CopyOnWriteArrayList` write?
3.  What does `computeIfAbsent()` do when the key already exists?
4.  Why is `containsKey()` followed by `put()` not a safe substitute?
5.  Why do we cap the token count at `capacity`?
6.  Why update `lastRefillTime` after replenishment?
7.  Why use `synchronized (b)` instead of synchronizing on the entire
    map?
8.  Why can two different users' requests proceed concurrently?
9.  What does `static` change about a nested `Bucket` class?
10. Why is `System.nanoTime()` preferable for measuring elapsed time?

**Core mental model:** The Logger uses separate abstractions for log
data, formatting, and destinations. The rate limiter uses one mutable
bucket per key, safely initialized in a concurrent map and protected by
a per-bucket lock.
import java.time.Instant;
import java.util.concurrent.CopyOnWriteArrayList;

class Logger {
    private final LogLevel threshold;
    private final List<Appender> appenders = new CopyOnWriteArrayList<Appender>();

    Logger(LogLevel threshold) {
        this.threshold = threshold;
    }
    
    void addAppender(Appender a) {
        this.appenders.add(a);
    }

    void log(LogLevel level, String message) {
        if (level.compareTo(threshold) < 0) return;
        LogRecord record = new LogRecord(Instant.now().toString(), message, level, Thread.currentThread().getName());
        for (Appender appender: appenders) {
            appender.append(record);
        }
    }
    
    void info(String message) {
        log(LogLevel.INFO, message);
    }

    void error(String message) {
        log(LogLevel.ERROR, message);
    }
}
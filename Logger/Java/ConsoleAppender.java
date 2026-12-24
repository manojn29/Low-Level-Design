import Appender;

public class ConsoleAppender implements Appender {
    @override
    public synchronized void append(LogRecord logRecord) {
        System.out.println(logRecord.thread() + "~ " + logRecord.timestamp() + "-" + logRecord.logLevel() + "[" + logRecord.log() + "]");
    }
}
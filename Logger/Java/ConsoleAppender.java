import Appender;

public class ConsoleAppender implements Appender {
    @override
    private final Formatter f;

    public ConsoleAppender(Formatter f) {
        this.f = f;
    }

    public synchronized void append(LogRecord logRecord) {
        System.out.println(f.format(logRecord));
    }
}
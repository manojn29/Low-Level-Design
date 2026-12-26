import Formatter;
import LogLevel;

public class SimpleFormatter implements Formatter{
    @override
    public String format(LogRecord log) {
        return String.format(log.thread().toString() + log.logLevel().toString() + log.timestamp() + "[" + log.log() + "]");
    }
}
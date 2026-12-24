import Formatter;
import LogLevel;

public class SimpleFormatter implements Formatter{
    @override
    public String format(LogLevel level, String log) {
        return String.format(level.toString() + System.currentTimeMillis() + "[" + log + "]");
    }
}
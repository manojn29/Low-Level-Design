/**
 * Formatter
 */

import LogLevel;

public interface Formatter {
    String format(LogRecord log);
}
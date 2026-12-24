/**
 * Formatter
 */

import LogLevel;

public interface Formatter {
    String format(LogLevel level, String log);
}
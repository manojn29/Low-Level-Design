import java.nio.file.Path;
import Appender;

class FileAppender implements Appender {
    private final Path path;

    FileAppender(String path) {
        this.path = Path.of(path);
    }

    public void append(LogRecord logRecord) {

    }
}
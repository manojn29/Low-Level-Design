import java.util.concurrent.CopyOnWriteArrayList;

class Logger {
    List<Appender> appenders = new CopyOnWriteArrayList<Appender>();
    
}
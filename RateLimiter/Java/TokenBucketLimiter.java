import RateLimiter;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Instant;

class TokenBucketLimiter implements RateLimiter {
    private static class Bucket {
        double tokens;
        long lastAccessTime;

        Bucket(double tokens, long lastAccessTime) {
            this.tokens = tokens;
            this.lastAccessTime = lastAccessTime;
        }
    }

    private final double capacity, tokensPerSec;
    private final Map<String, Bucket> userTokens = new ConcurrentHashMap<String, Bucket>();

    TokenBucketLimiter(double capacity, double tokensPerSec) {
        this.capacity = capacity;
        this.tokensPerSec = tokensPerSec;
    }

    public boolean allow(String key) {
        Bucket b = userTokens.computeIfAbsent(key, k -> new Bucket(this.capacity, System.currentTimeMillis()));
        synchronized(b) {
            long now = System.currentTimeMillis();
            b.tokens = Math.min(capacity, b.tokens + (now - lastAccessTime) / (1000) * tokensPerSec);
            b.lastAccessTime = now;
            if (b.tokens >= 1){
                b.tokens--;
                return true;
            }
            return false;
        }
    }
}
import RateLimiter;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Instant;

class TokenBucketLimiter implements RateLimiter {
    private record Bucket {long tokens; long lastAccessTime;}
    private final long capacity;
    private final long tokensPerSec;
    private final Map<String, Bucket> userTokens = new ConcurrentHashMap<String, long>();

    TokenBucketLimiter(long tokens, long capacity, long tokensPerSec) {
        this.capacity = capacity;
        this.tokensPerSec = tokensPerSec;
    }

    public boolean allow(String key) {
        Bucket b = userTokens.computeIfAbsent(key, k -> new Bucket(tokens = this.capacity, tokensPerSec = this.tokensPerSec));
        synchronized(b) {
            long now = System.currentTimeMillis();
            b.tokens = Math.min(capacity, b.tokens + (now - lastAccessTime) / (tokensPerSec * 1000));
            if (b.tokens > 0){
                b.tokens--;
                b.lastAccessTime = now;
                return true;
            }
            return false;
        }
    }
}
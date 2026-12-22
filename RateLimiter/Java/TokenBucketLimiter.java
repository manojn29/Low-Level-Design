import RateLimiter;
import java.util.concurrent.ConcurrentHashMap;

class TokenBucketLimiter implements RateLimiter {
    private final long tokens;
    private final long capacity;
    private final long tokensPerSec;
    private final Map<String, long> userTokens = new ConcurrentHashMap<String, long>();

    TokenBucketLimiter(long tokens, long capacity, long tokensPerSec) {
        this.tokens = tokens;
        this.capacity = capacity;
        this.tokensPerSec = tokensPerSec;
    }

}
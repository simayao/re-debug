package fixture;

import com.github.redebug.agent.Recorder;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Async;

public class AsyncAnnotatedService {
    @Async
    public Future<Integer> run(AtomicInteger counter) {
        if (!Recorder.isActive()) throw new AssertionError("@Async lost recording context");
        return CompletableFuture.completedFuture(counter.incrementAndGet());
    }
}

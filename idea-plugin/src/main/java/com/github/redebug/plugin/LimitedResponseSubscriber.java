package com.github.redebug.plugin;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Reads at most limit + 1 bytes, then cancels the body while preserving HTTP timeouts. */
final class LimitedResponseSubscriber implements HttpResponse.BodySubscriber<byte[]> {
    private final int capacity;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final CompletableFuture<byte[]> body = new CompletableFuture<>();
    private Flow.Subscription subscription;

    LimitedResponseSubscriber(int limit) { capacity = limit + 1; }
    @Override public CompletionStage<byte[]> getBody() { return body; }
    @Override public void onSubscribe(Flow.Subscription value) {
        subscription = value;
        value.request(1);
    }
    @Override public void onNext(List<ByteBuffer> buffers) {
        for (ByteBuffer buffer : buffers) {
            int count = Math.min(buffer.remaining(), capacity - bytes.size());
            byte[] chunk = new byte[count];
            buffer.get(chunk);
            bytes.write(chunk, 0, chunk.length);
            if (bytes.size() == capacity) {
                body.complete(bytes.toByteArray());
                subscription.cancel();
                return;
            }
        }
        subscription.request(1);
    }
    @Override public void onError(Throwable error) { body.completeExceptionally(error); }
    @Override public void onComplete() { body.complete(bytes.toByteArray()); }
}

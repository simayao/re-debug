package com.github.redebug.sample.scenario;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.github.redebug.sample.scenario.ScenarioOrderController.*;

@Service
public class ScenarioOrderService {
    private final ScenarioOrderRepository repository;
    private final ScenarioCarrierClient carrier;
    private final ExecutorService workers;
    private static final Map<String, Long> CATALOG = Map.of("BOOK", 5900L, "KEYBOARD", 29900L, "MOUSE", 12900L);

    public ScenarioOrderService(ScenarioOrderRepository repository, ScenarioCarrierClient carrier) {
        this.repository = repository; this.carrier = carrier;
        AtomicInteger thread = new AtomicInteger();
        workers = Executors.newFixedThreadPool(2, task -> {
            Thread worker = new Thread(task, "scenario-worker-" + thread.incrementAndGet()); worker.setDaemon(true); return worker;
        });
    }
    public OrderResult create(OrderRequest request) throws Exception {
        validate(request);
        Work state = new Work(UUID.randomUUID().toString());
        state.probe.self = state.probe; // stable object-reference/cycle display
        state.status = "PRICING";
        long subtotal = priceItems(request.items(), state);
        long tierDiscount = recursiveDiscount(subtotal, request.recursionDepth());
        long couponDiscount = resolveCoupon(request.coupon(), subtotal, state);
        state.subtotalCents = subtotal;
        state.discountCents = Math.min(subtotal, tierDiscount + couponDiscount);
        state.probe.values = new int[]{request.items().size(), request.recursionDepth(), state.lines.size()};
        state.attributes.put("customer", request.customer()); state.attributes.put("lines", state.lines);
        state.status = "ASYNC_CHECKS";
        CompletableFuture<Risk> riskTask = CompletableFuture.supplyAsync(() -> risk(request, subtotal), workers);
        CompletableFuture<Shipping> shippingTask = CompletableFuture.supplyAsync(() -> shipping(request.customer().address(), subtotal), workers);
        Risk risk;
        Shipping shipping;
        try {
            risk = riskTask.get(5, TimeUnit.SECONDS);
            shipping = shippingTask.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            state.status = "ASYNC_FAILED";
            throw new ScenarioFailure(state.orderId, "Async risk check failed", failure.getCause());
        } finally {
            riskTask.cancel(true); shippingTask.cancel(true);
        }
        state.attributes.put("risk", risk); state.attributes.put("shipping", shipping);
        long total = subtotal - state.discountCents + shipping.feeCents();
        state.status = "BOOKING";
        String carrierReference = carrier.book(state.orderId, request.customer().address().region(), total);
        if ("BEFORE_PERSIST".equals(request.failureStage())) throw new ScenarioFailure(state.orderId, "Requested failure before persistence", null);
        state.status = "PERSISTING";
        repository.insert(state.orderId, request.customer().id(), total, carrierReference);
        state.status = "PERSISTED";
        if ("AFTER_PERSIST".equals(request.failureStage())) throw new ScenarioFailure(state.orderId, "Requested failure after committed insert", null);
        state.status = "COMPLETED";
        return new OrderResult(state.orderId, state.status, subtotal, state.discountCents, shipping.feeCents(), total,
            risk, carrierReference, List.copyOf(state.lines), List.copyOf(state.warnings));
    }
    private void validate(OrderRequest request) {
        if (request == null || request.customer() == null || request.customer().id() == null || request.customer().id().isBlank()
            || request.customer().id().length() > 64 || request.customer().address() == null
            || !Set.of("EAST", "WEST", "REMOTE").contains(String.valueOf(request.customer().address().region())))
            throw new IllegalArgumentException("customer.id and address.region (EAST/WEST/REMOTE) are required");
        if (request.items() == null || request.items().isEmpty() || request.items().size() > 10) throw new IllegalArgumentException("1..10 items are required");
        for (Item item : request.items()) if (item == null || !CATALOG.containsKey(String.valueOf(item.sku())) || item.quantity() < 1 || item.quantity() > 100)
            throw new IllegalArgumentException("Known SKU and quantity 1..100 are required");
        if (request.recursionDepth() < 0 || request.recursionDepth() > 6) throw new IllegalArgumentException("recursionDepth must be 0..6");
        if (request.failureStage() != null && !Set.of("NONE", "BEFORE_PERSIST", "AFTER_PERSIST", "ASYNC_RISK").contains(request.failureStage()))
            throw new IllegalArgumentException("Unknown failureStage");
    }
    private long priceItems(List<Item> items, Work state) {
        long runningTotal = 0;
        for (int index = 0; index < items.size(); index++) {
            Item item = items.get(index);
            long unitPrice = CATALOG.get(item.sku());
            long lineTotal = unitPrice * item.quantity();
            runningTotal += lineTotal;
            state.lines.add(new PricedLine(index, item.sku(), item.quantity(), unitPrice, lineTotal));
            state.probe.history.add(runningTotal); // successive snapshots must retain different frozen values
        }
        return runningTotal;
    }
    private long recursiveDiscount(long subtotal, int remaining) {
        if (remaining == 0) return 0;
        long current = subtotal / 100;
        long nested = recursiveDiscount(subtotal, remaining - 1);
        return current + nested;
    }
    private long resolveCoupon(String coupon, long subtotal, Work state) {
        try { return couponAmount(coupon, subtotal); }
        catch (IllegalArgumentException recoverable) { state.warnings.add(recoverable.getMessage()); return 0; }
    }
    private long couponAmount(String coupon, long subtotal) {
        if (coupon == null || coupon.isBlank()) return 0;
        if ("SAVE10".equals(coupon)) return subtotal / 10;
        throw new IllegalArgumentException("Unknown coupon; continued without coupon discount");
    }
    private Risk risk(OrderRequest request, long subtotal) {
        if ("ASYNC_RISK".equals(request.failureStage())) throw new IllegalStateException("Requested worker-thread failure");
        int score = subtotal > 100000 ? 70 : 15;
        if ("GOLD".equals(request.customer().tier())) score -= 10;
        return new Risk(score, score >= 60 ? "REVIEW" : "PASS", Thread.currentThread().getName());
    }
    private Shipping shipping(Address address, long subtotal) {
        long base = "REMOTE".equals(address.region()) ? 1800 : 600;
        long fee = subtotal >= 50000 && base == 600 ? 0 : base;
        return new Shipping(address.region(), fee, Thread.currentThread().getName());
    }
    public Map<String, Long> effects() throws Exception { return Map.of("databaseRows", repository.count(), "carrierHttpRequests", (long) carrier.requests()); }
    @PreDestroy public void close() { workers.shutdownNow(); }

    public record PricedLine(int index, String sku, int quantity, long unitPriceCents, long totalCents) {}
    public record Risk(int score, String decision, String thread) {}
    public record Shipping(String region, long feeCents, String thread) {}
    public record OrderResult(String orderId, String status, long subtotalCents, long discountCents, long shippingCents,
                              long totalCents, Risk risk, String carrierReference, List<PricedLine> lines, List<String> warnings) {}
    public static final class ScenarioFailure extends RuntimeException {
        final String orderId;
        ScenarioFailure(String orderId, String message, Throwable cause) { super(message, cause); this.orderId = orderId; }
    }
    static final class Work {
        final String orderId;
        String status;
        long subtotalCents, discountCents;
        final List<PricedLine> lines = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final Map<String, Object> attributes = new LinkedHashMap<>();
        final Probe probe = new Probe();
        Work(String orderId) { this.orderId = orderId; }
    }
    static final class Probe {
        Probe self;
        int[] values;
        final List<Long> history = new ArrayList<>();
    }
}

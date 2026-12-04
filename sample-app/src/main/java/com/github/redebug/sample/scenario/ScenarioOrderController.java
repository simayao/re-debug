package com.github.redebug.sample.scenario;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/debug-scenarios")
public class ScenarioOrderController {
    private final ScenarioOrderService service;
    public ScenarioOrderController(ScenarioOrderService service) { this.service = service; }

    @PostMapping("/orders")
    public ScenarioOrderService.OrderResult create(@RequestBody OrderRequest request) throws Exception {
        return service.create(request);
    }
    @GetMapping("/effects")
    public Map<String, Long> effects() throws Exception { return service.effects(); }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalid(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(Map.of("error", failure.getMessage()));
    }
    @ExceptionHandler(ScenarioOrderService.ScenarioFailure.class)
    public ResponseEntity<Map<String, String>> failure(ScenarioOrderService.ScenarioFailure failure) {
        return ResponseEntity.internalServerError().body(Map.of("error", failure.getMessage(), "orderId", failure.orderId));
    }

    public record Address(String city, String region) {}
    public record Customer(String id, String tier, Address address) {}
    public record Item(String sku, int quantity) {}
    public record OrderRequest(Customer customer, List<Item> items, String coupon, int recursionDepth, String failureStage) {}
}

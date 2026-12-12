package com.github.redebug.sample;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
class BrowserScenarioController {
    @GetMapping("/redebug-scenario/api")
    Map<String, Object> query(@RequestParam(defaultValue = "0") int delay,
                              @RequestParam(defaultValue = "false") boolean fail) throws InterruptedException {
        Thread.sleep(Math.max(0, Math.min(delay, 1000)));
        if (fail) throw new IllegalStateException("ReDebug scenario sample failure");
        return Map.of("delay", delay);
    }
}

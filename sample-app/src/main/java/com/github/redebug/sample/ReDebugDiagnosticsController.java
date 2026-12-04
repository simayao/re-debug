package com.github.redebug.sample;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class ReDebugDiagnosticsController {
    @GetMapping("/diagnostics")
    public Map<String, Object> diagnostics() {
        List<String> inputArguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
        boolean agentInjected = inputArguments.stream()
            .anyMatch(argument -> argument.startsWith("-javaagent:") && argument.contains("redebug-agent"));

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("redebugAgentInjected", agentInjected);
        result.put("jvmInputArguments", inputArguments);
        return result;
    }
}

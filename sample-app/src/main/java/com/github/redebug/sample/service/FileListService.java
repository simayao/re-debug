package com.github.redebug.sample.service;

import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

@Service
public class FileListService {
    public List<String> listFiles(String path) {
        String normalized = normalize(path);
        return buildDemoResult(normalized);
    }

    private String normalize(String path) {
        if (path == null || path.trim().isEmpty()) return "/";
        String normalized = path.trim();
        return normalized.endsWith("/") && normalized.length() > 1
            ? normalized.substring(0, normalized.length() - 1)
            : normalized;
    }

    private List<String> buildDemoResult(String path) {
        return Arrays.asList(path + "/alpha.txt", path + "/beta.txt");
    }
}

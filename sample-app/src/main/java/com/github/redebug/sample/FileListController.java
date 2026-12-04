package com.github.redebug.sample;

import com.github.redebug.sample.service.FileListService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping
public class FileListController {
    private final FileListService fileListService;

    public FileListController(FileListService fileListService) {
        this.fileListService = fileListService;
    }

    @GetMapping("/ping")
    public String ping() {
        return "pong";
    }

    @PostMapping("/filelist")
    public FileListResponse fileList(@RequestBody FileListRequest request) {
        return new FileListResponse(request.path(), fileListService.listFiles(request.path()));
    }

    public record FileListRequest(String path) {}

    public record FileListResponse(String path, List<String> files) {}
}

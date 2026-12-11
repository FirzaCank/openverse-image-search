package com.example.imgfetch;

import java.util.Map;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/fetch-jobs")
public class FetchJobController {

    private final FetchJobService service;

    public FetchJobController(FetchJobService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> start(@RequestBody(required = false) @Valid FetchRequest request) {
        FetchJob job = request == null
                ? service.start(null, null)
                : service.start(request.classes(), request.perClass());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("jobId", job.id()));
    }

    @GetMapping("/{id}")
    public JobSnapshot status(@PathVariable String id) {
        return service.find(id)
                .map(FetchJob::snapshot)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown job"));
    }
}

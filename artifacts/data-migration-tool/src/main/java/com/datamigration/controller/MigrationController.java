package com.datamigration.controller;

import com.datamigration.model.*;
import com.datamigration.service.MigrationService;
import com.datamigration.service.TestingService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.sql.Connection;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Controller
public class MigrationController {

    private final MigrationService migrationService;
    private final TestingService testingService;
    private final ConcurrentHashMap<String, MigrationTask> tasks = new ConcurrentHashMap<>();

    public MigrationController(MigrationService migrationService, TestingService testingService) {
        this.migrationService = migrationService;
        this.testingService = testingService;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    @PostMapping(value = "/api/test-connection", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ConnectionTestResult testConnection(@RequestBody ConnectionConfig config) {
        ConnectionTestResult result = new ConnectionTestResult();
        try (Connection conn = migrationService.getConnection(config)) {
            List<TableInfo> tables = migrationService.getTables(conn);
            result.setSuccess(true);
            result.setTableCount(tables.size());
            result.setMessage("Connected successfully. Found " + tables.size() + " table(s).");
        } catch (Exception e) {
            result.setSuccess(false);
            result.setMessage("Connection failed: " + e.getMessage());
        }
        return result;
    }

    @PostMapping(value = "/api/migration/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, String> startMigration(@RequestBody MigrationRequest request) {
        String id = UUID.randomUUID().toString();
        MigrationTask task = new MigrationTask();
        tasks.put(id, task);
        migrationService.runAsync(request.getSource(), request.getTarget(), request.isTruncateTarget(), task);
        return Map.of("migrationId", id);
    }

    @GetMapping(value = "/api/migration/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ResponseBody
    public SseEmitter streamMigration(@PathVariable String id) {
        SseEmitter emitter = new SseEmitter(3_600_000L);
        MigrationTask task = tasks.get(id);

        if (task == null) {
            new Thread(() -> {
                try {
                    MigrationEvent err = new MigrationEvent();
                    err.setType("error");
                    err.setMessage("Migration session not found");
                    emitter.send(SseEmitter.event().name("error").data(err));
                    emitter.complete();
                } catch (Exception ex) {
                    emitter.completeWithError(ex);
                }
            }).start();
            return emitter;
        }

        new Thread(() -> {
            int lastIndex = 0;
            try {
                while (true) {
                    List<MigrationEvent> events = task.getEvents();
                    while (lastIndex < events.size()) {
                        MigrationEvent event = events.get(lastIndex++);
                        emitter.send(SseEmitter.event()
                            .name(event.getType())
                            .data(event));
                    }
                    if (task.isCompleted()) {
                        emitter.complete();
                        break;
                    }
                    Thread.sleep(200);
                }
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "sse-stream-" + id).start();

        return emitter;
    }

    @PostMapping(value = "/api/run-tests", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public List<TableTestResult> runTests(@RequestBody MigrationRequest request) {
        return testingService.runTests(request.getSource(), request.getTarget());
    }
}

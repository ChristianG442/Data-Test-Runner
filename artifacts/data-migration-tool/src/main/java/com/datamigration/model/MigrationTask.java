package com.datamigration.model;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

public class MigrationTask {
    private final CopyOnWriteArrayList<MigrationEvent> events = new CopyOnWriteArrayList<>();
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private final AtomicBoolean failed = new AtomicBoolean(false);

    public void addEvent(MigrationEvent event) {
        events.add(event);
    }

    public List<MigrationEvent> getEvents() {
        return events;
    }

    public boolean isCompleted() {
        return completed.get();
    }

    public void setCompleted(boolean value) {
        completed.set(value);
    }

    public boolean isFailed() {
        return failed.get();
    }

    public void setFailed(boolean value) {
        failed.set(value);
    }
}

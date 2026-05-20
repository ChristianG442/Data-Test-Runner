package com.datamigration.model;

public class MigrationEvent {
    private String type;
    private String table;
    private long sourceRows;
    private long migratedRows;
    private String message;
    private boolean success;

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getTable() { return table; }
    public void setTable(String table) { this.table = table; }

    public long getSourceRows() { return sourceRows; }
    public void setSourceRows(long sourceRows) { this.sourceRows = sourceRows; }

    public long getMigratedRows() { return migratedRows; }
    public void setMigratedRows(long migratedRows) { this.migratedRows = migratedRows; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public boolean isSuccess() { return success; }
    public void setSuccess(boolean success) { this.success = success; }
}

package com.datamigration.model;

public class TableTestResult {
    private String tableName;
    private boolean passed;
    private long sourceRowCount;
    private long targetRowCount;
    private boolean rowCountMatch;
    private boolean tableExistsInTarget;
    private String message;

    public String getTableName() { return tableName; }
    public void setTableName(String tableName) { this.tableName = tableName; }

    public boolean isPassed() { return passed; }
    public void setPassed(boolean passed) { this.passed = passed; }

    public long getSourceRowCount() { return sourceRowCount; }
    public void setSourceRowCount(long sourceRowCount) { this.sourceRowCount = sourceRowCount; }

    public long getTargetRowCount() { return targetRowCount; }
    public void setTargetRowCount(long targetRowCount) { this.targetRowCount = targetRowCount; }

    public boolean isRowCountMatch() { return rowCountMatch; }
    public void setRowCountMatch(boolean rowCountMatch) { this.rowCountMatch = rowCountMatch; }

    public boolean isTableExistsInTarget() { return tableExistsInTarget; }
    public void setTableExistsInTarget(boolean tableExistsInTarget) { this.tableExistsInTarget = tableExistsInTarget; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
}

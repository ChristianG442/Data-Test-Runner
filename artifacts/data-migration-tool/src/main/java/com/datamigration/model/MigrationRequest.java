package com.datamigration.model;

public class MigrationRequest {
    private ConnectionConfig source;
    private ConnectionConfig target;
    private boolean truncateTarget = false;

    public ConnectionConfig getSource() { return source; }
    public void setSource(ConnectionConfig source) { this.source = source; }

    public ConnectionConfig getTarget() { return target; }
    public void setTarget(ConnectionConfig target) { this.target = target; }

    public boolean isTruncateTarget() { return truncateTarget; }
    public void setTruncateTarget(boolean truncateTarget) { this.truncateTarget = truncateTarget; }
}

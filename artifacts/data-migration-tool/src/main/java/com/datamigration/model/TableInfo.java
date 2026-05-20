package com.datamigration.model;

import java.util.Objects;

public class TableInfo {
    private final String schema;
    private final String name;

    public TableInfo(String schema, String name) {
        this.schema = schema;
        this.name = name;
    }

    public String getSchema() { return schema; }
    public String getName() { return name; }

    public String getQualifiedName() {
        return "[" + schema + "].[" + name + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TableInfo)) return false;
        TableInfo that = (TableInfo) o;
        return Objects.equals(schema, that.schema) && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(schema, name);
    }

    @Override
    public String toString() {
        return getQualifiedName();
    }
}

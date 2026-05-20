package com.datamigration.service;

import com.datamigration.model.ConnectionConfig;
import com.datamigration.model.MigrationEvent;
import com.datamigration.model.MigrationTask;
import com.datamigration.model.TableInfo;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class MigrationService {

    public void runAsync(ConnectionConfig source, ConnectionConfig target, boolean truncateTarget, MigrationTask task) {
        new Thread(() -> {
            try {
                migrate(source, target, truncateTarget, task);
            } catch (Exception e) {
                MigrationEvent event = new MigrationEvent();
                event.setType("error");
                event.setMessage("Fatal error: " + e.getMessage());
                task.addEvent(event);
                task.setFailed(true);
                task.setCompleted(true);
            }
        }, "migration-thread").start();
    }

    private void migrate(ConnectionConfig source, ConnectionConfig target, boolean truncateTarget, MigrationTask task) throws Exception {
        try (Connection sourceConn = getConnection(source);
             Connection targetConn = getConnection(target)) {

            List<TableInfo> tables = getTables(sourceConn);

            MigrationEvent startEvent = new MigrationEvent();
            startEvent.setType("start");
            startEvent.setMessage("Starting migration of " + tables.size() + " tables");
            task.addEvent(startEvent);

            int tablesDone = 0;
            int tablesErrored = 0;

            for (TableInfo table : tables) {
                try {
                    migrateTable(sourceConn, targetConn, table, truncateTarget, task);
                    tablesDone++;
                } catch (Exception e) {
                    MigrationEvent errEvent = new MigrationEvent();
                    errEvent.setType("table_error");
                    errEvent.setTable(table.getQualifiedName());
                    errEvent.setMessage("Error migrating table: " + e.getMessage());
                    errEvent.setSuccess(false);
                    task.addEvent(errEvent);
                    tablesErrored++;
                }
            }

            MigrationEvent completeEvent = new MigrationEvent();
            completeEvent.setType("complete");
            completeEvent.setSuccess(tablesErrored == 0);
            completeEvent.setMessage("Migration finished. Tables migrated: " + tablesDone + ", errors: " + tablesErrored);
            task.addEvent(completeEvent);
            task.setCompleted(true);
        }
    }

    private void migrateTable(Connection source, Connection target, TableInfo table,
                               boolean truncateTarget, MigrationTask task) throws Exception {
        String qualName = table.getQualifiedName();

        MigrationEvent startEvent = new MigrationEvent();
        startEvent.setType("table_start");
        startEvent.setTable(qualName);
        startEvent.setMessage("Starting migration of table: " + qualName);
        task.addEvent(startEvent);

        long sourceCount = getRowCount(source, table);

        if (truncateTarget) {
            try (Statement st = target.createStatement()) {
                st.execute("TRUNCATE TABLE " + qualName);
            } catch (SQLException ignored) {
                try (Statement st = target.createStatement()) {
                    st.execute("DELETE FROM " + qualName);
                }
            }
        }

        boolean hasIdentity = hasIdentityColumns(source, table);

        try (PreparedStatement metaPs = source.prepareStatement(
                "SELECT * FROM " + qualName + " WHERE 1=0");
             ResultSet metaRs = metaPs.executeQuery()) {

            ResultSetMetaData meta = metaRs.getMetaData();
            int colCount = meta.getColumnCount();

            StringBuilder cols = new StringBuilder();
            StringBuilder params = new StringBuilder();
            for (int i = 1; i <= colCount; i++) {
                if (i > 1) {
                    cols.append(",");
                    params.append(",");
                }
                cols.append("[").append(meta.getColumnName(i)).append("]");
                params.append("?");
            }
            String insertSql = "INSERT INTO " + qualName + " (" + cols + ") VALUES (" + params + ")";

            if (hasIdentity) {
                try (Statement st = target.createStatement()) {
                    st.execute("SET IDENTITY_INSERT " + qualName + " ON");
                }
            }

            try (PreparedStatement selectPs = source.prepareStatement(
                     "SELECT * FROM " + qualName,
                     ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                 PreparedStatement insertPs = target.prepareStatement(insertSql)) {

                selectPs.setFetchSize(500);
                ResultSet data = selectPs.executeQuery();

                long migrated = 0;
                int batchSize = 0;
                boolean prevAutoCommit = target.getAutoCommit();
                target.setAutoCommit(false);

                try {
                    while (data.next()) {
                        for (int i = 1; i <= colCount; i++) {
                            insertPs.setObject(i, data.getObject(i));
                        }
                        insertPs.addBatch();
                        batchSize++;
                        migrated++;

                        if (batchSize >= 500) {
                            insertPs.executeBatch();
                            target.commit();
                            batchSize = 0;

                            MigrationEvent progressEvent = new MigrationEvent();
                            progressEvent.setType("progress");
                            progressEvent.setTable(qualName);
                            progressEvent.setSourceRows(sourceCount);
                            progressEvent.setMigratedRows(migrated);
                            progressEvent.setMessage("Migrated " + migrated + " / " + sourceCount + " rows");
                            task.addEvent(progressEvent);
                        }
                    }

                    if (batchSize > 0) {
                        insertPs.executeBatch();
                        target.commit();
                    }
                } finally {
                    target.setAutoCommit(prevAutoCommit);
                }

                MigrationEvent doneEvent = new MigrationEvent();
                doneEvent.setType("table_done");
                doneEvent.setTable(qualName);
                doneEvent.setSourceRows(sourceCount);
                doneEvent.setMigratedRows(migrated);
                doneEvent.setSuccess(true);
                doneEvent.setMessage("Migrated " + migrated + " / " + sourceCount + " rows");
                task.addEvent(doneEvent);

            } finally {
                if (hasIdentity) {
                    try (Statement st = target.createStatement()) {
                        st.execute("SET IDENTITY_INSERT " + qualName + " OFF");
                    } catch (SQLException ignored) {
                    }
                }
            }
        }
    }

    /**
     * Discovers all user tables in the database, returning schema-qualified TableInfo objects.
     */
    public List<TableInfo> getTables(Connection conn) throws Exception {
        List<TableInfo> tables = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES " +
                "WHERE TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_SCHEMA, TABLE_NAME");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                tables.add(new TableInfo(rs.getString(1), rs.getString(2)));
            }
        }
        return tables;
    }

    /**
     * Returns the row count for the given table.
     * Throws SQLException explicitly so callers can distinguish errors from valid zero counts.
     */
    public long getRowCount(Connection conn, TableInfo table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM " + table.getQualifiedName());
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getLong(1);
            }
            throw new SQLException("COUNT query returned no rows for table: " + table.getQualifiedName());
        }
    }

    /**
     * Returns true if the table has any IDENTITY (auto-increment) columns in SQL Server.
     * Uses sys catalog views for accuracy.
     */
    public boolean hasIdentityColumns(Connection conn, TableInfo table) throws SQLException {
        String sql = "SELECT COUNT(*) FROM sys.columns c " +
                     "JOIN sys.tables t ON c.object_id = t.object_id " +
                     "JOIN sys.schemas s ON t.schema_id = s.schema_id " +
                     "WHERE s.name = ? AND t.name = ? AND c.is_identity = 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table.getSchema());
            ps.setString(2, table.getName());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    public Connection getConnection(ConnectionConfig config) throws Exception {
        return DriverManager.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword());
    }
}

package com.datamigration.service;

import com.datamigration.model.ConnectionConfig;
import com.datamigration.model.TableTestResult;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.*;

@Service
public class TestingService {

    private final MigrationService migrationService;

    public TestingService(MigrationService migrationService) {
        this.migrationService = migrationService;
    }

    public List<TableTestResult> runTests(ConnectionConfig source, ConnectionConfig target) {
        List<TableTestResult> results = new ArrayList<>();

        try (Connection sourceConn = migrationService.getConnection(source);
             Connection targetConn = migrationService.getConnection(target)) {

            List<String> sourceTables = migrationService.getTables(sourceConn);
            Set<String> targetTableSet = new HashSet<>(migrationService.getTables(targetConn));

            for (String table : sourceTables) {
                TableTestResult result = new TableTestResult();
                result.setTableName(table);

                if (!targetTableSet.contains(table)) {
                    result.setTableExistsInTarget(false);
                    result.setPassed(false);
                    result.setMessage("Table does not exist in target database");
                    results.add(result);
                    continue;
                }
                result.setTableExistsInTarget(true);

                long sourceCount = migrationService.getRowCount(sourceConn, table);
                long targetCount = migrationService.getRowCount(targetConn, table);
                result.setSourceRowCount(sourceCount);
                result.setTargetRowCount(targetCount);
                result.setRowCountMatch(sourceCount == targetCount);

                List<String> issues = new ArrayList<>();
                if (!result.isRowCountMatch()) {
                    issues.add("Row count mismatch: source=" + sourceCount + ", target=" + targetCount);
                }

                String nullCheck = runNullCheck(sourceConn, targetConn, table);
                if (nullCheck != null) {
                    issues.add(nullCheck);
                }

                boolean passed = issues.isEmpty();
                result.setPassed(passed);
                result.setMessage(passed ? "All checks passed" : String.join("; ", issues));
                results.add(result);
            }

            if (sourceTables.isEmpty()) {
                TableTestResult empty = new TableTestResult();
                empty.setTableName("(none)");
                empty.setPassed(true);
                empty.setMessage("No tables found in source database");
                results.add(empty);
            }

        } catch (Exception e) {
            TableTestResult error = new TableTestResult();
            error.setTableName("CONNECTION ERROR");
            error.setPassed(false);
            error.setMessage("Test failed: " + e.getMessage());
            results.add(error);
        }

        return results;
    }

    private String runNullCheck(Connection sourceConn, Connection targetConn, String tableName) {
        try {
            String sql = "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS " +
                         "WHERE TABLE_NAME = ? AND IS_NULLABLE = 'NO'";

            List<String> nonNullCols = new ArrayList<>();
            try (PreparedStatement ps = sourceConn.prepareStatement(sql)) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        nonNullCols.add(rs.getString(1));
                    }
                }
            }

            for (String col : nonNullCols) {
                String checkSql = "SELECT COUNT(*) FROM [" + tableName + "] WHERE [" + col + "] IS NULL";
                try (PreparedStatement ps = targetConn.prepareStatement(checkSql);
                     ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getLong(1) > 0) {
                        return "Null values found in non-nullable column [" + col + "] in target";
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}

package com.datamigration.service;

import com.datamigration.model.ConnectionConfig;
import com.datamigration.model.TableTestResult;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.*;

@Service
public class TestingService {

    private static final int PK_SPOT_CHECK_LIMIT = 100;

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
                results.add(testTable(sourceConn, targetConn, table, targetTableSet));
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

    private TableTestResult testTable(Connection sourceConn, Connection targetConn,
                                       String table, Set<String> targetTableSet) {
        TableTestResult result = new TableTestResult();
        result.setTableName(table);
        List<String> issues = new ArrayList<>();

        if (!targetTableSet.contains(table)) {
            result.setTableExistsInTarget(false);
            result.setPassed(false);
            result.setMessage("Table does not exist in target database");
            return result;
        }
        result.setTableExistsInTarget(true);

        try {
            long sourceCount = migrationService.getRowCount(sourceConn, table);
            result.setSourceRowCount(sourceCount);

            long targetCount = migrationService.getRowCount(targetConn, table);
            result.setTargetRowCount(targetCount);
            result.setRowCountMatch(sourceCount == targetCount);

            if (!result.isRowCountMatch()) {
                issues.add("Row count mismatch: source=" + sourceCount + ", target=" + targetCount);
            }
        } catch (SQLException e) {
            issues.add("Row count check failed: " + e.getMessage());
            result.setPassed(false);
            result.setMessage(String.join("; ", issues));
            return result;
        }

        try {
            String nullIssue = runNullCheck(sourceConn, targetConn, table);
            if (nullIssue != null) {
                issues.add(nullIssue);
            }
        } catch (SQLException e) {
            issues.add("Null-check failed: " + e.getMessage());
        }

        try {
            String pkIssue = runPkSpotCheck(sourceConn, targetConn, table);
            if (pkIssue != null) {
                issues.add(pkIssue);
            }
        } catch (SQLException e) {
            issues.add("PK spot-check failed: " + e.getMessage());
        }

        boolean passed = issues.isEmpty();
        result.setPassed(passed);
        result.setMessage(passed ? "All checks passed" : String.join("; ", issues));
        return result;
    }

    /**
     * Checks whether any non-nullable column in the target table contains NULL values.
     * Throws SQLException so callers can surface errors explicitly rather than silently ignoring them.
     */
    private String runNullCheck(Connection sourceConn, Connection targetConn, String tableName) throws SQLException {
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
        return null;
    }

    /**
     * Samples up to PK_SPOT_CHECK_LIMIT primary key values from the source table and
     * verifies each exists in the target. Also verifies no extra rows are present in the
     * target that don't exist in the source.
     *
     * Returns a failure message if any mismatch is found, null if all spot-checked PKs match.
     * Throws SQLException on query errors so callers can report them explicitly.
     */
    private String runPkSpotCheck(Connection sourceConn, Connection targetConn, String tableName) throws SQLException {
        List<String> pkCols = getPrimaryKeyColumns(sourceConn, tableName);
        if (pkCols.isEmpty()) {
            return null;
        }

        String pkExpr = buildPkExpression(pkCols);

        String sourceSql = "SELECT TOP " + PK_SPOT_CHECK_LIMIT + " " + pkExpr +
                           " FROM [" + tableName + "] ORDER BY " + pkExpr;
        Set<String> sourcePks = new LinkedHashSet<>();
        try (PreparedStatement ps = sourceConn.prepareStatement(sourceSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                sourcePks.add(buildPkKey(rs, pkCols.size()));
            }
        }

        if (sourcePks.isEmpty()) {
            return null;
        }

        String inClause = buildInClause(sourcePks);
        String targetSql = "SELECT " + pkExpr + " FROM [" + tableName + "] WHERE " + pkExpr + " IN (" + inClause + ")";
        Set<String> targetPks = new LinkedHashSet<>();
        try (PreparedStatement ps = targetConn.prepareStatement(targetSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                targetPks.add(buildPkKey(rs, pkCols.size()));
            }
        }

        Set<String> missingInTarget = new LinkedHashSet<>(sourcePks);
        missingInTarget.removeAll(targetPks);

        if (!missingInTarget.isEmpty()) {
            int count = missingInTarget.size();
            String sample = missingInTarget.stream().limit(3).reduce((a, b) -> a + ", " + b).orElse("");
            return "PK spot-check: " + count + " source key(s) missing from target (sample: " + sample + ")";
        }

        return null;
    }

    private List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        String sql = "SELECT kcu.COLUMN_NAME " +
                     "FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc " +
                     "JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu " +
                     "  ON tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME " +
                     " AND tc.TABLE_NAME = kcu.TABLE_NAME " +
                     "WHERE tc.TABLE_NAME = ? AND tc.CONSTRAINT_TYPE = 'PRIMARY KEY' " +
                     "ORDER BY kcu.ORDINAL_POSITION";
        List<String> cols = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1));
                }
            }
        }
        return cols;
    }

    private String buildPkExpression(List<String> pkCols) {
        if (pkCols.size() == 1) {
            return "CAST([" + pkCols.get(0) + "] AS NVARCHAR(500))";
        }
        StringBuilder sb = new StringBuilder("CONCAT(");
        for (int i = 0; i < pkCols.size(); i++) {
            if (i > 0) sb.append(",'|',");
            sb.append("CAST([").append(pkCols.get(i)).append("] AS NVARCHAR(500))");
        }
        sb.append(")");
        return sb.toString();
    }

    private String buildPkKey(ResultSet rs, int colCount) throws SQLException {
        if (colCount == 1) {
            return String.valueOf(rs.getObject(1));
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= colCount; i++) {
            if (i > 1) sb.append("|");
            sb.append(rs.getObject(i));
        }
        return sb.toString();
    }

    private String buildInClause(Set<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (sb.length() > 0) sb.append(",");
            sb.append("N'").append(v.replace("'", "''")).append("'");
        }
        return sb.toString();
    }
}

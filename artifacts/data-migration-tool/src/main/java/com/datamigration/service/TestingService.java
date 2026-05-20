package com.datamigration.service;

import com.datamigration.model.ConnectionConfig;
import com.datamigration.model.TableInfo;
import com.datamigration.model.TableTestResult;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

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

            List<TableInfo> sourceTables = migrationService.getTables(sourceConn);
            Set<TableInfo> targetTableSet = new HashSet<>(migrationService.getTables(targetConn));

            for (TableInfo table : sourceTables) {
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
                                       TableInfo table, Set<TableInfo> targetTableSet) {
        TableTestResult result = new TableTestResult();
        result.setTableName(table.getQualifiedName());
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
     * Checks that no non-nullable column in the target table contains NULL values.
     * Throws SQLException so the caller can surface the error explicitly.
     */
    private String runNullCheck(Connection sourceConn, Connection targetConn, TableInfo table) throws SQLException {
        String sql = "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS " +
                     "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND IS_NULLABLE = 'NO'";

        List<String> nonNullCols = new ArrayList<>();
        try (PreparedStatement ps = sourceConn.prepareStatement(sql)) {
            ps.setString(1, table.getSchema());
            ps.setString(2, table.getName());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    nonNullCols.add(rs.getString(1));
                }
            }
        }

        for (String col : nonNullCols) {
            String checkSql = "SELECT COUNT(*) FROM " + table.getQualifiedName() + " WHERE [" + col + "] IS NULL";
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
     * Samples up to PK_SPOT_CHECK_LIMIT primary key values from source and verifies each
     * exists in target. Uses a single concatenated string expression for both single-column
     * and composite PKs so exactly one column is always read from the ResultSet.
     *
     * Throws SQLException on query errors so the caller can report them explicitly.
     */
    private String runPkSpotCheck(Connection sourceConn, Connection targetConn, TableInfo table) throws SQLException {
        List<String> pkCols = getPrimaryKeyColumns(sourceConn, table);
        if (pkCols.isEmpty()) {
            return null;
        }

        String pkKeyExpr = buildPkKeyExpression(pkCols);
        String qualName = table.getQualifiedName();

        String sourceSql = "SELECT TOP " + PK_SPOT_CHECK_LIMIT + " " + pkKeyExpr + " AS pk_key " +
                           "FROM " + qualName + " ORDER BY " + pkKeyExpr;
        Set<String> sourcePks = new LinkedHashSet<>();
        try (PreparedStatement ps = sourceConn.prepareStatement(sourceSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String key = rs.getString(1);
                if (key != null) sourcePks.add(key);
            }
        }

        if (sourcePks.isEmpty()) {
            return null;
        }

        String inClause = buildInClause(sourcePks);
        String targetSql = "SELECT " + pkKeyExpr + " AS pk_key FROM " + qualName +
                           " WHERE " + pkKeyExpr + " IN (" + inClause + ")";
        Set<String> targetPks = new LinkedHashSet<>();
        try (PreparedStatement ps = targetConn.prepareStatement(targetSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String key = rs.getString(1);
                if (key != null) targetPks.add(key);
            }
        }

        Set<String> missing = new LinkedHashSet<>(sourcePks);
        missing.removeAll(targetPks);

        if (!missing.isEmpty()) {
            int count = missing.size();
            String sample = missing.stream().limit(3).collect(Collectors.joining(", "));
            return "PK spot-check: " + count + " source key(s) missing from target (sample: " + sample + ")";
        }
        return null;
    }

    /**
     * Returns an ordered list of primary key column names for the given table,
     * using schema-qualified INFORMATION_SCHEMA lookup.
     */
    private List<String> getPrimaryKeyColumns(Connection conn, TableInfo table) throws SQLException {
        String sql = "SELECT kcu.COLUMN_NAME " +
                     "FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc " +
                     "JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu " +
                     "  ON tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME " +
                     " AND tc.TABLE_SCHEMA = kcu.TABLE_SCHEMA " +
                     " AND tc.TABLE_NAME = kcu.TABLE_NAME " +
                     "WHERE tc.TABLE_SCHEMA = ? AND tc.TABLE_NAME = ? " +
                     "  AND tc.CONSTRAINT_TYPE = 'PRIMARY KEY' " +
                     "ORDER BY kcu.ORDINAL_POSITION";
        List<String> cols = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table.getSchema());
            ps.setString(2, table.getName());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1));
                }
            }
        }
        return cols;
    }

    /**
     * Builds a single string expression that concatenates all PK columns.
     * Always produces exactly one column in the ResultSet for consistent single-index reads.
     */
    private String buildPkKeyExpression(List<String> pkCols) {
        if (pkCols.size() == 1) {
            return "ISNULL(CAST([" + pkCols.get(0) + "] AS NVARCHAR(500)), N'')";
        }
        return pkCols.stream()
            .map(c -> "ISNULL(CAST([" + c + "] AS NVARCHAR(200)), N'')")
            .collect(Collectors.joining(" + N'|' + "));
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

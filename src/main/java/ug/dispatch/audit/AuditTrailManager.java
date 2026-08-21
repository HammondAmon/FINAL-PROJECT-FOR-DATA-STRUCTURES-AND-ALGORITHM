package ug.dispatch.audit;

import ug.dispatch.audit.AuditEvent.EventType;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;

/**
 * Core service for Module M3 (Audit and Undo Trail).
 *
 * Two {@link CustomStack} instances are maintained, both built from the
 * from-scratch stack — never a java.util collection:
 *
 *  - {@code undoStack}: the "live" LIFO of reversible actions. Popping this
 *    stack is what powers {@link #undoLastAction()}. Once an action has
 *    been undone it comes OFF this stack (you cannot undo it twice).
 *  - {@code fullAuditLog}: an append-only master trail. Every event ever
 *    logged — including the SYSTEM_ROLLBACK record created by an undo — is
 *    pushed here and never popped, so it always reflects the complete
 *    history for reporting/export, independent of what has since been
 *    undone.
 *
 * Persistence is offered two ways, both mapped onto the same conceptual
 * `audit_events` table: a simple delimited-file mode (no DB required, ideal
 * for local grading/demo) and a JDBC mode for a real relational database.
 */
public class AuditTrailManager {

    private final CustomStack<AuditEvent> undoStack;
    private final CustomStack<AuditEvent> fullAuditLog;
    private long nextEventId;

    public AuditTrailManager() {
        this.undoStack = new CustomStack<>();
        this.fullAuditLog = new CustomStack<>();
        this.nextEventId = 1L;
    }

    /**
     * Records a new auditable action and makes it eligible for undo.
     *
     * @param type          category of the action (see {@link EventType})
     * @param requestId     the dispatch/request identifier the action relates to
     * @param description   human-readable summary of what happened
     * @param previousState state before the action (used to restore on undo)
     * @param newState      state after the action
     * @return the created, immutable {@link AuditEvent}
     */
    public synchronized AuditEvent logEvent(EventType type, String requestId, String description,
                                             String previousState, String newState) {
        AuditEvent event = new AuditEvent(nextEventId++, type, requestId, description, previousState, newState);
        undoStack.push(event);
        fullAuditLog.push(event);
        return event;
    }

    /**
     * Pops the most recent reversible action off the undo stack and records
     * a corresponding SYSTEM_ROLLBACK entry in the master audit log
     * (previous/new state swapped, describing the restoration).
     *
     * @return the {@link AuditEvent} that was undone, or {@code null} if
     *         there was nothing left to undo (safe no-op rather than an
     *         exception, since "nothing to undo" is an expected condition,
     *         not a programming error)
     */
    public synchronized AuditEvent undoLastAction() {
        if (undoStack.isEmpty()) {
            System.out.println("[AuditTrailManager] Nothing to undo — undo stack is empty.");
            return null;
        }

        AuditEvent undone = undoStack.pop();

        AuditEvent rollbackRecord = new AuditEvent(
                nextEventId++,
                EventType.SYSTEM_ROLLBACK,
                undone.getRequestId(),
                "Rolled back action #" + undone.getEventId() + " (" + undone.getEventType() + "): " + undone.getDescription(),
                undone.getNewState(),
                undone.getPreviousState()
        );
        fullAuditLog.push(rollbackRecord);

        System.out.println("[AuditTrailManager] Undo successful -> restored state '"
                + undone.getPreviousState() + "' for request " + undone.getRequestId());
        return undone;
    }

    /**
     * Returns up to {@code count} of the most recently logged events
     * (newest first), drawn from the full append-only audit log.
     */
    public AuditEvent[] getRecentAuditLogs(int count) {
        if (count <= 0) {
            return new AuditEvent[0];
        }
        Object[] all = fullAuditLog.toArraySnapshot(); // oldest -> newest
        int n = Math.min(count, all.length);
        AuditEvent[] recent = new AuditEvent[n];
        for (int i = 0; i < n; i++) {
            // walk backwards from the newest entry
            recent[i] = (AuditEvent) all[all.length - 1 - i];
        }
        return recent;
    }

    public boolean isUndoStackEmpty() {
        return undoStack.isEmpty();
    }

    public int getUndoStackDepth() {
        return undoStack.size();
    }

    public int getTotalEventsLogged() {
        return fullAuditLog.size();
    }

    /**
     * Builds a full traceability report of both internal stacks — pointer
     * position, depth, capacity, and element listing — for submission and
     * defense verification.
     */
    public String exportTraceLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("=================== AUDIT TRAIL - EXECUTION TRACE ===================\n");

        sb.append("[UNDO STACK] size=").append(undoStack.size())
          .append(", topIndex=").append(undoStack.getTopIndex())
          .append(", capacity=").append(undoStack.getCapacity())
          .append(", pushes=").append(undoStack.getPushCount())
          .append(", pops=").append(undoStack.getPopCount())
          .append('\n');
        sb.append(undoStack.traceState());

        sb.append("-----------------------------------------------------------------------\n");

        sb.append("[FULL AUDIT LOG] size=").append(fullAuditLog.size())
          .append(", topIndex=").append(fullAuditLog.getTopIndex())
          .append(", capacity=").append(fullAuditLog.getCapacity())
          .append(", pushes=").append(fullAuditLog.getPushCount())
          .append(", pops=").append(fullAuditLog.getPopCount())
          .append('\n');
        sb.append(fullAuditLog.traceState());

        sb.append("=======================================================================\n");
        return sb.toString();
    }

    /** Convenience wrapper that prints {@link #exportTraceLog()} to stdout. */
    public void printTraceLog() {
        System.out.println(exportTraceLog());
    }

    // ------------------------------------------------------------------
    // Persistence — Option A: simple delimited file, mirrors the
    // `audit_events` table without requiring a live database connection.
    // ------------------------------------------------------------------

    /** Writes the full audit log (oldest -> newest) to a delimited file. */
    public void exportToFile(String filePath) throws IOException {
        Object[] all = fullAuditLog.toArraySnapshot();
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filePath))) {
            writer.write("eventId|timestamp|eventType|requestId|description|previousState|newState");
            writer.newLine();
            for (Object o : all) {
                AuditEvent e = (AuditEvent) o;
                writer.write(e.toAuditRow());
                writer.newLine();
            }
        }
    }

    /**
     * Loads events from a file produced by {@link #exportToFile(String)},
     * pushing each one onto both internal stacks and advancing the event-id
     * counter past the highest id seen, so newly logged events never collide.
     */
    public synchronized void importFromFile(String filePath) throws IOException {
        try (BufferedReader reader = new BufferedReader(new FileReader(filePath))) {
            String line = reader.readLine(); // discard header row
            long maxId = 0L;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                AuditEvent event = AuditEvent.fromAuditRow(line);
                fullAuditLog.push(event);
                undoStack.push(event);
                maxId = Math.max(maxId, event.getEventId());
            }
            nextEventId = maxId + 1;
        }
    }

    // ------------------------------------------------------------------
    // Persistence — Option B: JDBC mapping onto a real `audit_events` table.
    //
    // Reference DDL:
    //
    //   CREATE TABLE audit_events (
    //       event_id        BIGINT PRIMARY KEY,
    //       event_timestamp TIMESTAMP NOT NULL,
    //       event_type      VARCHAR(40) NOT NULL,
    //       request_id      VARCHAR(60),
    //       description     VARCHAR(500),
    //       previous_state  VARCHAR(200),
    //       new_state       VARCHAR(200)
    //   );
    // ------------------------------------------------------------------

    /** Persists a single event as one row of the `audit_events` table. */
    public void persistEventToDatabase(Connection connection, AuditEvent event) throws SQLException {
        String sql = "INSERT INTO audit_events "
                + "(event_id, event_timestamp, event_type, request_id, description, previous_state, new_state) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, event.getEventId());
            ps.setTimestamp(2, Timestamp.valueOf(event.getTimestamp()));
            ps.setString(3, event.getEventType().name());
            ps.setString(4, event.getRequestId());
            ps.setString(5, event.getDescription());
            ps.setString(6, event.getPreviousState());
            ps.setString(7, event.getNewState());
            ps.executeUpdate();
        }
    }

    /**
     * Loads every row of the `audit_events` table (ordered by event_id) into
     * both internal stacks, mirroring {@link #importFromFile(String)}.
     */
    public synchronized void loadAllFromDatabase(Connection connection) throws SQLException {
        String sql = "SELECT event_id, event_timestamp, event_type, request_id, description, "
                + "previous_state, new_state FROM audit_events ORDER BY event_id ASC";
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            long maxId = 0L;
            while (rs.next()) {
                long id = rs.getLong("event_id");
                EventType type = EventType.valueOf(rs.getString("event_type"));
                AuditEvent event = new AuditEvent(
                        id,
                        rs.getTimestamp("event_timestamp").toLocalDateTime(),
                        type,
                        rs.getString("request_id"),
                        rs.getString("description"),
                        rs.getString("previous_state"),
                        rs.getString("new_state")
                );
                fullAuditLog.push(event);
                undoStack.push(event);
                maxId = Math.max(maxId, id);
            }
            nextEventId = maxId + 1;
        }
    }
}

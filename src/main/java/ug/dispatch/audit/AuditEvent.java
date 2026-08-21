package ug.dispatch.audit;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Immutable model representing a single audit trail entry for Module M3.
 *
 * Each event captures enough information to both DISPLAY a human-readable
 * audit log entry and to RECONSTRUCT the state transition it represents,
 * which is what makes undo/rollback possible.
 *
 * This class intentionally holds no Java Collections Framework references —
 * it is a plain data object mapped 1:1 to a row of the `audit_events` table.
 */
public class AuditEvent {

    /**
     * The category of system action being audited. Extend this enum if the
     * wider dispatch system introduces new auditable actions.
     */
    public enum EventType {
        REQUEST_CREATED,
        REQUEST_CANCELLED,
        DRIVER_STATUS_UPDATED,
        DISPATCH_COMPLETED,
        SYSTEM_ROLLBACK
    }

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final long eventId;
    private final LocalDateTime timestamp;
    private final EventType eventType;
    private final String requestId;
    private final String description;
    private final String previousState;
    private final String newState;

    /**
     * Creates a new audit event stamped with the current system time.
     * Use this constructor for events being logged live by the system.
     */
    public AuditEvent(long eventId, EventType eventType, String requestId,
                       String description, String previousState, String newState) {
        this(eventId, LocalDateTime.now(), eventType, requestId, description, previousState, newState);
    }

    /**
     * Creates an audit event with an explicit timestamp. Used when
     * reconstructing events from persisted storage (file or database), where
     * the original timestamp must be preserved rather than reset to "now".
     */
    public AuditEvent(long eventId, LocalDateTime timestamp, EventType eventType, String requestId,
                       String description, String previousState, String newState) {
        if (eventType == null) {
            throw new IllegalArgumentException("eventType cannot be null.");
        }
        if (timestamp == null) {
            throw new IllegalArgumentException("timestamp cannot be null.");
        }
        this.eventId = eventId;
        this.timestamp = timestamp;
        this.eventType = eventType;
        // Defensive normalization of nullable fields so downstream formatting
        // (persistence rows, trace printing) never has to null-check.
        this.requestId = (requestId == null || requestId.isBlank()) ? "N/A" : requestId;
        this.description = (description == null) ? "" : description;
        this.previousState = (previousState == null || previousState.isBlank()) ? "N/A" : previousState;
        this.newState = (newState == null || newState.isBlank()) ? "N/A" : newState;
    }

    public long getEventId() {
        return eventId;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public EventType getEventType() {
        return eventType;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getDescription() {
        return description;
    }

    public String getPreviousState() {
        return previousState;
    }

    public String getNewState() {
        return newState;
    }

    /**
     * Serializes this event into a single pipe-delimited row matching the
     * column order of the `audit_events` persistence table:
     * event_id | event_timestamp | event_type | request_id | description | previous_state | new_state
     */
    public String toAuditRow() {
        return eventId + "|"
                + timestamp.format(TIMESTAMP_FORMAT) + "|"
                + eventType + "|"
                + escape(requestId) + "|"
                + escape(description) + "|"
                + escape(previousState) + "|"
                + escape(newState);
    }

    /**
     * Reconstructs an AuditEvent from a row produced by {@link #toAuditRow()}.
     */
    public static AuditEvent fromAuditRow(String row) {
        if (row == null) {
            throw new IllegalArgumentException("Cannot parse a null audit row.");
        }
        String[] parts = row.split("\\|", -1);
        if (parts.length != 7) {
            throw new IllegalArgumentException("Malformed audit row (expected 7 fields): " + row);
        }
        long id = Long.parseLong(parts[0].trim());
        LocalDateTime ts = LocalDateTime.parse(parts[1].trim(), TIMESTAMP_FORMAT);
        EventType type = EventType.valueOf(parts[2].trim());
        String requestId = unescape(parts[3]);
        String description = unescape(parts[4]);
        String previousState = unescape(parts[5]);
        String newState = unescape(parts[6]);
        return new AuditEvent(id, ts, type, requestId, description, previousState, newState);
    }

    // Pipe/newline characters are escaped so free-text fields never corrupt the row format.
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n");
    }

    private static String unescape(String value) {
        return value.replace("\\n", "\n").replace("\\p", "|").replace("\\\\", "\\");
    }

    @Override
    public String toString() {
        return String.format("[#%d | %s | %-22s | reqId=%s] %s (prev='%s' -> new='%s')",
                eventId, timestamp.format(TIMESTAMP_FORMAT), eventType, requestId,
                description, previousState, newState);
    }
}

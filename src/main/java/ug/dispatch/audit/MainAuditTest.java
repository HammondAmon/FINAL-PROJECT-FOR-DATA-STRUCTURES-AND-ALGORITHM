package ug.dispatch.audit;

import ug.dispatch.audit.AuditEvent.EventType;
import ug.dispatch.audit.CustomStack.StackUnderflowException;

import java.io.IOException;

/**
 * Standalone demonstration / defense script for Module M3.
 *
 * Run with:
 *   javac -d out src/main/java/ug/dispatch/audit/*.java
 *   java -cp out ug.dispatch.audit.MainAuditTest
 *
 * Walks through every requirement from the module spec: logging varied
 * audit events, undoing an action and verifying the restored state, boundary
 * / edge-case handling (null push, underflow, dynamic resize), the trace
 * log, and a round trip through file-based persistence.
 */
public final class MainAuditTest {

    private MainAuditTest() {
    }

    public static void main(String[] args) {
        AuditTrailManager auditTrail = new AuditTrailManager();

        section("1. LOGGING A SEQUENCE OF AUDIT EVENTS");
        AuditEvent created = auditTrail.logEvent(
                EventType.REQUEST_CREATED, "REQ-1001",
                "Student booked a taxi from Legon Hall to Business School",
                "N/A", "PENDING");
        System.out.println("Logged: " + created);

        AuditEvent statusUpdate = auditTrail.logEvent(
                EventType.DRIVER_STATUS_UPDATED, "DRV-42",
                "Driver marked as EN_ROUTE for REQ-1001",
                "AVAILABLE", "EN_ROUTE");
        System.out.println("Logged: " + statusUpdate);

        AuditEvent dispatched = auditTrail.logEvent(
                EventType.DISPATCH_COMPLETED, "REQ-1001",
                "Trip completed and closed out",
                "EN_ROUTE", "COMPLETED");
        System.out.println("Logged: " + dispatched);

        AuditEvent cancellation = auditTrail.logEvent(
                EventType.REQUEST_CANCELLED, "REQ-1002",
                "Student cancelled request before pickup",
                "PENDING", "CANCELLED");
        System.out.println("Logged: " + cancellation);

        System.out.println("\nUndo stack depth after logging: " + auditTrail.getUndoStackDepth());
        System.out.println("Total events in master audit log: " + auditTrail.getTotalEventsLogged());

        section("2. TRACE LOG AFTER INITIAL LOGGING (pointer / depth / stack state)");
        auditTrail.printTraceLog();

        section("3. UNDO OPERATION AND STATE-RESTORATION VERIFICATION");
        System.out.println("Attempting to undo the most recent action (REQ-1002 cancellation)...");
        AuditEvent undone = auditTrail.undoLastAction();
        if (undone != null) {
            boolean restored = undone.getPreviousState().equals("PENDING");
            System.out.println("Undone event was: " + undone);
            System.out.println("Verification -> state restored to '" + undone.getPreviousState()
                    + "' as expected: " + restored);
        }
        System.out.println("Undo stack depth after one undo: " + auditTrail.getUndoStackDepth()
                + " (should be one less than before)");
        System.out.println("Master audit log size after one undo: " + auditTrail.getTotalEventsLogged()
                + " (grows by one — the SYSTEM_ROLLBACK record — even though the undo stack shrank)");

        section("4. RECENT AUDIT LOGS (newest first, drawn from the full trail)");
        AuditEvent[] recent = auditTrail.getRecentAuditLogs(10);
        for (AuditEvent e : recent) {
            System.out.println("  " + e);
        }

        section("5. BOUNDARY / EDGE CASE HANDLING");

        System.out.println("5a. Null-input rejection on push:");
        try {
            auditTrail.logEvent(null, "REQ-9999", "This should fail validation", "X", "Y");
        } catch (IllegalArgumentException expected) {
            System.out.println("   Caught expected IllegalArgumentException: " + expected.getMessage());
        }

        System.out.println("\n5b. Dynamic resizing under repeated pushes:");
        CustomStack<String> resizeDemo = new CustomStack<>(2); // tiny starting capacity to force growth quickly
        System.out.println("   Initial capacity: " + resizeDemo.getCapacity());
        for (int i = 1; i <= 20; i++) {
            resizeDemo.push("item-" + i);
        }
        System.out.println("   Capacity after 20 pushes: " + resizeDemo.getCapacity()
                + " (grew automatically from 2 without any manual resizing)");
        System.out.println("   Size: " + resizeDemo.size() + ", topIndex: " + resizeDemo.getTopIndex());

        System.out.println("\n5c. Stack underflow handling (popping an empty stack):");
        CustomStack<String> tinyStack = new CustomStack<>();
        tinyStack.push("only-item");
        tinyStack.pop(); // stack is now empty
        try {
            tinyStack.pop();
        } catch (StackUnderflowException expected) {
            System.out.println("   Caught expected StackUnderflowException: " + expected.getMessage());
        }

        System.out.println("\n5d. Undoing past the bottom of the undo stack (safe no-op, not an exception):");
        while (!auditTrail.isUndoStackEmpty()) {
            auditTrail.undoLastAction();
        }
        AuditEvent extraUndo = auditTrail.undoLastAction(); // undo stack is now empty
        System.out.println("   Result of undo on empty stack: " + extraUndo + " (null, handled gracefully)");

        section("6. FINAL TRACE LOG (after all undos)");
        auditTrail.printTraceLog();

        section("7. PERSISTENCE ROUND TRIP (file-backed `audit_events` mapping)");
        String exportPath = "audit_trail_export.txt";
        try {
            auditTrail.exportToFile(exportPath);
            System.out.println("Exported " + auditTrail.getTotalEventsLogged() + " events to " + exportPath);

            AuditTrailManager reloaded = new AuditTrailManager();
            reloaded.importFromFile(exportPath);
            System.out.println("Reloaded into a fresh AuditTrailManager -> total events: "
                    + reloaded.getTotalEventsLogged());
            System.out.println("First reloaded event: " + reloaded.getRecentAuditLogs(reloaded.getTotalEventsLogged())[
                    reloaded.getTotalEventsLogged() - 1]);
        } catch (IOException e) {
            System.out.println("Persistence demo skipped due to I/O error: " + e.getMessage());
        }

        section("MODULE M3 DEMONSTRATION COMPLETE");
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("############################################################");
        System.out.println("# " + title);
        System.out.println("############################################################");
    }
}

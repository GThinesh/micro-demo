package com.microdemo.notifications.service;

import com.microdemo.notifications.domain.NotificationContent;
import com.microdemo.notifications.events.NotificationEvent;
import org.springframework.stereotype.Component;

/**
 * Maps domain events to member-facing notification content. Pure and
 * deterministic so the wording can be unit tested without infrastructure.
 */
@Component
public class NotificationRenderer {

    public NotificationContent render(NotificationEvent event) {
        if (event == null || event.eventType() == null) {
            return null;
        }
        return switch (event.eventType()) {
            case "fine.accrued" -> fineAccrued(event);
            case "fine.paid" -> finePaid(event);
            case "fine.delinquent" -> fineDelinquent(event);
            case "loan.borrowed" -> loanBorrowed(event);
            case "loan.returned" -> loanReturned(event);
            case "hold.ready" -> holdReady(event);
            case "hold.expired" -> holdExpired(event);
            default -> null;
        };
    }

    private NotificationContent fineAccrued(NotificationEvent event) {
        long amount = value(event.amount());
        long outstanding = value(event.outstanding());
        String days = event.days() == null
                ? ""
                : " after " + event.days() + " overdue day" + (event.days() == 1 ? "" : "s");
        String body = "Overdue fine of ₹" + amount + " accrued for loan " + shortId(event.loanId())
                + " (book " + shortId(event.bookId()) + ")" + days
                + ". Outstanding balance: ₹" + outstanding + ".";
        return new NotificationContent("Overdue fine accrued", body);
    }

    private NotificationContent finePaid(NotificationEvent event) {
        long amount = value(event.amount());
        long outstanding = value(event.outstanding());
        String body = "Payment of ₹" + amount + " received for fine " + shortId(event.fineId())
                + ". Outstanding balance: ₹" + outstanding + ".";
        return new NotificationContent("Payment received", body);
    }

    private NotificationContent fineDelinquent(NotificationEvent event) {
        long outstanding = value(event.outstanding());
        String body = "Your unpaid balance of ₹" + outstanding
                + " exceeds the delinquency threshold; your account is marked DELINQUENT and borrowing is "
                + "blocked until a librarian reactivates you.";
        return new NotificationContent("Account marked delinquent", body);
    }

    private NotificationContent loanBorrowed(NotificationEvent event) {
        String due = event.dueAt() == null || event.dueAt().isBlank() ? "soon" : event.dueAt();
        String body = "You borrowed book " + shortId(event.bookId()) + " (loan " + shortId(event.loanId())
                + "). Due " + due + ".";
        return new NotificationContent("Book borrowed", body);
    }

    private NotificationContent loanReturned(NotificationEvent event) {
        String returned = event.returnedAt() == null || event.returnedAt().isBlank()
                ? ""
                : " at " + event.returnedAt();
        String body = "You returned book " + shortId(event.bookId()) + " (loan " + shortId(event.loanId())
                + ")" + returned + ".";
        return new NotificationContent("Book returned", body);
    }

    private NotificationContent holdReady(NotificationEvent event) {
        String deadline = event.expiresAt() == null || event.expiresAt().isBlank()
                ? "soon"
                : event.expiresAt();
        String body = "A copy of book " + shortId(event.bookId()) + " is ready for pickup (hold "
                + shortId(event.holdId()) + "). Collect it by " + deadline + ".";
        return new NotificationContent("Hold ready for pickup", body);
    }

    private NotificationContent holdExpired(NotificationEvent event) {
        String body = "Your hold " + shortId(event.holdId()) + " for book " + shortId(event.bookId())
                + " expired without pickup and passed to the next member in the queue.";
        return new NotificationContent("Hold expired", body);
    }

    private static long value(Long number) {
        return number == null ? 0L : number;
    }

    private static String shortId(String id) {
        if (id == null || id.isBlank()) {
            return "unknown";
        }
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}

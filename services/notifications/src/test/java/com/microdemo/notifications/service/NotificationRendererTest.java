package com.microdemo.notifications.service;

import com.microdemo.notifications.domain.NotificationContent;
import com.microdemo.notifications.events.NotificationEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationRendererTest {

    private final NotificationRenderer renderer = new NotificationRenderer();

    private static NotificationEvent fineEvent(String eventType, Long amount, Long outstanding, Integer days) {
        return new NotificationEvent("evt-1", eventType, "2026-01-01T00:00:00Z", "fine-12345678",
                "loan-12345678", "member-12345678", "book-12345678", "copy-12345678",
                amount, outstanding, "INR", days, "UNPAID", null, null, null, null);
    }

    private static NotificationEvent loanEvent(String eventType, String dueAt, String returnedAt) {
        return new NotificationEvent("evt-2", eventType, "2026-01-01T00:00:00Z", null,
                "loan-12345678", "member-12345678", "book-12345678", "copy-12345678",
                null, null, null, null, null, dueAt, returnedAt, null, null);
    }

    private static NotificationEvent holdEvent(String eventType, String expiresAt) {
        return new NotificationEvent("evt-3", eventType, "2026-01-01T00:00:00Z", null,
                null, "member-12345678", "book-12345678", "copy-12345678",
                null, null, null, null, "READY", null, null, "hold-12345678", expiresAt);
    }

    @Test
    void rendersFineAccruedContentWithAmountOutstandingDaysAndReferences() {
        NotificationContent content = renderer.render(fineEvent("fine.accrued", 15L, 45L, 3));

        assertThat(content).isNotNull();
        assertThat(content.title()).isEqualTo("Overdue fine accrued");
        assertThat(content.body())
                .contains("₹15")
                .contains("loan-12")
                .contains("book-123")
                .contains("3 overdue days")
                .contains("Outstanding balance: ₹45");
    }

    @Test
    void rendersFineAccruedWithSingularDayAndDefaultValues() {
        NotificationContent single = renderer.render(fineEvent("fine.accrued", 5L, 5L, 1));
        assertThat(single.body()).contains("1 overdue day.");

        NotificationContent missing = renderer.render(fineEvent("fine.accrued", null, null, null));
        assertThat(missing.body()).contains("₹0").doesNotContain("overdue day");
    }

    @Test
    void rendersFinePaidAndDelinquentContent() {
        NotificationContent paid = renderer.render(fineEvent("fine.paid", 15L, 0L, 3));
        assertThat(paid.title()).isEqualTo("Payment received");
        assertThat(paid.body()).contains("Payment of ₹15").contains("fine-123").contains("Outstanding balance: ₹0");

        NotificationContent delinquent = renderer.render(fineEvent("fine.delinquent", 205L, 205L, 41));
        assertThat(delinquent.title()).isEqualTo("Account marked delinquent");
        assertThat(delinquent.body()).contains("₹205").contains("DELINQUENT");
    }

    @Test
    void rendersBorrowedAndReturnedContent() {
        NotificationContent borrowed = renderer.render(loanEvent("loan.borrowed", "2026-02-01T00:00:00Z", null));
        assertThat(borrowed.title()).isEqualTo("Book borrowed");
        assertThat(borrowed.body()).contains("book-123").contains("loan-12").contains("2026-02-01T00:00:00Z");

        NotificationContent borrowedNoDue = renderer.render(loanEvent("loan.borrowed", null, null));
        assertThat(borrowedNoDue.body()).contains("Due soon");

        NotificationContent returned = renderer.render(
                loanEvent("loan.returned", "2026-02-01T00:00:00Z", "2026-02-03T10:00:00Z"));
        assertThat(returned.title()).isEqualTo("Book returned");
        assertThat(returned.body()).contains("book-123").contains("2026-02-03T10:00:00Z");

        NotificationContent returnedNoTime = renderer.render(loanEvent("loan.returned", null, null));
        assertThat(returnedNoTime.body()).doesNotContain(" at ").endsWith(".");
    }

    @Test
    void rendersHoldReadyAndExpiredContent() {
        NotificationContent ready = renderer.render(
                holdEvent("hold.ready", "2026-02-04T10:00:00Z"));
        assertThat(ready.title()).isEqualTo("Hold ready for pickup");
        assertThat(ready.body())
                .contains("book-123")
                .contains("hold-123")
                .contains("2026-02-04T10:00:00Z");

        NotificationContent readyNoDeadline = renderer.render(holdEvent("hold.ready", null));
        assertThat(readyNoDeadline.body()).contains("Collect it by soon.");

        NotificationContent expired = renderer.render(holdEvent("hold.expired", null));
        assertThat(expired.title()).isEqualTo("Hold expired");
        assertThat(expired.body()).contains("hold-123").contains("book-123").contains("next member");
    }

    @Test
    void returnsNullForUnsupportedEventTypeOrMissingEvent() {
        assertThat(renderer.render(null)).isNull();
        assertThat(renderer.render(new NotificationEvent("evt", null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null))).isNull();
        assertThat(renderer.render(loanEvent("member.updated", null, null))).isNull();
    }

    @Test
    void handlesMissingIdentifiersGracefully() {
        NotificationContent content = renderer.render(new NotificationEvent("evt-3", "loan.returned",
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        assertThat(content.body()).contains("book unknown").contains("loan unknown");

        NotificationContent shortId = renderer.render(new NotificationEvent("evt-4", "loan.borrowed",
                null, null, "short", null, "short", null, null, null, null, null, null, "soon", null,
                null, null));
        assertThat(shortId.body()).contains("book short").contains("loan short");

        NotificationContent blankId = renderer.render(new NotificationEvent("evt-5", "loan.borrowed",
                null, null, "  ", null, "  ", null, null, null, null, null, null, "soon", null,
                null, null));
        assertThat(blankId.body()).contains("book unknown").contains("loan unknown");
    }
}

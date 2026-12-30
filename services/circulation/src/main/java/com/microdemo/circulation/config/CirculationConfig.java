package com.microdemo.circulation.config;

import com.microdemo.circulation.domain.BorrowPolicy;
import com.microdemo.circulation.domain.HoldPolicy;
import com.microdemo.circulation.domain.LoanPolicy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;

@Configuration
@EnableScheduling
public class CirculationConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    LoanPolicy loanPolicy(@Value("${circulation.loan-days:14}") int loanDays) {
        return new LoanPolicy(loanDays);
    }

    @Bean
    BorrowPolicy borrowPolicy(@Value("${circulation.max-active-loans:5}") int maxActiveLoans) {
        return new BorrowPolicy(maxActiveLoans);
    }

    @Bean
    HoldPolicy holdPolicy(@Value("${circulation.hold-pickup-days:3}") int pickupDays) {
        return new HoldPolicy(pickupDays);
    }

    @Bean
    JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean
    TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    @Bean
    OpenAPI circulationOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Circulation API")
                .version("v1")
                .description("Library circulation: 14-day loans, returns, and the persisted borrow saga "
                        + "state machine (STARTED -> MEMBER_VERIFIED -> COPIES_RESERVED -> LOAN_CREATED -> "
                        + "COMPLETED; FAILED/COMPENSATING/COMPENSATED on failure). Loan status is ACTIVE or RETURNED. "
                        + "Borrowing requires an ACTIVE member, fewer than 5 active loans and no unpaid fines; "
                        + "fines refusals release the reserved copy (COMPENSATING -> COMPENSATED). "
                        + "Holds form a FIFO waitlist per book (WAITING -> READY -> FULFILLED or EXPIRED) "
                        + "protected by a Redis distributed lock; READY holds reserve a copy for a 3-day pickup "
                        + "window, emit hold.ready/hold.expired and pass to the next hold on expiry. "
                        + "Every circulation event (loans, holds, fine payments) also appends to a SHA-256 "
                        + "hash-chained audit log; GET /audit lists records, GET /audit/verify recomputes the "
                        + "chain and reports any tampered record/position, and POST /audit/anchors writes the "
                        + "chain head anchor to MinIO."));
    }
}

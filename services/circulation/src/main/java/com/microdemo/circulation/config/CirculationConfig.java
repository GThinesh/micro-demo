package com.microdemo.circulation.config;

import com.microdemo.circulation.domain.BorrowPolicy;
import com.microdemo.circulation.domain.LoanPolicy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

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
    JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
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
                        + "fines refusals release the reserved copy (COMPENSATING -> COMPENSATED)."));
    }
}

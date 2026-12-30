package com.microdemo.notifications.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;

@Configuration
public class NotificationsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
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
    OpenAPI notificationsOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Notifications API")
                        .version("v1")
                        .description("""
                                Member notification inbox fed by fines.events (fine.accrued, fine.paid,
                                fine.delinquent) and circulation.events (loan.borrowed, loan.returned,
                                hold.ready, hold.expired). Each
                                domain event is consumed once (processed_event inbox dedup + unique
                                source_event_id), recorded in the member's inbox, and sent as an email through
                                Mailpit using the contact email resolved from Members over the mesh. Email
                                failures are recorded on the notification row; the inbox entry is never lost.
                                GET /me returns the signed-in member's inbox newest first, POST /me/read-all
                                marks all as read, and POST /{id}/read marks a single owned notification read."""))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }
}

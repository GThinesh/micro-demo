package com.microdemo.fines.config;

import com.microdemo.fines.domain.FinePolicy;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

import javax.sql.DataSource;
import java.time.Clock;

@Configuration
@EnableScheduling
public class FinesConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    FinePolicy finePolicy(@Value("${fines.daily-rate:5}") long dailyRate,
                          @Value("${fines.grace-days:0}") int graceDays,
                          @Value("${fines.delinquency-threshold:200}") long delinquencyThreshold) {
        return new FinePolicy(dailyRate, graceDays, delinquencyThreshold);
    }

    @Bean
    JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean
    OpenAPI finesOpenApi(@Value("${fines.daily-rate:5}") long dailyRate,
                         @Value("${fines.delinquency-threshold:200}") long delinquencyThreshold) {
        return new OpenAPI()
                .info(new Info()
                        .title("Fines API")
                        .version("v1")
                        .description("""
                                Library fines: overdue loans accrue ₹%d per overdue day per item (configurable),
                                payments record against the fine, and an unpaid balance strictly above ₹%d marks
                                the member DELINQUENT via Members. Fine status is UNPAID or PAID; currency is INR.
                                GET /me and GET /me/summary resolve the caller through Members and return their own
                                fines and outstanding total; GET / returns all fines for librarians/admins;
                                POST /{id}/pay pays the full outstanding balance;
                                POST /accrual/run?asOf=<ISO instant> is a librarian/admin demo/ops trigger that runs
                                accrual as of a chosen timestamp (the scheduler runs it continuously in production)."""
                                .formatted(dailyRate, delinquencyThreshold)))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }
}

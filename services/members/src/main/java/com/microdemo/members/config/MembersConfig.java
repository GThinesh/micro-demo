package com.microdemo.members.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

import javax.sql.DataSource;
import java.time.Clock;

@Configuration
@EnableScheduling
public class MembersConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean
    OpenAPI membersOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Members API")
                        .version("v1")
                        .description("""
                                Library member accounts with lifecycle statuses ACTIVE, SUSPENDED and DELINQUENT.
                                Email, phone and address are envelope-encrypted with a per-record AES-256-GCM data key
                                wrapped by the Vault Transit key; plaintext is never stored in PostgreSQL.
                                GET /me returns the signed-in member's own profile; all other endpoints require the
                                librarian or admin role. GET /internal/by-username/{username} and
                                POST /internal/{id}/delinquent are mesh-only, PII-free service-to-service endpoints
                                used by Fines; Kong blocks /api/members/internal."""))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }
}

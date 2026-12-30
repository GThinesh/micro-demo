package com.microdemo.bff;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Optional;

@Configuration
public class BffConfig {

    @Bean
    JwtDecoder jwtDecoder(@Value("${bff.jwk-set-uri}") String jwkSetUri,
                          @Value("${bff.issuer}") String issuer) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return decoder;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // JWT validation is enforced by BffAuth so public reads stay anonymous
        // while member-scoped reads/writes require a valid bearer token.
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll());
        return http.build();
    }

    @RestControllerAdvice
    static class ApiExceptionHandler {
        @ExceptionHandler(ApiException.class)
        ResponseEntity<ProblemDetail> handleApi(ApiException error) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(error.getStatus(), error.getMessage());
            detail.setTitle(error.getStatus().getReasonPhrase());
            return ResponseEntity.status(error.getStatus()).body(detail);
        }
    }
}

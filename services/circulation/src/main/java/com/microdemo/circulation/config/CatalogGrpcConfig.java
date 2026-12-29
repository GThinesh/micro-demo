package com.microdemo.circulation.config;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CatalogGrpcConfig {

    @Bean(destroyMethod = "shutdownNow")
    ManagedChannel catalogManagedChannel(@Value("${circulation.catalog.grpc-target}") String target) {
        return ManagedChannelBuilder.forTarget(target)
                .usePlaintext()
                .build();
    }
}

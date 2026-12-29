package com.microdemo.circulation.service;

import com.microdemo.catalog.grpc.CatalogInventoryGrpc;
import com.microdemo.catalog.grpc.ReleaseCopiesRequest;
import com.microdemo.catalog.grpc.ReleaseCopiesResponse;
import com.microdemo.catalog.grpc.ReserveCopiesRequest;
import com.microdemo.catalog.grpc.ReserveCopiesResponse;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * gRPC client of Catalog's CatalogInventory service. Calls travel over the
 * ambient mesh (ztunnel HBONE mTLS) with plaintext inside the pod network.
 * gRPC status errors propagate as {@link StatusRuntimeException} so the saga
 * orchestrator can map them to ProblemDetail responses and failure states.
 */
@Component
public class CatalogInventoryClient {

    private final ManagedChannel channel;
    private final long timeoutMs;

    public CatalogInventoryClient(ManagedChannel catalogManagedChannel,
                                  @Value("${circulation.catalog.grpc-timeout-ms:5000}") long timeoutMs) {
        this.channel = catalogManagedChannel;
        this.timeoutMs = timeoutMs;
    }

    public List<UUID> reserveCopies(UUID bookId, int count) {
        ReserveCopiesResponse response = CatalogInventoryGrpc.newBlockingStub(channel)
                .withDeadlineAfter(timeoutMs, TimeUnit.MILLISECONDS)
                .reserveCopies(ReserveCopiesRequest.newBuilder()
                        .setBookId(bookId.toString())
                        .setCount(count)
                        .build());
        try {
            return response.getCopyIdsList().stream().map(UUID::fromString).toList();
        } catch (IllegalArgumentException error) {
            throw new CatalogClientException("Catalog returned a malformed copy id", error);
        }
    }

    public int releaseCopies(UUID bookId, List<UUID> copyIds) {
        ReleaseCopiesResponse response = CatalogInventoryGrpc.newBlockingStub(channel)
                .withDeadlineAfter(timeoutMs, TimeUnit.MILLISECONDS)
                .releaseCopies(ReleaseCopiesRequest.newBuilder()
                        .setBookId(bookId.toString())
                        .addAllCopyIds(copyIds.stream().map(UUID::toString).toList())
                        .build());
        return response.getReleased();
    }

    public static class CatalogClientException extends RuntimeException {
        public CatalogClientException(String message) {
            super(message);
        }

        public CatalogClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

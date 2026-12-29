package com.microdemo.catalog.grpc;

import com.microdemo.catalog.service.BookNotFoundException;
import com.microdemo.catalog.service.InsufficientCopiesException;
import com.microdemo.catalog.service.InventoryService;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * gRPC surface of Catalog inventory. The generated contract lives in
 * contracts/proto/catalog.proto and is shared with Circulation's client.
 */
@Component
public class CatalogInventoryEndpoint extends CatalogInventoryGrpc.CatalogInventoryImplBase {

    private static final Logger log = LoggerFactory.getLogger(CatalogInventoryEndpoint.class);

    private final InventoryService inventory;

    public CatalogInventoryEndpoint(InventoryService inventory) {
        this.inventory = inventory;
    }

    @Override
    public void reserveCopies(ReserveCopiesRequest request,
                              StreamObserver<ReserveCopiesResponse> responseObserver) {
        try {
            UUID bookId = parseUuid(request.getBookId(), "book_id");
            if (request.getCount() <= 0) {
                throw Status.INVALID_ARGUMENT
                        .withDescription("count must be greater than 0")
                        .asRuntimeException();
            }
            List<UUID> copyIds = inventory.reserveCopies(bookId, request.getCount());
            responseObserver.onNext(ReserveCopiesResponse.newBuilder()
                    .addAllCopyIds(copyIds.stream().map(UUID::toString).toList())
                    .build());
            responseObserver.onCompleted();
        } catch (StatusRuntimeException error) {
            responseObserver.onError(error);
        } catch (BookNotFoundException error) {
            responseObserver.onError(Status.NOT_FOUND
                    .withDescription(error.getMessage())
                    .withCause(error)
                    .asRuntimeException());
        } catch (InsufficientCopiesException error) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                    .withDescription(error.getMessage())
                    .withCause(error)
                    .asRuntimeException());
        } catch (RuntimeException error) {
            log.error("ReserveCopies failed for book {}: {}", request.getBookId(), error.getMessage(), error);
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Unable to reserve copies")
                    .withCause(error)
                    .asRuntimeException());
        }
    }

    @Override
    public void releaseCopies(ReleaseCopiesRequest request,
                              StreamObserver<ReleaseCopiesResponse> responseObserver) {
        try {
            UUID bookId = parseUuid(request.getBookId(), "book_id");
            List<UUID> copyIds = new ArrayList<>(request.getCopyIdsCount());
            for (String rawCopyId : request.getCopyIdsList()) {
                copyIds.add(parseUuid(rawCopyId, "copy_ids"));
            }
            int released = inventory.releaseCopies(bookId, copyIds);
            responseObserver.onNext(ReleaseCopiesResponse.newBuilder()
                    .setReleased(released)
                    .build());
            responseObserver.onCompleted();
        } catch (StatusRuntimeException error) {
            responseObserver.onError(error);
        } catch (BookNotFoundException error) {
            responseObserver.onError(Status.NOT_FOUND
                    .withDescription(error.getMessage())
                    .withCause(error)
                    .asRuntimeException());
        } catch (RuntimeException error) {
            log.error("ReleaseCopies failed for book {}: {}", request.getBookId(), error.getMessage(), error);
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Unable to release copies")
                    .withCause(error)
                    .asRuntimeException());
        }
    }

    private static UUID parseUuid(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (RuntimeException error) {
            throw Status.INVALID_ARGUMENT
                    .withDescription("Invalid " + field + ": " + raw)
                    .asRuntimeException();
        }
    }
}

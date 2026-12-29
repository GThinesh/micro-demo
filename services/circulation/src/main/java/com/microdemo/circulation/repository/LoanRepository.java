package com.microdemo.circulation.repository;

import com.microdemo.circulation.domain.Loan;
import com.microdemo.circulation.domain.LoanStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface LoanRepository extends JpaRepository<Loan, UUID> {

    List<Loan> findByMemberUsernameOrderByBorrowedAtDesc(String memberUsername);

    List<Loan> findAllByOrderByBorrowedAtDesc();

    long countByMemberIdAndStatus(UUID memberId, LoanStatus status);
}

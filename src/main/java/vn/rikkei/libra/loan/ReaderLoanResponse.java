package vn.rikkei.libra.loan;

import java.time.LocalDate;

public record ReaderLoanResponse(
        Long id,
        Long bookId,
        String bookTitle,
        LocalDate borrowedAt,
        LocalDate dueDate,
        LocalDate returnedAt,
        Integer renewCount,
        LoanStatus status,
        long overdueDays,
        long lateFee) {
}

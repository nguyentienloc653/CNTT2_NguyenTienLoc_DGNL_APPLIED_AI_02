package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    public static final int RENEW_DAYS = 7;
    public static final int MAX_RENEW_COUNT = 2;
    public static final long DAILY_LATE_FEE = 5_000L;

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase());
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        LocalDate today = LocalDate.now();
        if (loan.getDueDate().isBefore(today)) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int currentRenewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (currentRenewCount >= MAX_RENEW_COUNT) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Đã đạt giới hạn gia hạn tối đa");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(currentRenewCount + 1);
        return LoanResponse.from(loan);
    }

    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> getReaderLoans(String email, String status) {
        LoanStatus filterStatus = parseStatusFilter(status);
        LocalDate today = LocalDate.now();
        return loanRepository.findByReaderEmailIgnoreCaseOrderByDueDateAscIdAsc(email.trim()).stream()
                .map(loan -> toReaderLoanResponse(loan, today))
                .filter(item -> filterStatus == null || item.status() == filterStatus)
                .toList();
    }

    private LoanStatus parseStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return LoanStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("status phải là RETURNED, OVERDUE hoặc ACTIVE");
        }
    }

    private ReaderLoanResponse toReaderLoanResponse(Loan loan, LocalDate today) {
        LoanStatus computedStatus;
        long overdueDays;
        if (loan.getReturnedAt() != null) {
            computedStatus = LoanStatus.RETURNED;
            overdueDays = loan.getReturnedAt().isAfter(loan.getDueDate())
                    ? ChronoUnit.DAYS.between(loan.getDueDate(), loan.getReturnedAt())
                    : 0L;
        } else if (loan.getDueDate().isBefore(today)) {
            computedStatus = LoanStatus.OVERDUE;
            overdueDays = ChronoUnit.DAYS.between(loan.getDueDate(), today);
        } else {
            computedStatus = LoanStatus.ACTIVE;
            overdueDays = 0L;
        }
        long lateFee = overdueDays * DAILY_LATE_FEE;
        return new ReaderLoanResponse(
                loan.getId(),
                loan.getBook().getId(),
                loan.getBook().getTitle(),
                loan.getBorrowedAt(),
                loan.getDueDate(),
                loan.getReturnedAt(),
                loan.getRenewCount(),
                computedStatus,
                overdueDays,
                lateFee);
    }
}

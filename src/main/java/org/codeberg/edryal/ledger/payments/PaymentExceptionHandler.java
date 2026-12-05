package org.codeberg.edryal.ledger.payments;

import org.codeberg.edryal.ledger.common.web.Problems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns payment exceptions into RFC 9457 Problem Details responses. */
@RestControllerAdvice
class PaymentExceptionHandler {

    @ExceptionHandler
    ProblemDetail unauthenticated(UnauthenticatedException e) {
        return Problems.of(HttpStatus.UNAUTHORIZED, "unauthenticated", "Unauthenticated", e);
    }

    @ExceptionHandler
    ProblemDetail paymentNotFound(PaymentNotFoundException e) {
        return Problems.of(HttpStatus.NOT_FOUND, "not-found", "Payment not found", e);
    }

    @ExceptionHandler
    ProblemDetail amountBelowFee(AmountBelowFeeException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "amount-below-fee", "Amount below fee", e);
    }

    @ExceptionHandler
    ProblemDetail currencyNotAccepted(CurrencyNotAcceptedException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "currency-mismatch", "Currency mismatch", e);
    }

    @ExceptionHandler
    ProblemDetail invalidStateTransition(InvalidStateTransitionException e) {
        return Problems.of(HttpStatus.CONFLICT, "invalid-state-transition", "Invalid state transition", e);
    }

    @ExceptionHandler
    ProblemDetail authorizationExpired(AuthorizationExpiredException e) {
        return Problems.of(HttpStatus.CONFLICT, "authorization-expired", "Authorization expired", e);
    }

    @ExceptionHandler
    ProblemDetail refundExceedsCaptured(RefundExceedsCapturedException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "refund-exceeds-captured", "Refund exceeds captured", e);
    }

    @ExceptionHandler
    ProblemDetail insufficientFunds(InsufficientFundsException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "insufficient-funds", "Insufficient funds", e);
    }

    // Thrown when @Version finds that another request changed the payment first. Hibernate's message names
    // internal classes, so the detail is replaced with one for clients.
    @ExceptionHandler
    ProblemDetail concurrentModification(ObjectOptimisticLockingFailureException e) {
        ProblemDetail problem = Problems
                .of(HttpStatus.CONFLICT, "concurrent-modification", "Concurrent modification", e);
        problem.setDetail("the payment was changed by another request at the same time, load it and try again");
        return problem;
    }
}

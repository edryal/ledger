package org.codeberg.edryal.ledger.merchants;

import org.codeberg.edryal.ledger.common.web.Problems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns merchant exceptions into RFC 9457 Problem Details responses. */
@RestControllerAdvice
class MerchantExceptionHandler {

    @ExceptionHandler
    ProblemDetail unauthenticated(UnauthenticatedException e) {
        return Problems.of(HttpStatus.UNAUTHORIZED, "unauthenticated", "Unauthenticated", e);
    }

    @ExceptionHandler
    ProblemDetail merchantNotFound(MerchantNotFoundException e) {
        return Problems.of(HttpStatus.NOT_FOUND, "not-found", "Merchant not found", e);
    }
}

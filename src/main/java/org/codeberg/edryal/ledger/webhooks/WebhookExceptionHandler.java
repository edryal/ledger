package org.codeberg.edryal.ledger.webhooks;

import org.codeberg.edryal.ledger.common.web.Problems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns webhook exceptions into RFC 9457 Problem Details responses. */
@RestControllerAdvice
class WebhookExceptionHandler {

    @ExceptionHandler
    ProblemDetail invalidUrl(InvalidWebhookUrlException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-webhook-url", "Invalid webhook URL", e);
    }

    @ExceptionHandler
    ProblemDetail deliveryNotFound(DeliveryNotFoundException e) {
        return Problems.of(HttpStatus.NOT_FOUND, "not-found", "Delivery not found", e);
    }

    @ExceptionHandler
    ProblemDetail deliveryNotDead(DeliveryNotDeadException e) {
        return Problems.of(HttpStatus.CONFLICT, "delivery-not-dead", "Delivery not dead", e);
    }

    @ExceptionHandler
    ProblemDetail noEndpoint(NoWebhookEndpointException e) {
        return Problems.of(HttpStatus.CONFLICT, "no-webhook-endpoint", "No webhook endpoint", e);
    }

    @ExceptionHandler
    ProblemDetail endpointNotFound(WebhookEndpointNotFoundException e) {
        return Problems.of(HttpStatus.NOT_FOUND, "not-found", "Webhook endpoint not found", e);
    }
}

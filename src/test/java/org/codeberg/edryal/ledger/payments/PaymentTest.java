package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.junit.jupiter.api.Test;

class PaymentTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void authorizedPaymentHasFeeNetAndExpiry() {
        Payment payment = authorized(2599, 61);

        assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(payment.net()).isEqualTo(eur(2538));
        assertThat(payment.expiresAt()).isEqualTo(Instant.parse("2026-12-08T10:00:00Z"));
    }

    @Test
    void amountMustBeMoreThanTheFee() {
        assertThatThrownBy(() -> authorized(61, 61)).isInstanceOf(AmountBelowFeeException.class);
        assertThatThrownBy(() -> authorized(50, 61)).isInstanceOf(AmountBelowFeeException.class);
    }

    @Test
    void captureMovesAuthorizedToCaptured() {
        Payment payment = authorized(2599, 61);

        payment.capture(NOW.plusSeconds(60));

        assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(payment.updatedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void voidMovesAuthorizedToVoided() {
        Payment payment = authorized(2599, 61);

        payment.voidAuthorization(NOW);

        assertThat(payment.status()).isEqualTo(PaymentStatus.VOIDED);
    }

    @Test
    void cannotCaptureAVoidedPayment() {
        Payment payment = authorized(2599, 61);
        payment.voidAuthorization(NOW);

        assertThatThrownBy(() -> payment.capture(NOW)).isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("VOIDED");
    }

    @Test
    void cannotCaptureADeclinedPayment() {
        Payment payment = declined(2599, 61);

        assertThatThrownBy(() -> payment.capture(NOW)).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void cannotRefundBeforeCapture() {
        Payment payment = authorized(2599, 61);

        assertThatThrownBy(() -> payment.refund(eur(100), NOW)).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void partialRefundsAddUpToAFullRefund() {
        Payment payment = captured(2599, 61);

        payment.refund(eur(1000), NOW);
        assertThat(payment.status()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.refundable()).isEqualTo(eur(1599));

        payment.refund(eur(1599), NOW);
        assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.refundable()).isEqualTo(eur(0));
    }

    @Test
    void cannotRefundMoreThanWasCaptured() {
        Payment payment = captured(2599, 61);
        payment.refund(eur(2000), NOW);

        assertThatThrownBy(() -> payment.refund(eur(600), NOW)).isInstanceOf(RefundExceedsCapturedException.class);
        assertThat(payment.refunded()).isEqualTo(eur(2000));
    }

    @Test
    void refundsAreNumberedInOrder() {
        Payment payment = captured(2599, 61);

        Refund first = payment.refund(eur(1000), NOW);
        Refund second = payment.refund(eur(500), NOW);

        assertThat(first.number()).isEqualTo(1);
        assertThat(second.number()).isEqualTo(2);
        assertThat(payment.refunds()).containsExactly(first, second);
    }

    @Test
    void refundMustBeInThePaymentsCurrency() {
        Payment payment = captured(2599, 61);

        assertThatThrownBy(() -> payment.refund(Money.of(1000, "USD"), NOW))
                .isInstanceOf(CurrencyNotAcceptedException.class);
        assertThat(payment.refunds()).isEmpty();
    }

    @Test
    void refundMustBePositive() {
        Payment payment = captured(2599, 61);

        assertThatThrownBy(() -> payment.refund(eur(0), NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void captureIsRefusedFromTheMomentTheAuthorizationExpires() {
        Payment payment = authorized(2599, 61);

        assertThatThrownBy(() -> payment.capture(payment.expiresAt())).isInstanceOf(AuthorizationExpiredException.class)
                .hasMessageContaining("2026-12-08T10:00:00Z");
        assertThatThrownBy(() -> payment.capture(payment.expiresAt().plusSeconds(3600)))
                .isInstanceOf(AuthorizationExpiredException.class);
        assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(payment.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void captureWorksUntilOneMicrosecondBeforeExpiry() {
        Payment payment = authorized(2599, 61);

        payment.capture(payment.expiresAt().minusNanos(1_000));

        assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURED);
    }

    @Test
    void voidStillWorksAfterExpiry() {
        Payment payment = authorized(2599, 61);

        payment.voidAuthorization(payment.expiresAt().plusSeconds(3600));

        assertThat(payment.status()).isEqualTo(PaymentStatus.VOIDED);
    }

    @Test
    void expiryChecksTheStatusBeforeTheTime() {
        Payment captured = captured(2599, 61);
        Payment declined = declined(2599, 61);
        Instant late = NOW.plus(Payment.AUTHORIZATION_LIFETIME).plusSeconds(60);

        assertThatThrownBy(() -> captured.expire(late)).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> declined.expire(late)).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void expiresOnlyAfterTheLifetime() {
        Payment payment = authorized(2599, 61);

        assertThatThrownBy(() -> payment.expire(NOW.plusSeconds(60))).isInstanceOf(IllegalStateException.class);

        payment.expire(payment.expiresAt());
        assertThat(payment.status()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(payment.updatedAt()).isEqualTo(payment.expiresAt());
    }

    private static Payment authorized(long amount, long fee) {
        return Payment.authorized(
                PaymentId.newId(),
                MerchantId.newId(),
                AccountId.newId(),
                eur(amount),
                eur(fee),
                "coffee",
                NOW);
    }

    private static Payment declined(long amount, long fee) {
        return Payment.declined(
                PaymentId.newId(),
                MerchantId.newId(),
                AccountId.newId(),
                eur(amount),
                eur(fee),
                "coffee",
                NOW);
    }

    private static Payment captured(long amount, long fee) {
        Payment payment = authorized(amount, fee);
        payment.capture(NOW);
        return payment;
    }

    private static Money eur(long cents) {
        return Money.of(cents, "EUR");
    }
}

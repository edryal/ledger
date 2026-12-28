# Rules

## Money

- A `long` count of minor units plus an ISO 4217 currency. Never `double`.
- Decimals come from the currency: EUR has 2, JPY 0.
- Supported currencies are the ones with system accounts: EUR, USD, RON.
  Others get `422 unsupported-currency`.
- Different currencies are never added or compared. No conversion.
- Overflow throws.
- Only fees are rounded: `HALF_EVEN`, with `BigDecimal`.

## Ledger

1. An entry has at least two postings.
2. Posting amounts are positive. The direction says which way money moves.
3. Per currency, debits equal credits.
4. A posting's currency is its account's currency, else `422 currency-mismatch`.
5. Entries and postings are never changed or deleted. Mistakes get a reversal
   entry.
6. Each entry has a unique reference, e.g. `transfer:<id>`, so an event can't
   be booked twice.
7. Customer and merchant accounts never go below zero. Such an entry is refused
   whole.

8. System accounts are only posted to by the operations that own them
   (deposit, capture, ...). An account given in a request must be a customer or
   merchant account, else `422 account-not-allowed`.

The database enforces 2, 4, 5, 6 and 7 again with constraints and triggers.

## Transfers

| Kind | Entry |
|---|---|
| deposit | Dr platform cash, Cr account |
| withdrawal | Dr account, Cr platform cash |
| transfer | Dr source, Cr destination (must differ) |

A refused transfer saves nothing.

## Idempotency

- Required on deposits, withdrawals, transfers and every payment `POST`. 1 to
  255 characters.
- Same key, same request: the stored response, with `Idempotent-Replayed: true`.
- Same key, different request or endpoint: `422 idempotency-key-reused`.
- Only successful responses are stored. A `DECLINED` payment counts as
  successful.
- Payment keys are per merchant. The other endpoints share one key space until
  they get authentication.
- Keys are deleted after 24 hours.

## Payments

```mermaid
stateDiagram-v2
    [*] --> AUTHORIZED: funds available
    [*] --> DECLINED: insufficient funds
    AUTHORIZED --> CAPTURED: capture
    AUTHORIZED --> VOIDED: void
    AUTHORIZED --> EXPIRED: 7 days without capture
    CAPTURED --> PARTIALLY_REFUNDED: refund < remaining
    CAPTURED --> REFUNDED: refund = remaining
    PARTIALLY_REFUNDED --> PARTIALLY_REFUNDED: refund < remaining
    PARTIALLY_REFUNDED --> REFUNDED: refund = remaining
```

Any other step is `409 invalid-state-transition`.

| Step | Entry | Reference |
|---|---|---|
| authorize | Dr customer, Cr holds | `payment:<id>:authorize` |
| capture | Dr holds amount, Cr merchant net, Cr fees fee | `payment:<id>:capture` |
| void | Dr holds, Cr customer | `payment:<id>:void` |
| expire | Dr holds, Cr customer | `payment:<id>:expire` |
| refund | Dr merchant, Cr customer | `payment:<id>:refund:<n>` |

- Only customer wallets can be charged. A system account or a merchant balance
  is `422 account-not-allowed`.
- A merchant takes payments in its own currency only, else
  `422 currency-mismatch`.
- Fee = amount x basis points, rounded `HALF_EVEN`, + fixed. It's **stored at
  authorization**, so schedule changes never touch existing payments.
- The amount must be above the fee, else `422 amount-below-fee`.
- A customer who can't pay gets a saved `DECLINED` payment and nothing is
  posted.
- A zero fee gets no posting. Only full captures.
- From `expires_at` capture is `409 authorization-expired`, even before the job
  runs. Void still works.
- Refunds can be partial. Their total never exceeds the amount
  (`422 refund-exceeds-captured`).
- Refunds don't return the fee, so a full refund needs the whole amount in the
  merchant's balance, else `422 insufficient-funds`.
- Two changes to one payment at once: one wins, the other gets `409`. Money
  moves once.
- Each holds account always equals the open authorizations in its currency.

## Payment events

- Every successful change publishes exactly one event: `PaymentEvent.Authorized`,
  `Declined`, `Captured`, `Voided`, `Expired` or `Refunded`.
- Published in the change's transaction. A failed request publishes nothing.
- A replayed request publishes nothing.
- `occurredAt` is the instant the payment or refund stores.

## Webhooks

- A merchant has at most one endpoint. Events from before it was set aren't
  sent.
- One webhook per event, keyed like ledger references:
  `payment:<id>:captured`, `payment:<id>:refunded:<refund id>`. An event
  handled twice still gives one webhook.
- The body is fixed when the webhook is created. Every attempt sends the same
  bytes, with a fresh `t` in the signature.
- `2xx` is `DELIVERED`. Anything else is retried with backoff. The 10th failure
  is `DEAD`. A retry by hand starts 10 new attempts, sent to the current
  endpoint. Without an endpoint it's refused.
- Removing the endpoint cancels pending webhooks.
- URLs are `https` on public addresses only, checked when set and before every
  attempt. Redirects are not followed. An attempt has 10 seconds in total.
- `ledger.webhooks.allow-private-urls=true` allows `http` and private
  addresses, for tests and the demo.

## Time and IDs

- Timestamps are UTC (`Instant`, `timestamptz`, ISO 8601 with `Z`), to the
  microsecond.
- IDs are random UUIDs made in Java, typed (`AccountId`, `PaymentId`, ...).
  Lists sort by timestamp, IDs only break ties.

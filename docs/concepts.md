# Concepts

## Terms

| Term | Meaning |
|---|---|
| Account | Holds money in one currency, e.g. a customer's EUR wallet. |
| Journal entry | One business event with two or more postings. Never changed. |
| Posting | One line of an entry: account, `DEBIT` or `CREDIT`, positive amount. |
| Balance | The sum of an account's postings, stored for fast reads. |
| Hold | Money reserved by a payment: gone from the customer, not yet the merchant's. |
| Idempotency key | Sent with each request that moves money, so a retry doesn't run twice. |

## Debits and credits

Debit and credit are the left and right side of an account, not "add" and
"remove". What they do depends on the account's **normal side**:

| Category | Increased by | Example |
|---|---|---|
| Asset | Debit | money the platform holds at its bank |
| Liability | Credit | money the platform owes a customer or merchant |
| Revenue | Credit | fees the platform earned |

These are the **platform's** books, so a customer wallet is a liability: the
platform owes that money. Every entry debits and credits the same amount, so
**Assets = Liabilities + Revenue** always holds.

## Chart of accounts

| Account | Code | Category |
|---|---|---|
| Customer wallet | | Liability |
| Merchant balance | | Liability |
| Platform cash | `platform.cash.<CCY>` | Asset |
| Authorization holds | `platform.holds.<CCY>` | Liability |
| Fee revenue | `platform.fees.<CCY>` | Revenue |

Platform accounts exist once per currency (EUR, USD, RON), created by a
migration.

## Example: deposit and transfer

Catalin deposits 100.00 EUR, then sends Bob 25.00 EUR.

| Entry | Account | Dr | Cr |
|---|---|---:|---:|
| deposit | Platform cash | 100.00 | |
| | Catalin | | 100.00 |
| transfer | Catalin | 25.00 | |
| | Bob | | 25.00 |

Assets 100.00 = liabilities 75.00 + 25.00.

Two 60.00 transfers from Catalin at the same moment: one waits for the other's
lock, then sees 15.00 left and gets `422 insufficient-funds`.

## Example: a card payment

Catalin pays Coffee Shop 25.99 EUR. Its fee is 1.4% + 0.25 EUR:

```
2599 x 0.014 = 36.386 -> HALF_EVEN -> 36
36 + 25 = 61 cents
```

| Step | Account | Dr | Cr |
|---|---|---:|---:|
| authorize | Catalin | 25.99 | |
| | Holds | | 25.99 |
| capture | Holds | 25.99 | |
| | Coffee Shop | | 25.38 |
| | Fees | | 0.61 |
| refund 10.00 | Coffee Shop | 10.00 | |
| | Catalin | | 10.00 |

After both examples:

| Account | Category | Balance |
|---|---|---:|
| Platform cash | Asset | 100.00 |
| Catalin | Liability | 59.01 |
| Bob | Liability | 25.00 |
| Coffee Shop | Liability | 15.38 |
| Holds | Liability | 0.00 |
| Fees | Revenue | 0.61 |

Assets 100.00 = liabilities 99.39 + revenue 0.61. Holds is zero because no
authorization is open.

States and all payment steps: [rules.md](rules.md#payments).

## Why HALF_EVEN

| Amount | 1.4% | `HALF_EVEN` | `HALF_UP` |
|---:|---:|---:|---:|
| 1250 | 17.5 | 18 | 18 |
| 1750 | 24.5 | **24** | 25 |

Exact halves go to the even number, so rounding doesn't always favour the
platform.

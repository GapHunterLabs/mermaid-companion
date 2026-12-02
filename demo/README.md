# Order docs

How an order moves from payment to shipping. The full flow is in
`order-flow.mmd`; this is the short version for the team page.

```mermaid
flowchart LR
    A[Order] --> B{Paid?}
    B -->|Yes| C[Ship]
    B -->|No| D[Send a reminder]
    D --> B
```

Questions: ask in the team channel.

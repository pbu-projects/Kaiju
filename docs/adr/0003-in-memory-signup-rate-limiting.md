# 0003 - In-Memory Signup Rate Limiting

- **Status:** Accepted

## Context

Public guest booking (`POST /shifts/{id}/signups`), link resend (`POST /shifts/{id}/signups/resend-link`), and guest management (`GET /signups/manage`, `HEAD /signups/manage`, `POST /signups/manage`, and `POST /signups/manage/cancel`) are open without a user login. We need per-IP rate limiting to slow down automated spam and token guessing while keeping hosting simple and cheap for a single Kaiju server.

## Decision

1. **Store counters in memory:** `SignupRateLimitFilter` uses a [ConcurrentHashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html) of fixed-window counters keyed by bucket (`BOOKING`, `MANAGE`, or `RESEND`) and client IP, measured with `System::nanoTime` so wall-clock jumps do not skew windows.
2. **Cap tracked keys:** The filter limits the map to `10,000` keys (`MAX_TRACKED_KEYS = 10_000`). When the map reaches the cap, it removes expired windows first, then evicts a batch of the oldest non-throttled keys so active throttled IPs stay blocked.
3. **Opt in to proxy IP headers:** By default (`kaiju.signup.rate-limit.trust-forwarded-headers = false`), the filter reads the direct network socket address. When Kaiju runs behind trusted reverse proxies, operators can enable `trust-forwarded-headers = true` and set `trusted-proxy-count` (`>= 1`) to read the client IP from the rightmost trusted hops of [X-Forwarded-For](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/X-Forwarded-For).

## Why

- **Zero extra infrastructure:** Nonprofits can run one Kaiju instance without paying for or managing a separate cache database.
- **Fast request checks:** Reading an in-memory map adds almost no delay to volunteer signups.
- **Known limits and next steps:**
  - **Single-replica limit:** Counters are local to one process. Running two or more Kaiju replicas gives each replica its own map, which splits traffic and lets callers exceed the intended limit. Before scaling past one Kaiju replica, move the counters to a shared store such as [Redis](https://redis.io/) or [PostgreSQL](https://www.postgresql.org/).
  - **Window boundary bursts:** Because windows are fixed in length, a caller sending requests right at the end of one window and the start of the next can briefly reach up to twice the per-window limit.
  - **Reset on restart:** Restarting Kaiju clears all in-memory counters.

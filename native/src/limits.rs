use std::time::{Duration, Instant};

#[derive(Debug)]
pub(crate) struct TokenBucket {
    burst: f64,
    per_second: f64,
    tokens: f64,
    updated: Instant,
}

impl TokenBucket {
    pub(crate) fn new(burst: u32, per_second: u32) -> Self {
        Self {
            burst: burst.into(),
            per_second: per_second.into(),
            tokens: burst.into(),
            updated: Instant::now(),
        }
    }

    pub(crate) fn take(&mut self, now: Instant) -> bool {
        self.tokens = (self.tokens
            + now.saturating_duration_since(self.updated).as_secs_f64() * self.per_second)
            .min(self.burst);
        self.updated = now;
        if self.tokens < 1.0 {
            return false;
        }
        self.tokens -= 1.0;
        true
    }
}

#[derive(Debug)]
pub(crate) struct RetryBackoff {
    failures: u32,
    retry_at: Instant,
}

impl RetryBackoff {
    pub(crate) fn new() -> Self {
        Self {
            failures: 0,
            retry_at: Instant::now(),
        }
    }

    pub(crate) fn ready(&self, now: Instant) -> bool {
        now >= self.retry_at
    }

    pub(crate) fn failed(&mut self, now: Instant, untrusted: bool) -> Duration {
        self.failures = (self.failures + 1).min(6);
        let delay = Duration::from_secs(if untrusted {
            30
        } else {
            (1 << (self.failures - 1)).min(30)
        });
        self.retry_at = now + delay;
        delay
    }

    pub(crate) fn succeeded(&mut self, now: Instant) {
        self.failures = 0;
        self.retry_at = now;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn burst_is_bounded_and_refills_without_extending_a_penalty() {
        let mut bucket = TokenBucket::new(4, 2);
        let now = Instant::now();
        for _ in 0..4 {
            assert!(bucket.take(now));
        }
        for _ in 0..1000 {
            assert!(!bucket.take(now + Duration::from_millis(250)));
        }
        assert!(bucket.take(now + Duration::from_millis(500)));
        assert!(!bucket.take(now + Duration::from_millis(500)));
        assert!(bucket.take(now + Duration::from_secs(100)));
        for _ in 0..3 {
            assert!(bucket.take(now + Duration::from_secs(100)));
        }
        assert!(!bucket.take(now + Duration::from_secs(100)));
    }

    #[test]
    fn retries_back_off_and_success_restores_fast_recovery() {
        let mut retry = RetryBackoff::new();
        let mut now = Instant::now();
        for seconds in [1, 2, 4, 8, 16, 30, 30] {
            let delay = retry.failed(now, false);
            assert_eq!(delay.as_secs(), seconds);
            assert!(!retry.ready(now));
            now += delay;
            assert!(retry.ready(now));
        }
        retry.succeeded(now);
        assert!(retry.ready(now));
        assert_eq!(retry.failed(now, false).as_secs(), 1);
        assert_eq!(retry.failed(now, true).as_secs(), 30);
    }
}

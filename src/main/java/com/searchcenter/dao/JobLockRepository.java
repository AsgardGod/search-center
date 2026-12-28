package com.searchcenter.dao;

import java.time.Duration;
import java.time.Instant;

public interface JobLockRepository {
    boolean tryAcquire(String lockName, String owner, Instant now, Duration leaseTtl);

    boolean renew(String lockName, String owner, Instant now, Duration leaseTtl);

    void release(String lockName, String owner);
}

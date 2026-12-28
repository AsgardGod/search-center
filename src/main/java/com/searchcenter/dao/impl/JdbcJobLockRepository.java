package com.searchcenter.dao.impl;

import com.searchcenter.dao.JobLockRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcJobLockRepository implements JobLockRepository {
    private final JdbcClient jdbc;

    public JdbcJobLockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean tryAcquire(String lockName, String owner, Instant now, Duration leaseTtl) {
        Timestamp nowTs = Timestamp.from(now);
        Timestamp untilTs = Timestamp.from(now.plus(leaseTtl));
        int inserted = jdbc.sql("""
                INSERT IGNORE INTO job_lock (lock_name, owner, locked_until, updated_at)
                VALUES (:name, :owner, :until, :now)
                """)
            .param("name", lockName)
            .param("owner", owner)
            .param("until", untilTs)
            .param("now", nowTs)
            .update();
        if (inserted == 1) {
            return true;
        }
        int updated = jdbc.sql("""
                UPDATE job_lock
                SET owner = :owner, locked_until = :until, updated_at = :now
                WHERE lock_name = :name AND (locked_until <= :now OR owner = :owner)
                """)
            .param("owner", owner)
            .param("until", untilTs)
            .param("now", nowTs)
            .param("name", lockName)
            .update();
        return updated == 1;
    }

    @Override
    public boolean renew(String lockName, String owner, Instant now, Duration leaseTtl) {
        return jdbc.sql("""
                UPDATE job_lock
                SET locked_until = :until, updated_at = :now
                WHERE lock_name = :name AND owner = :owner AND locked_until > :now
                """)
            .param("until", Timestamp.from(now.plus(leaseTtl)))
            .param("now", Timestamp.from(now))
            .param("name", lockName)
            .param("owner", owner)
            .update() == 1;
    }

    @Override
    public void release(String lockName, String owner) {
        jdbc.sql("DELETE FROM job_lock WHERE lock_name = :name AND owner = :owner")
            .param("name", lockName)
            .param("owner", owner)
            .update();
    }
}

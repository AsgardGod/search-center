package com.searchcenter.dao;

import com.searchcenter.entity.ReindexJob;
import java.util.Optional;

public interface ReindexJobRepository {
    void save(ReindexJob job);

    Optional<ReindexJob> findById(String id);

    Optional<ReindexJob> findActive();
}

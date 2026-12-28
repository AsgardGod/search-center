package com.searchcenter.dao.es;

import com.searchcenter.dao.SearchIndexRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class SearchIndexInitializer implements ApplicationRunner {
    private final SearchIndexRepository searchIndex;

    public SearchIndexInitializer(SearchIndexRepository searchIndex) {
        this.searchIndex = searchIndex;
    }

    @Override
    public void run(ApplicationArguments args) {
        searchIndex.ensureIndexReady();
    }
}

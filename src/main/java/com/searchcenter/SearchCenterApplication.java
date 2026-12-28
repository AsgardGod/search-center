package com.searchcenter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@Slf4j
@SpringBootApplication
@ConfigurationPropertiesScan
public class SearchCenterApplication {
    public static void main(String[] args) {
        SpringApplication.run(SearchCenterApplication.class, args);
        log.info("Search Center Application started successfully");
    }
}

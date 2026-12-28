package com.searchcenter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SearchCenterApplication {
    public static void main(String[] args) {
        SpringApplication.run(SearchCenterApplication.class, args);
    }
}

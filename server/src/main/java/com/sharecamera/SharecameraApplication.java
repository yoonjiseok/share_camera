package com.sharecamera;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SharecameraApplication {

    public static void main(String[] args) {
        SpringApplication.run(SharecameraApplication.class, args);
    }
}

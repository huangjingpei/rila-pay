package com.graddu.rilapay;

import com.graddu.rilapay.config.RilapayProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties(RilapayProperties.class)
@EnableScheduling
public class RilapayApplication {

    public static void main(String[] args) {
        SpringApplication.run(RilapayApplication.class, args);
    }
}

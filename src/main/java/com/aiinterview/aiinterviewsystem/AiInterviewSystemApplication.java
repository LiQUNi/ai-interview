package com.aiinterview.aiinterviewsystem;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.aiinterview.aiinterviewsystem.mapper")
@EnableScheduling
public class AiInterviewSystemApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiInterviewSystemApplication.class, args);
    }

}

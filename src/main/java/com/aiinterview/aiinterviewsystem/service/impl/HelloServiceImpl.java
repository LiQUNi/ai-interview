package com.aiinterview.aiinterviewsystem.service.impl;

import org.springframework.stereotype.Service;

import com.aiinterview.aiinterviewsystem.service.HelloService;

@Service
public class HelloServiceImpl implements HelloService {

    @Override
    public String sayHello() {
        return "Hello AI Interview System From Service";
    }

}

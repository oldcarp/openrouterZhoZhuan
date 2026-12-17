package com.openrouter.relay.api.controller;

import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/v1/switches")
@RequiredArgsConstructor
public class SwitchController {

    private final SwitchRecorder switchRecorder;

    @GetMapping
    public List<com.openrouter.relay.scheduler.fallback.SwitchRecord> list() {
        return switchRecorder.records();
    }
}

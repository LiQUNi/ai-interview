package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.service.WeakPointService;
import com.aiinterview.aiinterviewsystem.vo.WeakPointVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 薄弱点接口：
 * - GET /weak-points        当前用户薄弱点列表（可选 status 过滤）
 * - GET /weak-points/{id}   薄弱点详情（仅限本人）
 */
@RestController
public class WeakPointController {

    private final WeakPointService weakPointService;

    public WeakPointController(WeakPointService weakPointService) {
        this.weakPointService = weakPointService;
    }

    @GetMapping("/weak-points")
    public Result<List<WeakPointVO>> listWeakPoints(@RequestParam(required = false) String status) {
        return Result.success(weakPointService.listWeakPoints(status));
    }

    @GetMapping("/weak-points/{id}")
    public Result<WeakPointVO> getWeakPoint(@PathVariable Long id) {
        return Result.success(weakPointService.getWeakPoint(id));
    }

}

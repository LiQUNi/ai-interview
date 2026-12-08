package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.vo.WeakPointVO;

import java.util.List;

public interface WeakPointService {

    /**
     * 查询当前用户的薄弱点列表；status 可选过滤（ACTIVE / IMPROVING / CLOSED）。
     */
    List<WeakPointVO> listWeakPoints(String status);

    /**
     * 查询薄弱点详情（仅限当前用户，他人数据视为不存在）。
     */
    WeakPointVO getWeakPoint(Long id);

}

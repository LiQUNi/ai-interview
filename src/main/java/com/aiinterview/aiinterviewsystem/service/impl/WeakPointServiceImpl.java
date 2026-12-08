package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.WeakPointService;
import com.aiinterview.aiinterviewsystem.vo.WeakPointVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service
public class WeakPointServiceImpl implements WeakPointService {

    private static final Set<String> VALID_STATUSES = Set.of(
            WeakPoint.STATUS_ACTIVE, WeakPoint.STATUS_IMPROVING, WeakPoint.STATUS_CLOSED);

    private final WeakPointMapper weakPointMapper;

    private final CurrentUserProvider currentUserProvider;

    public WeakPointServiceImpl(WeakPointMapper weakPointMapper, CurrentUserProvider currentUserProvider) {
        this.weakPointMapper = weakPointMapper;
        this.currentUserProvider = currentUserProvider;
    }

    @Override
    public List<WeakPointVO> listWeakPoints(String status) {
        if (status != null && !status.isBlank() && !VALID_STATUSES.contains(status)) {
            throw new IllegalArgumentException("薄弱点状态不合法：" + status);
        }
        return weakPointMapper.selectList(
                        new LambdaQueryWrapper<WeakPoint>()
                                .eq(WeakPoint::getUserId, currentUserProvider.getCurrentUserId())
                                .eq(status != null && !status.isBlank(), WeakPoint::getStatus, status)
                                .orderByDesc(WeakPoint::getId))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public WeakPointVO getWeakPoint(Long id) {
        // 归属校验：id + 当前用户，他人薄弱点一律视为不存在
        WeakPoint weakPoint = weakPointMapper.selectOne(
                new LambdaQueryWrapper<WeakPoint>()
                        .eq(WeakPoint::getId, id)
                        .eq(WeakPoint::getUserId, currentUserProvider.getCurrentUserId()));
        if (weakPoint == null) {
            throw new IllegalArgumentException("薄弱点不存在");
        }
        return toVO(weakPoint);
    }

    private WeakPointVO toVO(WeakPoint entity) {
        WeakPointVO vo = new WeakPointVO();
        vo.setId(entity.getId());
        vo.setUserId(entity.getUserId());
        vo.setSkill(entity.getSkill());
        vo.setWeaknessType(entity.getWeaknessType());
        vo.setDescription(entity.getDescription());
        vo.setEvidenceSummary(entity.getEvidenceSummary());
        vo.setStatus(entity.getStatus());
        vo.setLowScoreCount(entity.getLowScoreCount());
        vo.setHighScoreCount(entity.getHighScoreCount());
        vo.setConsecutivePassCount(entity.getConsecutivePassCount());
        vo.setLastScoreId(entity.getLastScoreId());
        vo.setLastScoreValue(entity.getLastScoreValue());
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        vo.setCloseTime(entity.getCloseTime());
        return vo;
    }

}

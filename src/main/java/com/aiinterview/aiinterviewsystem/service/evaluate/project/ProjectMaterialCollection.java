package com.aiinterview.aiinterviewsystem.service.evaluate.project;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ProjectMaterial;

import java.util.List;

/**
 * 一次项目材料收集的完整结果（审计 F-05）。
 *
 * <p>三个值必须由<b>同一次</b>收集产生，禁止用不同流程分别推导：
 * 否则会出现"status 说有材料、实际发送的材料为空"这类自相矛盾的状态。
 *
 * @param status       最终项目集合派生的材料状态
 * @param materials    最终实际发送给模型的项目材料（已规范化、排序、限数量、限长度）
 * @param projectCount S1 规范化后、排序/限数量/截断之前的有效项目数（不代表真实性证据）
 */
public record ProjectMaterialCollection(ProjectMaterialStatus status,
                                        List<ProjectMaterial> materials,
                                        int projectCount) {

    public ProjectMaterialCollection {
        materials = materials == null ? List.of() : List.copyOf(materials);
    }

    /** 没有任何有效项目时的空结果 */
    public static ProjectMaterialCollection none() {
        return new ProjectMaterialCollection(ProjectMaterialStatus.NONE, List.of(), 0);
    }

}

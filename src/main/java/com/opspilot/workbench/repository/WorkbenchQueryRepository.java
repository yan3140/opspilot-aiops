package com.opspilot.workbench.repository;

import com.opspilot.workbench.dto.DiagnosisListItemResponse;
import com.opspilot.workbench.dto.DiagnosisListQuery;
import com.opspilot.workbench.dto.WorkbenchOverviewStats;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 工作台多表查询 Mapper；首页统计和队列涉及 alert/diagnosis/result/progress 关联，统一放到 XML。 */
@Mapper
public interface WorkbenchQueryRepository {

    WorkbenchOverviewStats selectOverviewStats(@Param("query") DiagnosisListQuery query);

    List<DiagnosisListItemResponse> selectRecentDiagnoses(@Param("query") DiagnosisListQuery query);
}

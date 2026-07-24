package com.opspilot.workbench.controller;

import com.opspilot.diagnosis.service.DiagnosisQueryService;
import com.opspilot.shared.api.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** 工作台页面入口；只负责服务端渲染外壳，诊断数据仍通过 diagnosis service 查询，避免页面层越过 MVC 边界。 */
@Controller
public class WorkbenchController {

    private final DiagnosisQueryService diagnosisQueryService;

    public WorkbenchController(DiagnosisQueryService diagnosisQueryService) {
        this.diagnosisQueryService = diagnosisQueryService;
    }

    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("pageTitle", "OpsPilot");
        return "index";
    }

    @GetMapping("/diagnoses/{diagnosisId}")
    public String diagnosis(@PathVariable Long diagnosisId, Model model, HttpServletResponse response) {
        try {
            model.addAttribute("detail", diagnosisQueryService.detail(diagnosisId));
            return "diagnosis";
        } catch (ResourceNotFoundException exception) {
            // 页面请求和 JSON API 的错误形态不同：这里返回可读的 404 页面，而不是 ApiResponse。
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            model.addAttribute("message", exception.getMessage());
            return "error/404";
        }
    }
}

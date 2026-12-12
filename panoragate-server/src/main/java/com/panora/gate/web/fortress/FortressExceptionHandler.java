package com.panora.gate.web.fortress;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.common.core.domain.AjaxResult;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(-100)
@RestControllerAdvice(basePackages="com.panora.gate.web.fortress")
public class FortressExceptionHandler {
    @ExceptionHandler(FortressException.class)
    public ResponseEntity<AjaxResult> business(FortressException ex) { return error(ex.status(),ex.getMessage()); }
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<AjaxResult> denied() { return error(403,"无此操作权限"); }
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class,org.springframework.web.bind.MissingServletRequestParameterException.class})
    public ResponseEntity<AjaxResult> invalid() { return error(400,"请求参数缺失或格式错误，请检查输入"); }
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<AjaxResult> data() { return error(409,"数据重复、已变更或存在关联，请刷新后重试"); }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<AjaxResult> unexpected() { return error(500,"操作失败，请联系管理员检查服务状态"); }
    private ResponseEntity<AjaxResult> error(int status,String message) { return ResponseEntity.status(status).body(AjaxResult.error(status,message)); }
}

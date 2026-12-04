package dreamcloud.backend.common.exception;

import dreamcloud.backend.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;


@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    //    业务异常拦截
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e){
        ErrorCode errorCode = e.getErrorCode();
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), e.getMessage()));
    }
    //    参数校验异常
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValidation(MethodArgumentNotValidException e){
        String msg = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err->err.getField()+"："+err.getDefaultMessage())
                .orElse(ErrorCode.BAD_REQUEST.getMessage());
        return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg));
    }

    //    请求体 JSON 解析失败
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleNotReadable(HttpMessageNotReadableException e){
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), "请求体格式错误"));
    }

    //    缺少必填的请求参数
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException e){
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), "缺少必要参数：" + e.getParameterName()));
    }

    //    缺少 multipart 上传的文件部分
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<Result<Void>> handleMissingPart(MissingServletRequestPartException e){
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), "缺少上传文件：" + e.getRequestPartName()));
    }

    //    上传文件超出大小限制（Spring 的 multipart 过滤器层面拦截，比业务层校验更早触发）
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException e){
        ErrorCode errorCode = ErrorCode.FILE_TOO_LARGE;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    //    数据库唯一索引冲突
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Result<Void>> handleDuplicateKey(DuplicateKeyException e){
        ErrorCode errorCode = ErrorCode.CONFLICT;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    //    接口不存在
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResource(NoResourceFoundException e){
        ErrorCode errorCode = ErrorCode.NOT_FOUND;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(), "接口不存在"));
    }

    //    兜底异常拦截
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnknow(Exception e){
        log.error("Unhandled exception",e);
        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(Result.fail(errorCode.getCode(),errorCode.getMessage()));
    }
}

// nexxo-fp: fd8fa093
package com.walletdemo.shared.web;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps exceptions from {@code /api/**} controllers to RFC 9457 problem+json. */
@RestControllerAdvice(basePackages = "com.walletdemo")
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  public static URI type(String slug) {
    return URI.create("/problems/" + slug);
  }

  @ExceptionHandler(ApiException.class)
  ProblemDetail handleApi(ApiException e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
    problem.setType(type(e.slug()));
    problem.setTitle(e.title());
    if (!e.errors().isEmpty()) {
      problem.setProperty("errors", e.errors());
    }
    return problem;
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  ProblemDetail handleValidation(MethodArgumentNotValidException e) {
    List<Map<String, String>> errors = e.getBindingResult().getFieldErrors().stream()
        .map(f -> Map.of("field", f.getField(), "message", String.valueOf(f.getDefaultMessage())))
        .toList();
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Some fields are invalid");
    problem.setType(type("validation"));
    problem.setTitle("Invalid request");
    problem.setProperty("errors", errors);
    return problem;
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  ProblemDetail handleMissingHeader(MissingRequestHeaderException e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        "Missing header " + e.getHeaderName());
    problem.setType(type("missing-header"));
    problem.setTitle("Invalid request");
    return problem;
  }

  @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
  ProblemDetail handleUnreadable(Exception e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        "The request body is missing or is not valid JSON.");
    problem.setType(type("invalid-json"));
    problem.setTitle("Invalid request");
    return problem;
  }

  @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
      org.springframework.web.bind.MissingServletRequestParameterException.class})
  ProblemDetail handleBadParameter(Exception e) {
    String name = e instanceof org.springframework.web.method.annotation.MethodArgumentTypeMismatchException m
        ? m.getName() : ((org.springframework.web.bind.MissingServletRequestParameterException) e).getParameterName();
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        "Parameter '" + name + "' is missing or has the wrong format.");
    problem.setType(type("invalid-parameter"));
    problem.setTitle("Invalid request");
    return problem;
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail handleIllegalArgument(IllegalArgumentException e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    problem.setType(type("invalid-request"));
    problem.setTitle("Invalid request");
    return problem;
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail handleUnexpected(Exception e) throws Exception {
    if (e instanceof org.springframework.web.ErrorResponse
        || e instanceof org.springframework.security.core.AuthenticationException
        || e instanceof org.springframework.security.access.AccessDeniedException) {
      throw e; // let Spring MVC / Spring Security render these
    }
    log.error("Unexpected error", e);
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
        "Something went wrong. Please try again.");
    problem.setType(type("internal"));
    problem.setTitle("Internal error");
    return problem;
  }
}

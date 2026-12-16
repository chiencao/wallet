// nexxo-fp: e4aeb71d
package com.walletdemo.shared.web;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Business error rendered as RFC 9457 problem+json: {@code type} = "/problems/{slug}", plus {@code title},
 * {@code detail} and optional field {@code errors}.
 */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final String slug;
  private final String title;
  private final transient List<Map<String, String>> errors;

  public ApiException(HttpStatus status, String slug, String title, String detail) {
    this(status, slug, title, detail, List.of());
  }

  public ApiException(HttpStatus status, String slug, String title, String detail, List<Map<String, String>> errors) {
    super(detail);
    this.status = status;
    this.slug = slug;
    this.title = title;
    this.errors = errors;
  }

  public static ApiException badRequest(String slug, String detail) {
    return new ApiException(HttpStatus.BAD_REQUEST, slug, "Invalid request", detail);
  }

  public static ApiException unprocessable(String slug, String title, String detail) {
    return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, slug, title, detail);
  }

  public static ApiException notFound(String slug, String detail) {
    return new ApiException(HttpStatus.NOT_FOUND, slug, "Not found", detail);
  }

  public static ApiException conflict(String slug, String detail) {
    return new ApiException(HttpStatus.CONFLICT, slug, "Conflict", detail);
  }

  public HttpStatus status() {
    return status;
  }

  public String slug() {
    return slug;
  }

  public String title() {
    return title;
  }

  public List<Map<String, String>> errors() {
    return errors;
  }
}

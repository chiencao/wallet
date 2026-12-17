// nexxo-fp: da3cb1e6
package com.walletdemo.shared.web;

import com.walletdemo.shared.config.AppProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public, non-secret settings the SPA needs at runtime (one image runs locally and on the host, so they cannot be
 * baked into the build): the bank's website for "Top up at bank" links.
 */
@RestController
class PublicConfigController {

  record PublicConfig(String bankUrl) {}

  private final PublicConfig config;

  PublicConfigController(AppProperties props) {
    this.config = new PublicConfig(props.bank().publicUrl().replaceAll("/+$", ""));
  }

  @GetMapping("/api/config")
  PublicConfig config() {
    return config;
  }
}

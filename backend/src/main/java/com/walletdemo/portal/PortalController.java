// nexxo-fp: 49ec52ef
package com.walletdemo.portal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** Landing page: links to the three sites and the demo accounts. */
@Controller
public class PortalController {

  private final String demoPassword;

  public PortalController(@Value("${app.demo.password}") String demoPassword) {
    this.demoPassword = demoPassword;
  }

  @GetMapping("/")
  public String index(Model model) {
    model.addAttribute("demoPassword", demoPassword);
    return "portal/index";
  }
}

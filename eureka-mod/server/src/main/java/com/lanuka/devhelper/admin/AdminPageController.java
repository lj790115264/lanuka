package com.lanuka.devhelper.admin;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Sends /admin to the static admin UI at /admin/index.html.
 * The UI build output lands in static/admin/ inside the jar.
 */
@Controller
public class AdminPageController {

    @GetMapping("/admin")
    public String admin() {
        return "forward:/admin/index.html";
    }
}

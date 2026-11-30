package com.sevadesk.website;

import com.sevadesk.mailings.Unsubscribes;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The unsubscribe link in event emails. Opening the link shows a confirmation button (so email security scanners
 * that open links can't unsubscribe anyone); pressing it, or a mail app's one-click unsubscribe (a POST to the same
 * address), turns "OK to email" off.
 */
@Controller
class UnsubscribeController {

    private final Unsubscribes unsubscribes;

    UnsubscribeController(Unsubscribes unsubscribes) {
        this.unsubscribes = unsubscribes;
    }

    @GetMapping("/unsubscribe")
    String confirm(@RequestParam(required = false) String c, @RequestParam(required = false) String t,
                   @RequestParam(required = false) String preview, Model model) {
        model.addAttribute("preview", preview != null);
        var email = unsubscribes.emailFor(c, t);
        model.addAttribute("valid", email.isPresent());
        model.addAttribute("email", email.orElse(null));
        model.addAttribute("c", c);
        model.addAttribute("t", t);
        model.addAttribute("done", false);
        return "site/unsubscribe";
    }

    @PostMapping("/unsubscribe")
    String unsubscribe(@RequestParam(required = false) String c, @RequestParam(required = false) String t, Model model) {
        boolean ok = unsubscribes.unsubscribe(c, t);
        model.addAttribute("preview", false);
        model.addAttribute("valid", ok);
        model.addAttribute("done", ok);
        return "site/unsubscribe";
    }
}

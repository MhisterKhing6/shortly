package shortly.mandmcorp.dev.shortly.controller.cc;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import shortly.mandmcorp.dev.shortly.service.cc.CcSmsInbound;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcHookService;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcTelephony;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.TelephonyProvider;

/**
 * Public addresses the phone and SMS providers call (telephony spec 8.3). No login: each request is checked
 * against the provider's signature or the long secret in the address. The secret is never logged.
 */
@RestController
@Hidden
@RequestMapping("/api-call-center")
public class TelephonyHookController {

    static final Set<String> KINDS = Set.of("voice", "status", "digits", "recording");

    private final CcTelephony telephony;
    private final CcHookService hooks;
    private final CcSmsInbound sms;

    public TelephonyHookController(CcTelephony telephony, CcHookService hooks, CcSmsInbound sms) {
        this.telephony = telephony;
        this.hooks = hooks;
        this.sms = sms;
    }

    @RequestMapping(value = "/telephony/hooks/{provider}/{secret}/{kind}", method = { RequestMethod.POST, RequestMethod.GET })
    public ResponseEntity<String> hook(@PathVariable String provider, @PathVariable String secret, @PathVariable String kind,
                                       @RequestParam Map<String, String> params, @RequestHeader Map<String, String> headers,
                                       HttpServletRequest req) {
        return handle(provider, secret, kind, params, headers, req);
    }

    /** For providers that sign their requests instead of using a secret address. */
    @RequestMapping(value = "/telephony/hooks/{provider}/{kind}", method = { RequestMethod.POST, RequestMethod.GET })
    public ResponseEntity<String> signedHook(@PathVariable String provider, @PathVariable String kind,
                                             @RequestParam Map<String, String> params, @RequestHeader Map<String, String> headers,
                                             HttpServletRequest req) {
        return handle(provider, null, kind, params, headers, req);
    }

    private ResponseEntity<String> handle(String provider, String secret, String kind, Map<String, String> params,
                                          Map<String, String> headers, HttpServletRequest req) {
        TelephonyProvider p = telephony.byName(provider);
        if (p == null || !KINDS.contains(kind)) return ResponseEntity.notFound().build();
        String url = req.getRequestURL() + (req.getQueryString() == null ? "" : "?" + req.getQueryString());
        if (!p.verify(secret, headers, url, params)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        CcHookService.HookResult r = hooks.handle(p, kind, new HashMap<>(params));
        return ResponseEntity.ok().header("Content-Type", r.contentType()).body(r.body());
    }

    /** Replies to the satisfaction SMS ("1"–"5"), from the SMS provider's incoming-message notification. */
    @RequestMapping(value = "/sms/inbound/{secret}", method = { RequestMethod.POST, RequestMethod.GET })
    public ResponseEntity<Map<String, Object>> smsInbound(@PathVariable String secret, @RequestParam Map<String, String> params) {
        if (!sms.verify(secret)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(Map.of("handled", sms.handle(params)));
    }
}

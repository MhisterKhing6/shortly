package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import shortly.mandmcorp.dev.shortly.model.cc.CcSettings;

/** Picks the company's provider and builds the addresses the provider calls back on. */
@Component
public class CcTelephony {

    public static final String HOOKS = "/api-call-center/telephony/hooks/";

    private final List<TelephonyProvider> providers;
    private final String publicBase;
    private final String holdMusic;

    public CcTelephony(List<TelephonyProvider> providers,
                       @Value("${telephony.public-base-url:}") String publicBase,
                       @Value("${telephony.hold-music-url:}") String holdMusic) {
        this.providers = providers;
        this.publicBase = publicBase.replaceAll("/+$", "");
        this.holdMusic = holdMusic.isBlank() ? null : holdMusic;
    }

    public TelephonyProvider provider(CcSettings s) {
        String want = s == null || s.getProvider() == null || s.getProvider().isBlank() ? AfricasTalkingProvider.NAME : s.getProvider();
        return byName(want);
    }

    public TelephonyProvider byName(String name) {
        return providers.stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    /** True when the provider has keys and we know our public address. */
    public boolean ready(TelephonyProvider p) {
        return p != null && p.configured() && !publicBase.isBlank();
    }

    public String holdMusic() { return holdMusic; }

    /** e.g. https://api.example.com/shortly/api-call-center/telephony/hooks/africastalking/{secret}/digits?callId=… */
    public String hookUrl(TelephonyProvider p, String kind, Map<String, String> query) {
        String q = query == null || query.isEmpty() ? "" : "?" + query.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return publicBase + HOOKS + p.hookPath() + "/" + kind + q;
    }
}
